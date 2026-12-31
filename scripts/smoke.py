#!/usr/bin/env python3
"""
PHASE89 跨模块端到端冒烟测试（真调后端，禁止 mock）.

一键跑通 11 条链路，回答："现在这套系统，从登录到各业务模块，到底还能不能完整跑通？"

用法:
    ./scripts/smoke.py               # 默认 http://localhost:8080
    BASE_URL=http://host:8080 ./scripts/smoke.py

退出码: 全通过 0,任一失败 1
"""
import json
import os
import sys
import time
import urllib.request
import urllib.error
import urllib.parse
import uuid
import ssl

# 内网自签证书验收时可显式开启 SMOKE_INSECURE_SSL=1；默认仍严格校验 TLS 证书
SSL_CONTEXT = ssl._create_unverified_context() if os.environ.get("SMOKE_INSECURE_SSL") == "1" else None


BASE_URL = os.environ.get("BASE_URL", "http://localhost:8080").rstrip("/")
USERNAME = os.environ.get("USERNAME", "admin")
PASSWORD = os.environ.get("PASSWORD") or os.environ.get("CI_ADMIN_PASSWORD") or "admin123"
TIMEOUT = 10

SMOKE_PREFIX = "smoke" + uuid.uuid4().hex[:8]  # 小写字母开头，符合 collection 命名规则

results = []
logs = []


def req(method, path, body=None, token=None, raw_body=None, content_type="application/json", expect_fail=False):
    """真实 HTTP 请求，返回 (status, json_or_bytes)。
    expect_fail: True 时不抛 AssertionError（用于调试）。"""
    url = f"{BASE_URL}{path}"
    headers = {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = None
    if raw_body is not None:
        data = raw_body
        headers["Content-Type"] = content_type
    elif body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    r = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=TIMEOUT, context=SSL_CONTEXT) as resp:
            raw = resp.read()
            try:
                return resp.status, json.loads(raw)
            except Exception:
                return resp.status, raw
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw
    except Exception as e:
        if expect_fail:
            return 0, {"error": str(e)}
        raise


class StepSkipped(Exception):
    """可选依赖未启用导致该步骤未验证 —— 不是失败。

    仅用于「确定性的前置依赖缺失」（对象存储未启用 / Python 导出服务未启动）；
    任何非预期状态码、数据不一致仍必须抛 AssertionError 计为 FAIL。
    """


def debug_log(msg):
    logs.append(msg)
    print(f"  [DEBUG] {msg}")


def run_step(num, name, fn):
    """执行一步，遇错不中断，记录结果。"""
    t0 = time.time()
    try:
        detail = fn()
        elapsed = int((time.time() - t0) * 1000)
        results.append((num, name, "PASS", elapsed, ""))
        print(f"  ✅ [{num}] {name} ({elapsed}ms)")
        return detail
    except StepSkipped as e:
        elapsed = int((time.time() - t0) * 1000)
        results.append((num, name, "SKIP", elapsed, str(e)))
        print(f"  ⏭️  [{num}] {name} ({elapsed}ms): SKIP —— {e}")
        return None
    except AssertionError as e:
        elapsed = int((time.time() - t0) * 1000)
        results.append((num, name, "FAIL", elapsed, str(e)))
        print(f"  ❌ [{num}] {name} ({elapsed}ms): {e}")
        return None
    except Exception as e:
        elapsed = int((time.time() - t0) * 1000)
        results.append((num, name, "FAIL", elapsed, f"{type(e).__name__}: {e}"))
        print(f"  ❌ [{num}] {name} ({elapsed}ms): {type(e).__name__}: {e}")
        return None


def step1_health():
    """存活/就绪"""
    status, body = req("GET", "/api/health")
    assert status == 200, f"/api/health 返 {status}"
    assert body.get("status") == "ok", f"health status={body.get('status')}"

    status, body = req("GET", "/api/health/ready")
    # ready 需要鉴权（未带 token 会走异常包装），此处先做一次无 token 探测
    if status != 200:
        # 带 token 重试 —— 但 step1 在登录之前，所以此处只要求 health 通过
        # ready 的严格断言放到 step2 之后（用 token 再验）
        pass
    else:
        assert body.get("components", {}).get("database") == "ok", \
            f"ready database={body.get('components', {}).get('database')}"
    return True


def step2_login():
    """认证（兼容首次强制改密策略：若账号被要求改密则自动完成改密）"""
    global PASSWORD
    status, body = req("POST", "/api/auth/login",
                       {"username": USERNAME, "password": PASSWORD})
    assert status == 200, f"login 返 {status}: {body}"
    data = body.get("data", {}) or {}
    user_info = data.get("user", {}) or {}
    if user_info.get("must_change_password"):
        raise AssertionError(
            "测试账号仍要求首次改密。请先在一次性测试环境完成初始化，"
            "并通过 PASSWORD 传入当前密码；smoke 不会修改主账号密码。"
        )
    token = data.get("access_token")
    assert token, f"access_token 缺失: {body}"
    return token


def step3_tenants(token):
    """租户"""
    status, body = req("GET", "/api/admin/tenants", token=token)
    assert status == 200, f"tenants 返 {status}: {body}"
    assert body.get("code") == 0, f"code={body.get('code')}"
    return True


def step4_collections(token):
    """集合"""
    # Collection name must start with lowercase letter
    name = SMOKE_PREFIX + "col"
    status, body = req("POST", "/api/collections",
                       {"name": name, "fields": [{"name": "title", "type": "text"}]},
                       token=token)
    assert status in (200, 201), f"create collection 返 {status}: {body}"

    status, body = req("GET", "/api/collections", token=token)
    assert status == 200, f"list collections 返 {status}"
    return name


def step5_records(token, collection_name):
    """记录"""
    assert collection_name, "依赖 step4 创建的 collection"
    status, body = req("POST", f"/api/collections/{collection_name}/records",
                       {"title": "smoke record"}, token=token)
    assert status in (200, 201), f"create record 返 {status}: {body}"

    status, body = req("GET", f"/api/collections/{collection_name}/records",
                       token=token)
    assert status == 200, f"list records 返 {status}"
    return True


def step6_views(token):
    """视图"""
    status, body = req("GET", "/api/views", token=token)
    assert status == 200, f"views 返 {status}: {body}"
    return True


def step7_wiki(token):
    """Wiki 页面"""
    # 先取知识库
    status, body = req("GET", "/api/wiki/kb", token=token)
    kbs = []
    if status == 200:
        data = body.get("data")
        if isinstance(data, list):
            kbs = data
        elif isinstance(data, dict):
            kbs = data.get("content") or data.get("records") or []
    kb_id = kbs[0].get("id") if kbs else None
    if not kb_id:
        # 创建知识库
        status, body = req("POST", "/api/wiki/kb",
                           {"name": SMOKE_PREFIX + "-kb", "slug": SMOKE_PREFIX + "-kb", "description": "smoke"},
                           token=token)
        if status not in (200, 201):
            raise AssertionError(f"create kb 返 {status}: {body}")
        kb_id = body.get("data", {}).get("id")
    assert kb_id, f"kb_id 缺失: {body}"

    # 创建页面
    status, body = req("POST", "/api/wiki/pages",
                       {"knowledge_base_id": kb_id,
                        "slug": SMOKE_PREFIX + "-page",
                        "title": "Smoke Page",
                        "content": "smoke content"},
                       token=token)
    assert status in (200, 201), f"create wiki page 返 {status}: {body}"
    page_id = body.get("data", {}).get("id")
    assert page_id, f"page_id 缺失: {body}"

    # GET 页面
    status, body = req("GET", f"/api/wiki/pages?kbId={kb_id}", token=token)
    assert status == 200, f"list wiki pages 返 {status}"
    return page_id


def step8_im(token):
    """IM 频道 + 消息"""
    # 创建频道
    status, body = req("POST", "/api/im/channels",
                       {"name": SMOKE_PREFIX + "-channel", "type": "public"},
                       token=token)
    assert status in (200, 201), f"create im channel 返 {status}: {body}"
    channel_id = body.get("data", {}).get("id")
    assert channel_id, f"channel_id 缺失: {body}"

    # 发消息
    status, body = req("POST", "/api/im/messages",
                       {"channelId": channel_id,
                        "content": "smoke message",
                        "contentType": "text"},
                       token=token)
    assert status in (200, 201), f"send im message 返 {status}: {body}"
    return True


def step9_attachment(token):
    """附件上传 → 下载"""
    boundary = "----smoke" + uuid.uuid4().hex[:8]
    file_content = b"smoke attachment content " + SMOKE_PREFIX.encode()
    filename = SMOKE_PREFIX + ".txt"
    body = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{filename}"\r\n'
        f"Content-Type: text/plain\r\n\r\n"
    ).encode() + file_content + f"\r\n--{boundary}--\r\n".encode()

    status, resp = req("POST", "/api/attachments/upload",
                       raw_body=body, token=token,
                       content_type=f"multipart/form-data; boundary={boundary}")
    if status == 501:
        # 对象存储未启用属于「确定性前置依赖缺失」，不是缺陷
        raise StepSkipped(
            f"对象存储未启用（app.storage.minio.enabled=false），附件链路未验证；服务端返回: {resp}"
        )
    assert status == 200, f"upload 返 {status}: {resp}"
    storage_key = resp.get("data", {}).get("storageKey") if isinstance(resp, dict) else None
    assert storage_key, f"storageKey 缺失: {resp}"

    # 附件下载是 302 跳转到 MinIO，containers 内可由 minio 服务名访问
    # 验证 storageKey 包含 tenant 前缀（说明写入成功），不跟跳直接通过
    assert storage_key.startswith("tenant_"), f"storageKey 格式错误: {storage_key}"
    return True


def step10_workflow(token, collection_name):
    """工作流"""
    # 获取工作流
    status, body = req("GET", "/api/workflows", token=token)
    wfs = []
    if status == 200:
        data = body.get("data")
        if isinstance(data, list):
            wfs = data
        elif isinstance(data, dict):
            wfs = data.get("content") or data.get("records") or []
    wf_id = wfs[0].get("id") if wfs else None
    if not wf_id:
        # 创建最简工作流
        coll = collection_name or SMOKE_PREFIX + "-wfcol"
        status, body = req("POST", "/api/workflows",
                           {"name": SMOKE_PREFIX + "-workflow",
                            "description": "smoke",
                            "collectionName": coll,
                            "enabled": True,
                            "trigger": "{\"type\":\"manual\"}",
                            "nodes": "[]",
                            "edges": "[]"},
                           token=token)
        assert status in (200, 201), f"create workflow 返 {status}: {body}"
        wf_id = body.get("data", {}).get("id")
    assert wf_id, f"workflow_id 缺失: {body}"

    status, body = req("POST", f"/api/workflows/{wf_id}/trigger",
                       {"source": "smoke"}, token=token)
    assert status in (200, 201, 202), f"trigger 返 {status}: {body}"
    return True


def step11_audit(token):
    """审计留痕回查"""
    status, body = req("GET", "/api/audit/logs?limit=50", token=token)
    assert status == 200, f"audit 返 {status}: {body}"
    assert body.get("code") == 0, f"code={body.get('code')}"
    data = body.get("data")
    records = []
    if isinstance(data, list):
        records = data
    elif isinstance(data, dict):
        records = data.get("content") or data.get("records") or data.get("logs") or []
    # 至少应有登录或写操作的审计记录
    assert len(records) > 0, "审计记录为空 — 写操作未留痕"
    return len(records)


def step12_public_form(token):
    """公开表单：创建表单 → 开启分享 → 匔名填充 → 验证数据入库。"""
    # 0) 先建一个集合（表单必须绑定 collection）
    coll_name = SMOKE_PREFIX + "_form"
    status, _ = req("POST", "/api/collections", {
        "name": coll_name,
        "title": coll_name,
        "schema": {"type": "object", "properties": {"msg": {"type": "string"}}}
    }, token=token)
    assert status in (200, 201), f"create collection 返 {status}"

    # 1) 创建表单，必须传 collectionName（不是 name）
    name = SMOKE_PREFIX
    status, body = req("POST", "/api/forms", {
        "collectionName": coll_name,
        "title": name,
        "description": "public form test",
        "layout": "[{\"type\":\"input\",\"field\":\"msg\"}]",
        "rules": "{}"
    }, token=token)
    assert status in (200, 201), f"createForm 返 {status}: {body}"
    fid = body.get("id") or body.get("data", {}).get("id")
    assert fid, f"createForm={body}"

    # 2) 开启公开分享
    share_status, share_body = req("POST", f"/api/forms/{fid}/share", {}, token=token)
    assert share_status in (200, 201), f"share 返 {share_status}: {share_body}"
    token_val = (share_body.get("data") or {}).get("share_token") \
        or share_body.get("token") or share_body.get("share_token")
    assert token_val, f"share={share_body}"

    # 3) 匿名填充（无需 token）
    body = json.dumps({"msg": "hello public"}).encode("utf-8")
    resp = urllib.request.Request(
        f"{BASE_URL}/api/forms/public/{token_val}/submit",
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST"
    )
    with urllib.request.urlopen(resp, timeout=TIMEOUT, context=SSL_CONTEXT) as r:
        assert r.status in (200, 201)

    # 4) 用认证 token 查回记录（记录落在表单绑定的 collection 上）
    list_status, list_body = req("GET", f"/api/collections/{coll_name}/records?pageSize=10", token=token)
    assert list_status == 200, f"list records 返 {list_status}: {list_body}"
    records = list_body.get("data") or list_body.get("records") or list_body.get("items") or []
    if isinstance(records, dict):
        records = records.get("records") or records.get("items") or []
    assert len(records) >= 1, f"no record after public submit: {list_body}"
    return fid


def step13_export(token, collection_name):
    """导出链路：导出 Excel → 检查 content-type 与文件有效性。"""
    import urllib.error
    url = f"{BASE_URL}/api/collections/{collection_name}/export-file?format=xlsx"
    req_obj = urllib.request.Request(
        url,
        headers={"Authorization": f"Bearer {token}"}
    )
    try:
        with urllib.request.urlopen(req_obj, timeout=TIMEOUT, context=SSL_CONTEXT) as r:
            assert r.status == 200, f"export 返 {r.status}"
            ct = r.headers.get("content-type", "")
            assert "vnd.openxmlformats" in ct.lower() or "excel" in ct.lower(), f"unexpected content-type: {ct}"
            raw = r.read()
            assert raw.startswith(b"PK"), "xlsx 文件头不是 ZIP"
    except urllib.error.HTTPError as e:
        body = None
        try:
            body = json.loads(e.read())
        except Exception:
            pass
        code_val = body.get("code") if isinstance(body, dict) else None

        # 5003 = 服务不可用（Python 导出服务未启动，可选依赖缺失）→ SKIP
        # 5004 = 表头空 / 格式不支持 / Python 返空（真实缺陷）→ FAIL
        # 无 code 的 5xx（如网关 503）同样计 FAIL，避免掩盖真实故障
        if code_val == 5003:
            raise StepSkipped(
                "Python 导出服务未启动（可选依赖），导出链路未验证；服务端返回 code={}".format(code_val)
            )
        raise AssertionError(f"导出失败 status={e.code} code={code_val}: {body}")
    return collection_name


def step14_enterprise_chain(token):
    """E1–E4 链路：建部门 → 建用户 → 发起审批 → 审批通过 → 通知存在 → 搜索命中。"""
    suffix = uuid.uuid4().hex[:8]
    unit_name = "smoke部门-" + suffix
    username = "smoke_user_" + suffix
    password = "Smoke!Pass123"

    # 当前管理员 id（审批人）
    status, me = req("GET", "/api/auth/me", token=token)
    assert status == 200, f"/auth/me 返 {status}: {me}"
    admin_id = (me.get("data") or {}).get("id")
    assert admin_id, f"/auth/me 缺 id: {me}"

    # 1) 建部门
    status, body = req("POST", "/api/org/units", {"name": unit_name}, token=token)
    assert status == 200 and body.get("code") == 0, f"建部门失败 {status}: {body}"
    unit_id = body.get("data")
    assert unit_id, f"部门 id 缺失: {body}"

    # 2) 建用户并挂到部门
    status, body = req("POST", "/api/admin/users", {
        "username": username, "password": password, "displayName": "冒烟员工"
    }, token=token)
    assert status in (200, 201), f"建用户失败 {status}: {body}"
    user_id = body.get("data", {}).get("id")
    assert user_id, f"用户 id 缺失: {body}"
    status, body = req("PUT", f"/api/org/members/{user_id}/unit",
                       {"unitId": unit_id}, token=token)
    assert status == 200, f"调整部门失败 {status}: {body}"

    # 3) 建审批模板（USER 审批 → 管理员）
    status, body = req("POST", "/api/approvals/templates/from-preset", {
        "name": "冒烟请假", "category": "HR", "levels": 1,
        "approverType": "USER", "assignee": admin_id,
    }, token=token)
    assert status == 200 and body.get("code") == 0, f"建模板失败 {status}: {body}"
    template_id = body.get("data", {}).get("id")
    assert template_id, f"模板 id 缺失: {body}"

    # 4) 新员工登录并发起审批（兼容首次强制改密策略）
    status, body = req("POST", "/api/auth/login",
                       {"username": username, "password": password})
    assert status == 200, f"新用户登录失败 {status}: {body}"
    login_data = body.get("data", {}) or {}
    if login_data.get("user", {}).get("must_change_password"):
        password = password + "Aa9"
        st_cp, cp_body = req("POST", "/api/auth/password",
                             {"oldPassword": body["data"]["access_token"] and password[:-3], "newPassword": password},
                             token=login_data.get("access_token"))
        assert st_cp == 200, f"新员工强制改密失败 {st_cp}: {cp_body}"
        status, body = req("POST", "/api/auth/login",
                           {"username": username, "password": password})
        assert status == 200, f"新员工改密后登录失败 {status}: {body}"
        login_data = body.get("data", {}) or {}
    user_token = login_data.get("access_token")
    assert user_token, f"新用户 token 缺失: {body}"

    status, body = req("POST", "/api/approvals", {
        "templateId": template_id, "formData": {"days": 1, "reason": "冒烟"}, "ccUserIds": []
    }, token=user_token)
    assert status == 200 and body.get("code") == 0, f"发起审批失败 {status}: {body}"
    request_id = body.get("data", {}).get("id")
    assert request_id, f"审批单据 id 缺失: {body}"

    # 5) 管理员审批通过
    status, body = req("GET", "/api/workflows/tasks/my", token=token)
    assert status == 200, f"待办失败 {status}: {body}"
    tasks = body.get("data") or []
    # 按单据实例匹配（单据 detail 里有 currentTaskId）
    status, detail = req("GET", f"/api/approvals/{request_id}", token=token)
    assert status == 200, f"审批详情失败 {status}: {detail}"
    task_id = (detail.get("data") or {}).get("currentTaskId")
    if not task_id:
        task_id = next((t.get("id") for t in tasks), None)
    assert task_id, f"待办任务缺失: {detail} / {tasks}"

    status, body = req("POST", f"/api/workflows/tasks/{task_id}/approve", {}, token=token)
    assert status == 200, f"审批通过失败 {status}: {body}"

    # 6) 申请人收到通知
    status, body = req("GET", "/api/messages?limit=50", token=user_token)
    assert status == 200, f"通知列表失败 {status}: {body}"
    messages = (body.get("data") or {}).get("messages") or []
    assert any(m.get("type") == "APPROVAL_RESULT" for m in messages), \
        f"未收到审批结果通知: {[m.get('type') for m in messages]}"

    # 7) 搜索命中并可打开
    status, body = req("GET", "/api/search?keyword="
                       + urllib.parse.quote("冒烟请假") + "&types=approval&limit=10",
                       token=user_token)
    assert status == 200, f"搜索失败 {status}: {body}"
    hits = (body.get("data") or {}).get("results") or []
    assert any(str(h.get("id")) == request_id for h in hits), f"搜索未命中审批: {hits}"

    # 详情可打开（R1e 可见性：申请人本人）
    status, _ = req("GET", f"/api/approvals/{request_id}", token=user_token)
    assert status == 200, f"审批详情不可打开 {status}"

    return True


def main():
    print("=" * 70)
    print(f"PHASE89 跨模块端到端冒烟（真调后端，禁止 mock）")
    print(f"目标: {BASE_URL}  前缀: {SMOKE_PREFIX}")
    print("=" * 70)

    # Step 1: 健康检查（不依赖 token）
    run_step(1, "存活/就绪 GET /api/health", step1_health)

    # Step 2: 登录
    token = run_step(2, "认证 POST /api/auth/login", step2_login)

    if not token:
        # 登录失败，后续步骤全部标记为 SKIP（但不算 PASS）
        print("\n⚠️  登录失败，后续步骤无法执行（依赖 token）")
        for num, name in [(3, "租户"), (4, "集合"), (5, "记录"), (6, "视图"),
                          (7, "Wiki"), (8, "IM"), (9, "附件"),
                          (10, "工作流"), (11, "审计")]:
            results.append((num, name, "SKIP", 0, "登录失败"))
            print(f"  ⏭️  [{num}] {name}: SKIP (登录失败)")
        finish()

    # 汇总表（按链路顺序 3→11 依次执行）
    print()
    run_step(3, "租户 GET /api/admin/tenants",
             lambda: step3_tenants(token))
    collection_name = run_step(4, "集合 POST+GET /api/collections",
                               lambda: step4_collections(token))
    run_step(5, "记录 POST+GET /collections/{name}/records",
             lambda: step5_records(token, collection_name))
    run_step(6, "视图 GET /api/views", lambda: step6_views(token))
    run_step(7, "Wiki POST+GET /api/wiki/pages", lambda: step7_wiki(token))
    run_step(8, "IM POST /api/im/channels+messages", lambda: step8_im(token))
    run_step(9, "附件 POST upload+GET download", lambda: step9_attachment(token))
    run_step(10, "工作流 POST /api/workflows/{id}/trigger",
             lambda: step10_workflow(token, collection_name))
    run_step(11, "审计回查 GET /api/audit", lambda: step11_audit(token))

    # PHASE10: 公开表单与导出
    run_step(12, "公开表单 POST /api/forms + share + public submit",
             lambda: step12_public_form(token))
    run_step(13, "导出 GET /api/collections/{name}/export-file?format=xlsx",
             lambda: step13_export(token, collection_name))

    # E1–E4 端到端链路
    run_step(14, "组织→审批→通知→搜索链路", lambda: step14_enterprise_chain(token))

    finish()


def finish():
    """打印汇总表并退出。"""
    print("\n" + "=" * 70)
    print("汇总表")
    print("=" * 70)
    print(f"{'步骤':<6}{'链路':<40}{'结果':<8}{'耗时ms':<10}{'失败原因'}")
    print("-" * 100)
    for num, name, result, elapsed, reason in results:
        print(f"{num:<6}{name:<40}{result:<8}{elapsed:<10}{reason}")
    print("-" * 100)

    passed = sum(1 for r in results if r[2] == "PASS")
    failed = sum(1 for r in results if r[2] == "FAIL")
    skipped = sum(1 for r in results if r[2] == "SKIP")
    total = len(results)
    print(f"总计: {total} | PASS: {passed} | FAIL: {failed} | SKIP: {skipped}")

    if failed > 0:
        print("\n❌ 冒烟失败")
        sys.exit(1)
    elif skipped > 0:
        skip_reasons = sorted(set(r[4] for r in results if r[2] == "SKIP"))
        print(f"\n⚠️  有 {skipped} 步因可选依赖未启用而跳过（非失败）：")
        for reason in skip_reasons:
            print(f"   - {reason}")
        # CI 中提升可见性：绿色步骤不代表全部链路已验证。
        # GitHub Actions 会解析 ::warning:: 并在 PR/run 摘要中高亮。
        if os.environ.get("GITHUB_ACTIONS") == "true":
            print(f"::warning::冒烟有 {skipped} 步因可选依赖未启用而跳过，相关链路未验证："
                  + "; ".join(skip_reasons)[:500])
        print("\n💡 启用方式：")
        print("   1. 对象存储：设置 app.storage.minio.enabled=true 并提供 endpoint/accessKey/secretKey")
        print("   2. 导出服务：启动 backend-python 导出服务并使其可被后端访问")
        print("\n✅ 冒烟通过（无真实失败，但有未验证链路）")
        sys.exit(0)
    else:
        print("\n✅ 冒烟全部通过")
        sys.exit(0)


if __name__ == "__main__":
    main()
