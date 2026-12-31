"""P0 会话安全：JWT 签名有效不等于数据库中的用户会话仍有效."""

from datetime import UTC, datetime, timedelta

import pytest
from fastapi import Depends, FastAPI, HTTPException
from fastapi.testclient import TestClient
from jose import jwt

from nocobase_py import security
from nocobase_py.config import get_settings
from nocobase_py.security import (
    AuthUser,
    PostgresSessionSecurityProvider,
    SessionSecurityUnavailableError,
    UserSessionSecurity,
    get_current_user,
    get_optional_user,
    get_service_or_user,
    get_session_security_provider,
)

_USER_ID = "00000000-0000-0000-0000-000000000001"
_TENANT_ID = "tenant_default"
_ISSUED_AT = datetime(2026, 1, 2, 3, 4, 5, tzinfo=UTC)


class _SessionProvider:
    def __init__(self, session: UserSessionSecurity | None | Exception):
        self.session = session
        self.calls = 0

    async def get_user_session(self, user_id: str) -> UserSessionSecurity | None:
        self.calls += 1
        if isinstance(self.session, Exception):
            raise self.session
        return self.session


def _session(**overrides) -> UserSessionSecurity:
    values = {
        "user_id": _USER_ID,
        "tenant_id": _TENANT_ID,
        "enabled": True,
        "status": "ACTIVE",
        "must_change_password": False,
        "password_changed_at": None,
    }
    values.update(overrides)
    return UserSessionSecurity(**values)


def _token(**overrides) -> str:
    settings = get_settings()
    payload = {
        "sub": _USER_ID,
        "username": "alice",
        "tid": _TENANT_ID,
        "typ": "access",
        "iat": int(_ISSUED_AT.timestamp()),
        "exp": int((_ISSUED_AT + timedelta(hours=1)).timestamp()),
    }
    payload.update(overrides)
    return jwt.encode(payload, settings.jwt_secret, algorithm=settings.jwt_algorithms[0])


def _active_token(**overrides) -> str:
    now = datetime.now(UTC)
    values = {
        "iat": int(now.timestamp()),
        "exp": int((now + timedelta(hours=1)).timestamp()),
    }
    values.update(overrides)
    return _token(**values)


def _client(session: UserSessionSecurity | None | Exception) -> tuple[TestClient, _SessionProvider]:
    provider = _SessionProvider(session)
    app = FastAPI()
    app.dependency_overrides[get_session_security_provider] = lambda: provider

    @app.get("/protected")
    async def protected(user: AuthUser = Depends(get_current_user)):
        return {"user_id": user.user_id, "tenant_id": user.tenant_id}

    @app.get("/optional")
    async def optional(user: AuthUser | None = Depends(get_optional_user)):
        return {"authenticated": user is not None}

    @app.get("/service")
    async def service(user: AuthUser = Depends(get_service_or_user)):
        return {"user_id": user.user_id}

    return TestClient(app), provider


def _assert_rejected(session: UserSessionSecurity | None | Exception, token: str | None = None):
    client, provider = _client(session)
    response = client.get(
        "/protected", headers={"Authorization": f"Bearer {token or _active_token()}"}
    )
    assert response.status_code == 401
    assert response.json() == {"detail": "token 无效、已过期或会话已失效"}
    assert provider.calls == 1


def test_token_issued_one_second_before_password_change_is_rejected():
    issued_at = datetime.now(UTC).replace(microsecond=0)
    _assert_rejected(
        _session(password_changed_at=issued_at + timedelta(seconds=1)),
        _active_token(iat=int(issued_at.timestamp())),
    )


def test_token_issued_well_before_password_change_is_rejected():
    issued_at = datetime.now(UTC).replace(microsecond=0)
    _assert_rejected(
        _session(password_changed_at=issued_at + timedelta(hours=1)),
        _active_token(iat=int(issued_at.timestamp())),
    )


@pytest.mark.parametrize("status", ["RESIGNED", "DISABLED"])
def test_resigned_or_disabled_user_is_rejected(status: str):
    _assert_rejected(_session(status=status))


def test_disabled_user_is_rejected():
    _assert_rejected(_session(enabled=False))


def test_tenant_mismatch_is_rejected():
    _assert_rejected(_session(tenant_id="another_tenant"))


def test_missing_user_is_rejected():
    _assert_rejected(None)


@pytest.mark.parametrize("failure", [RuntimeError("db password=secret"), SessionSecurityUnavailableError()])
def test_database_failure_fails_closed_without_leaking_details(failure: Exception):
    client, _ = _client(failure)
    response = client.get("/protected", headers={"Authorization": f"Bearer {_active_token()}"})
    assert response.status_code == 401
    assert "password" not in response.text
    assert "PostgreSQL" not in response.text
    assert response.json()["detail"] == "token 无效、已过期或会话已失效"


def test_missing_iat_is_rejected_before_database_lookup():
    client, provider = _client(_session())
    payload = {
        "sub": _USER_ID,
        "username": "alice",
        "tid": _TENANT_ID,
        "typ": "access",
        "exp": int((_ISSUED_AT + timedelta(hours=1)).timestamp()),
    }
    settings = get_settings()
    token = jwt.encode(payload, settings.jwt_secret, algorithm=settings.jwt_algorithms[0])
    response = client.get("/protected", headers={"Authorization": f"Bearer {token}"})
    assert response.status_code == 401
    assert provider.calls == 0


def test_must_change_password_gets_explicit_403():
    client, _ = _client(_session(must_change_password=True))
    response = client.get("/protected", headers={"Authorization": f"Bearer {_active_token()}"})
    assert response.status_code == 403
    assert response.json()["detail"]["error"] == "MUST_CHANGE_PASSWORD"
    assert response.json()["detail"]["code"] == 4031


@pytest.mark.parametrize(
    "password_changed_at",
    [
        _ISSUED_AT,
        _ISSUED_AT + timedelta(microseconds=999_999),
        _ISSUED_AT - timedelta(microseconds=999_999),
    ],
)
def test_subsecond_password_change_precision_is_accepted(password_changed_at: datetime):
    client, _ = _client(_session(password_changed_at=password_changed_at))
    response = client.get("/protected", headers={"Authorization": f"Bearer {_active_token()}"})
    assert response.status_code == 200
    assert response.json() == {"user_id": _USER_ID, "tenant_id": _TENANT_ID}


def test_millisecond_iat_ms_revokes_same_second_pre_change_token():
    # iat 只有秒级精度，同秒内改密前后 token 的 iat 相同；必须靠 iat_ms 区分
    second_base = datetime(2026, 1, 2, 3, 4, 5, tzinfo=UTC)
    changed_at = second_base.replace(microsecond=500_000)
    iat_second = int(second_base.timestamp())
    old_token = _active_token(
        iat=iat_second, iat_ms=int(changed_at.timestamp() * 1000) - 100
    )
    new_token = _active_token(iat=iat_second, iat_ms=int(changed_at.timestamp() * 1000))

    client, _ = _client(_session(password_changed_at=changed_at))
    assert (
        client.get("/protected", headers={"Authorization": f"Bearer {old_token}"}).status_code
        == 401
    )
    assert (
        client.get("/protected", headers={"Authorization": f"Bearer {new_token}"}).status_code
        == 200
    )


@pytest.mark.asyncio
async def test_optional_user_returns_none_for_invalid_session_and_database_failure():
    disabled = _SessionProvider(_session(enabled=False))
    assert await get_optional_user(f"Bearer {_active_token()}", disabled) is None

    unavailable = _SessionProvider(SessionSecurityUnavailableError())
    assert await get_optional_user(f"Bearer {_active_token()}", unavailable) is None


@pytest.mark.asyncio
async def test_service_token_is_not_a_bypass_for_ordinary_user_tokens(monkeypatch):
    settings = get_settings()
    monkeypatch.setattr(settings, "internal_service_token", "internal-secret")
    provider = _SessionProvider(_session(enabled=False))

    service_user = await get_service_or_user("Bearer internal-secret", provider)
    assert service_user.user_id == "internal-service"
    assert provider.calls == 0

    with pytest.raises(HTTPException) as exc:
        await get_service_or_user(f"Bearer {_active_token()}", provider)
    assert exc.value.status_code == 401
    assert provider.calls == 1


@pytest.mark.asyncio
async def test_production_provider_uses_postgres_and_closes_connection(monkeypatch):
    changed_at = _ISSUED_AT + timedelta(microseconds=123)
    row = {
        "id": _USER_ID,
        "tenant_id": _TENANT_ID,
        "enabled": True,
        "status": "ACTIVE",
        "must_change_password": False,
        "password_changed_at": changed_at,
    }

    class _Connection:
        def __init__(self):
            self.fetchrow_calls = []
            self.closed = False

        async def fetchrow(self, query: str, user_id: str):
            self.fetchrow_calls.append((query, user_id))
            return row

        async def close(self):
            self.closed = True

    connection = _Connection()
    connect_calls = []

    async def fake_connect(**kwargs):
        connect_calls.append(kwargs)
        return connection

    monkeypatch.setattr(security.asyncpg, "connect", fake_connect)
    monkeypatch.setenv("POSTGRES_HOST", "db.internal")
    monkeypatch.setenv("POSTGRES_PORT", "5433")
    monkeypatch.setenv("POSTGRES_DB", "nocobase_test")
    monkeypatch.setenv("POSTGRES_USER", "nocobase_test")
    monkeypatch.setenv("POSTGRES_PASSWORD", "test-password")

    session = await PostgresSessionSecurityProvider().get_user_session(_USER_ID)
    assert session == _session(password_changed_at=changed_at)
    assert connection.closed is True
    assert "FROM users" in connection.fetchrow_calls[0][0]
    assert "WHERE id = $1::uuid" in connection.fetchrow_calls[0][0]
    assert connection.fetchrow_calls[0][1] == _USER_ID
    assert connect_calls[0]["host"] == "db.internal"
    assert connect_calls[0]["port"] == 5433
    assert connect_calls[0]["database"] == "nocobase_test"


@pytest.mark.asyncio
async def test_production_provider_wraps_database_errors(monkeypatch):
    async def failed_connect(**kwargs):
        raise RuntimeError("sensitive database detail")

    monkeypatch.setattr(security.asyncpg, "connect", failed_connect)
    with pytest.raises(SessionSecurityUnavailableError) as exc:
        await PostgresSessionSecurityProvider().get_user_session(_USER_ID)
    assert str(exc.value) == "PostgreSQL session lookup failed"
