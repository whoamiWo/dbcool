"""连接器路由的认证回归测试。

`/api/connectors/*` 此前整组端点没有任何认证依赖：同网段任意容器或本机进程
可直接调用 `/send`、`/broadcast`、`/{name}/health`，用已配置的 IM 凭证群发
消息，或借健康检查让服务端请求任意（已配置的）地址。
"""

from fastapi import FastAPI
from fastapi.testclient import TestClient

from nocobase_py.routers import connectors


def _client() -> TestClient:
    app = FastAPI()
    app.include_router(connectors.router)
    return TestClient(app)


def test_list_connectors_requires_auth():
    resp = _client().get("/api/connectors")
    assert resp.status_code == 401


def test_send_requires_auth():
    resp = _client().post("/api/connectors/slack/send", params={"channel_id": "c", "message": "hi"})
    assert resp.status_code == 401


def test_broadcast_requires_auth():
    resp = _client().post("/api/connectors/broadcast", params={"message": "hi"})
    assert resp.status_code == 401


def test_health_requires_auth():
    resp = _client().post("/api/connectors/slack/health")
    assert resp.status_code == 401


def test_alert_list_requires_auth():
    from nocobase_py.routers import alerts

    app = FastAPI()
    app.include_router(alerts.router)
    client = TestClient(app)

    assert client.get("/api/alerts/list").status_code == 401
    # AlertManager 回调保持开放
    bad = client.post("/api/alerts/webhook", json={})
    assert bad.status_code in (400, 422)
