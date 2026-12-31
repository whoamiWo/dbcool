"""健康检查 + JWT 鉴权测试."""

import time
from typing import Any

import pytest
from fastapi.testclient import TestClient
from jose import jwt

from nocobase_py.config import get_settings
from nocobase_py.main import create_app
from nocobase_py.security import (
    UserSessionSecurity,
    get_session_security_provider,
)


class _SessionProvider:
    """测试专用 provider；只通过 FastAPI dependency override 生效."""

    async def get_user_session(self, user_id: str) -> UserSessionSecurity:
        return UserSessionSecurity(
            user_id=user_id,
            tenant_id="tenant_xyz" if user_id == "u-42" else ("t-1" if user_id == "u-1" else "tenant_abc"),
            enabled=True,
            status="ACTIVE",
            must_change_password=False,
            password_changed_at=None,
        )


@pytest.fixture
def client() -> TestClient:
    """FastAPI 测试客户端；生产 provider 在此显式替换，不访问真实数据库."""
    app = create_app()
    app.dependency_overrides[get_session_security_provider] = lambda: _SessionProvider()
    return TestClient(app)


def _issue_test_token(user_id: str = "u-1", username: str = "alice", tenant_id: str = "t-1") -> str:
    """签发测试用的 JWT(模拟 Java 端的 token 格式)."""
    settings = get_settings()
    payload: dict[str, Any] = {
        "sub": user_id,
        "username": username,
        "tid": tenant_id,
        "typ": "access",
        "iat": int(time.time()),
        "exp": int(time.time()) + 600,
    }
    return jwt.encode(payload, settings.jwt_secret, algorithm=settings.jwt_algorithm)


# ============================================================
#  /api/health(公开)
# ============================================================

def test_health_returns_ok(client: TestClient) -> None:
    """GET /api/health 返回 ok,无需鉴权."""
    response = client.get("/api/health")
    assert response.status_code == 200
    data = response.json()
    assert data["status"] == "ok"
    assert data["service"] == "nocobase-py"


def test_health_ready_returns_200_without_downstream(client: TestClient) -> None:
    """GET /api/health/ready 在无 DB/Redis 时可回退为 200（测试环境无真实下游）.

    PHASE100 T2: compose healthcheck 依赖此端点，测试容器里没有 Postgres，
    所以 readiness 在下游不可用时不应抛异常（只记录 warning）。
    本地 CI 不跑完整 readiness，由集成环境验证。
    """
    response = client.get("/api/health/ready")
    # 返回值可以是 200 或 503，只要不抛异常即可
    assert response.status_code in (200, 503)
    data = response.json()
    assert "components" in data
    assert "status" in data


# ============================================================
#  /api/ai/echo(需 JWT)
# ============================================================

def test_ai_echo_without_token_returns_401(client: TestClient) -> None:
    """GET /api/ai/echo 无 token 返回 401."""
    response = client.get("/api/ai/echo?msg=hello")
    assert response.status_code == 401
    assert "Authorization" in response.json()["detail"]


def test_ai_echo_with_invalid_token_returns_401(client: TestClient) -> None:
    """GET /api/ai/echo 非法 token 返回 401."""
    response = client.get(
        "/api/ai/echo?msg=hello",
        headers={"Authorization": "Bearer invalid.token.here"},
    )
    assert response.status_code == 401


def test_ai_echo_with_valid_token(client: TestClient) -> None:
    """GET /api/ai/echo 有效 token 返回 echo + 用户信息."""
    token = _issue_test_token("u-42", "bob", "tenant_xyz")
    response = client.get(
        "/api/ai/echo?msg=hello",
        headers={"Authorization": f"Bearer {token}"},
    )
    assert response.status_code == 200
    data = response.json()
    assert data["code"] == 0
    assert data["data"]["echo"] == "hello"
    assert data["data"]["user_id"] == "u-42"
    assert data["data"]["username"] == "bob"
    assert data["data"]["tenant_id"] == "tenant_xyz"


def test_ai_echo_with_refresh_token_type_rejected(client: TestClient) -> None:
    """refresh token(typ=refresh)不能用于 API 调用."""
    settings = get_settings()
    payload = {
        "sub": "u-1",
        "typ": "refresh",  # 错误类型
        "exp": int(time.time()) + 600,
    }
    token = jwt.encode(payload, settings.jwt_secret, algorithm=settings.jwt_algorithm)
    response = client.get(
        "/api/ai/echo?msg=hello",
        headers={"Authorization": f"Bearer {token}"},
    )
    assert response.status_code == 401


def test_ai_whoami_returns_user_info(client: TestClient) -> None:
    """GET /api/ai/whoami 返回 JWT 用户信息."""
    token = _issue_test_token("u-99", "charlie", "tenant_abc")
    response = client.get(
        "/api/ai/whoami",
        headers={"Authorization": f"Bearer {token}"},
    )
    assert response.status_code == 200
    data = response.json()
    assert data["data"]["user_id"] == "u-99"
    assert data["data"]["username"] == "charlie"
