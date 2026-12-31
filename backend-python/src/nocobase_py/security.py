"""JWT 与数据库会话安全校验 — 与 Java 后端共享密钥和用户状态."""

import logging
import math
import os
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Annotated, Protocol

import asyncpg
from fastapi import Depends, Header, HTTPException, status
from jose import JWTError, jwt
from pydantic import BaseModel

from nocobase_py.config import get_settings

logger = logging.getLogger(__name__)


class AuthUser(BaseModel):
    """从 JWT 解析出的用户信息."""

    user_id: str
    username: str
    tenant_id: str

    @property
    def is_authenticated(self) -> bool:
        return bool(self.user_id)


@dataclass(frozen=True)
class UserSessionSecurity:
    """数据库中决定当前会话是否仍有效的用户状态."""

    user_id: str
    tenant_id: str
    enabled: bool
    status: str
    must_change_password: bool
    password_changed_at: datetime | None


class SessionSecurityUnavailableError(RuntimeError):
    """用户安全状态无法从权威存储读取；调用方必须 fail-closed."""


class SessionSecurityProvider(Protocol):
    """可替换的会话安全状态边界，生产实现读取 PostgreSQL."""

    async def get_user_session(self, user_id: str) -> UserSessionSecurity | None:
        """返回用户当前安全状态；用户不存在时返回 None."""
        ...


class PostgresSessionSecurityProvider:
    """直接读取与 Java 同源的 users 表，不维护用户状态副本或缓存."""

    async def get_user_session(self, user_id: str) -> UserSessionSecurity | None:
        try:
            conn = await asyncpg.connect(
                host=os.environ.get("POSTGRES_HOST", "localhost"),
                port=int(os.environ.get("POSTGRES_PORT", "5432")),
                database=os.environ.get("POSTGRES_DB", "nocobase"),
                user=os.environ.get("POSTGRES_USER", "nocobase"),
                password=os.environ.get("POSTGRES_PASSWORD", ""),
                timeout=3,
            )
            try:
                row = await conn.fetchrow(
                    """
                    SELECT id, tenant_id, enabled, status,
                           must_change_password, password_changed_at
                    FROM users
                    WHERE id = $1::uuid
                    """,
                    user_id,
                )
            finally:
                await conn.close()
        except Exception as exc:
            # 保留 cause 供服务端诊断，但认证响应只返回通用 401，不泄露 DB 细节。
            raise SessionSecurityUnavailableError("PostgreSQL session lookup failed") from exc

        if row is None:
            return None
        return UserSessionSecurity(
            user_id=str(row["id"]),
            tenant_id=row["tenant_id"] if isinstance(row["tenant_id"], str) else "",
            enabled=row["enabled"] is True,
            status=row["status"] if isinstance(row["status"], str) else "",
            must_change_password=row["must_change_password"] is True,
            password_changed_at=row["password_changed_at"],
        )


_postgres_session_security_provider = PostgresSessionSecurityProvider()


def get_session_security_provider() -> SessionSecurityProvider:
    """FastAPI 可覆盖的生产会话安全 provider；默认始终访问 PostgreSQL."""
    return _postgres_session_security_provider


def _decode_token(token: str) -> dict | None:
    """解码 JWT，失败返回 None."""
    settings = get_settings()
    try:
        payload = jwt.decode(
            token,
            settings.jwt_secret,
            algorithms=settings.jwt_algorithms,
        )
        # 必须为 access token
        if payload.get("typ") != "access":
            return None
        return payload
    except JWTError:
        return None


def _authorization_error(detail: str) -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail=detail,
        headers={"WWW-Authenticate": "Bearer"},
    )


def _invalid_session_error() -> HTTPException:
    return _authorization_error("token 无效、已过期或会话已失效")


def _identity_from_payload(
    payload: dict,
) -> tuple[AuthUser, datetime, int | None] | None:
    """提取认证所需声明；缺少合法 sub/tid/iat 时不访问数据库."""
    user_id = payload.get("sub")
    username = payload.get("username", "")
    tenant_id = payload.get("tid")
    issued_at_value = payload.get("iat")
    iat_ms_value = payload.get("iat_ms")
    if (
        not isinstance(user_id, str)
        or not user_id
        or not isinstance(username, str)
        or not isinstance(tenant_id, str)
        or not tenant_id
        or isinstance(issued_at_value, bool)
    ):
        return None
    iat_ms: int | None = None
    if iat_ms_value is not None and not isinstance(iat_ms_value, bool):
        try:
            iat_ms_float = float(iat_ms_value)
            if math.isfinite(iat_ms_float) and iat_ms_float > 0:
                iat_ms = int(iat_ms_float)
        except (TypeError, ValueError, OverflowError):
            iat_ms = None
    try:
        issued_at_seconds = float(issued_at_value)
        if not math.isfinite(issued_at_seconds):
            return None
        issued_at = datetime.fromtimestamp(issued_at_seconds, tz=UTC)
    except (TypeError, ValueError, OverflowError, OSError):
        return None
    return (
        AuthUser(user_id=user_id, username=username, tenant_id=tenant_id),
        issued_at,
        iat_ms,
    )


def _session_is_current(
    user: AuthUser,
    issued_at: datetime,
    session: UserSessionSecurity | None,
    iat_ms: int | None = None,
) -> bool:
    if session is None:
        return False
    if session.user_id != user.user_id or session.tenant_id != user.tenant_id:
        return False
    if session.enabled is not True or session.status.upper() in {"RESIGNED", "DISABLED"}:
        return False
    changed_at = session.password_changed_at
    if changed_at is not None:
        if changed_at.tzinfo is None or changed_at.utcoffset() is None:
            return False
        if iat_ms is not None:
            # 与 Java PasswordSecurityService 一致：有毫秒级 iat_ms 时精确比较，拒绝改密前签发的旧会话。
            if iat_ms < int(changed_at.timestamp() * 1000):
                return False
        elif changed_at - issued_at >= timedelta(seconds=1):
            # 兼容无 iat_ms 的旧 token：只有时间差达到 1 秒才拒绝。
            return False
    return True


@dataclass(frozen=True)
class _Authentication:
    user: AuthUser
    payload: dict


async def _authenticate(
    authorization: str | None,
    session_provider: SessionSecurityProvider,
) -> _Authentication:
    """一次验签、一次数据库查询，供普通/管理员依赖复用同一认证结果."""
    if authorization is None or not authorization.startswith("Bearer "):
        raise _authorization_error("缺少或非法的 Authorization 头")

    payload = _decode_token(authorization[7:])
    if payload is None:
        raise _invalid_session_error()
    identity = _identity_from_payload(payload)
    if identity is None:
        raise _invalid_session_error()
    user, issued_at, iat_ms = identity

    try:
        session = await session_provider.get_user_session(user.user_id)
    except SessionSecurityUnavailableError:
        # 不向客户端返回连接串、SQL、驱动异常等细节，也绝不降级为仅验签。
        logger.warning("[auth] 用户会话安全状态查询失败，拒绝认证 user_id=%s", user.user_id)
        raise _invalid_session_error() from None
    except Exception:
        # 可替换 provider 同样遵守 fail-closed；仅记日志，不把内部异常变成 500/旁路。
        logger.exception("[auth] 用户会话安全 provider 异常，拒绝认证 user_id=%s", user.user_id)
        raise _invalid_session_error() from None
    if not _session_is_current(user, issued_at, session, iat_ms):
        raise _invalid_session_error()
    if session.must_change_password:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail={
                "code": 4031,
                "error": "MUST_CHANGE_PASSWORD",
                "message": "首次登录或密码已重置，请先修改密码后再使用系统",
            },
        )
    return _Authentication(user=user, payload=payload)


async def get_current_user(
    authorization: Annotated[str | None, Header()] = None,
    session_provider: SessionSecurityProvider = Depends(get_session_security_provider),
) -> AuthUser:
    """FastAPI 依赖：验签后读取数据库当前状态，拒绝已失效的用户会话."""
    authentication = await _authenticate(authorization, session_provider)
    return authentication.user


async def get_optional_user(
    authorization: Annotated[str | None, Header()] = None,
    session_provider: SessionSecurityProvider = Depends(get_session_security_provider),
) -> AuthUser | None:
    """可选认证：无 token、token 过期或会话安全状态无效（含 DB 故障）均返回 None."""
    try:
        authentication = await _authenticate(authorization, session_provider)
    except HTTPException:
        return None
    return authentication.user


async def get_service_or_user(
    authorization: Annotated[str | None, Header()] = None,
    session_provider: SessionSecurityProvider = Depends(get_session_security_provider),
) -> AuthUser:
    """服务间调用 或 用户 JWT 认证（二者取其一）。

    仅配置了 `internal_service_token` 且完全匹配的既有内部服务调用可省略用户
    数据库校验；其余请求全部走普通用户的完整会话安全认证，不提供额外旁路。
    """
    settings = get_settings()
    token = (
        authorization[7:]
        if (authorization is not None and authorization.startswith("Bearer "))
        else None
    )

    if (
        token is not None
        and settings.internal_service_token
        and token == settings.internal_service_token
    ):
        return AuthUser(user_id="internal-service", username="internal", tenant_id="")

    return await get_current_user(authorization, session_provider)


def _is_admin_payload(payload: dict) -> bool:
    """判断 JWT 是否携带管理员角色。

    PHASE 验收修复：Java 后端签发的 access token 使用 `roles: ["admin"]`
    （复数、列表），而 Python 自签 token 使用 `role: "admin"`（单数、字符串）。
    此前只认单数字符串，导致 Java 登录的 admin 调 Python `/api/admin/backup`
    被 403。这里同时兼容两种声明，并对大小写不敏感。
    """
    roles = payload.get("roles")
    if isinstance(roles, str):
        roles = [roles]
    if not isinstance(roles, list):
        roles = []
    single = payload.get("role")
    if isinstance(single, str) and single:
        roles = [*roles, single]
    return any(str(r).strip().lower() == "admin" for r in roles if r)


async def get_current_admin_user(
    authorization: Annotated[str | None, Header()] = None,
    session_provider: SessionSecurityProvider = Depends(get_session_security_provider),
) -> AuthUser:
    """FastAPI 依赖：复用同一次会话安全认证结果，并要求 JWT 含 admin 角色."""
    authentication = await _authenticate(authorization, session_provider)
    if not _is_admin_payload(authentication.payload):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="需要管理员权限",
        )
    return authentication.user
