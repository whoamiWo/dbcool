#!/usr/bin/env python3
"""
Phase 0 订单示例应用种子（**默认关闭**）

用途：为订单中心可行性验证预置一套可演示的“以订单为中心”示例应用：
  - 5 个集合：demo_customers / demo_products / demo_orders / demo_order_items / demo_order_tasks
  - 订单、明细、任务示例记录（含关联与公式字段）
  - 4 个视图：订单台账、订单看板、任务清单、任务看板
  - 1 个订单审批模板（绑定 demo_orders.status，审批回写“审批中/已通过/已驳回/已撤回”）
  - 2 条工作流：新建订单通知（on_create）、每日订单通报（cron）
  - 1 张 BI 报表：订单状态汇总（按状态汇总订单金额）

安全红线：
  演示数据不得污染生产 —— 必须显式开启：
      python3 scripts/seed-order-demo-data.py --seed-order-demo
  或设置环境变量 ORDER_DEMO_SEED=true。
  未显式开启时不写入任何数据，仅打印计划并 exit 0。

退出码：0 = 成功（含“未启用”空跑）；1 = 执行失败；2 = 参数/环境错误
"""
import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request

UUID_RE = re.compile(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-"
                     r"[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

BASE_URL = os.environ.get("DBCOOL_BASE_URL", "http://localhost:8080")
USERNAME = os.environ.get("DBCOOL_USERNAME", "admin")
PASSWORD = os.environ.get("DBCOOL_PASSWORD", "admin123")

COLLECTIONS = [
    {
        "name": "demo_customers",
        "title": "演示客户",
        "fields": [
            {"name": "name", "type": "text", "required": True, "label": "客户名称"},
            {"name": "company", "type": "text", "required": False, "label": "公司"},
            {"name": "phone", "type": "phone", "required": False, "label": "电话"},
            {"name": "email", "type": "email", "required": False, "label": "邮箱"},
            {"name": "level", "type": "select", "required": False, "label": "客户等级",
             "options": {"options": ["A", "B", "C"]}},
            {"name": "owner_id", "type": "text", "required": False, "label": "负责人ID"},
        ],
    },
    {
        "name": "demo_products",
        "title": "演示产品",
        "fields": [
            {"name": "name", "type": "text", "required": True, "label": "产品名称"},
            {"name": "sku", "type": "text", "required": True, "unique": True, "label": "SKU"},
            {"name": "category", "type": "select", "required": False, "label": "分类",
             "options": {"options": ["硬件", "软件", "服务"]}},
            {"name": "unit_price", "type": "currency", "required": False, "label": "单价"},
            {"name": "cost_price", "type": "currency", "required": False, "label": "成本价"},
            {"name": "active", "type": "boolean", "required": False, "label": "是否启用"},
        ],
    },
    {
        "name": "demo_orders",
        "title": "演示订单",
        "fields": [
            {"name": "order_no", "type": "text", "required": True, "unique": True, "label": "订单编号"},
            {"name": "customer", "type": "belongsTo", "required": False, "label": "客户",
             "options": {"target": "demo_customers"}},
            {"name": "order_date", "type": "date", "required": False, "label": "下单日期"},
            {"name": "status", "type": "select", "required": False, "label": "订单状态",
             "options": {"options": ["草稿", "审批中", "已通过", "已驳回", "已撤回", "处理中", "已完成"]}},
            {"name": "priority", "type": "select", "required": False, "label": "优先级",
             "options": {"options": ["低", "普通", "高", "紧急"]}},
            {"name": "owner_id", "type": "text", "required": False, "label": "负责人ID"},
            {"name": "total_amount", "type": "currency", "required": False, "label": "订单金额"},
            {"name": "remark", "type": "text", "required": False, "label": "备注"},
        ],
    },
    {
        "name": "demo_order_items",
        "title": "演示订单明细",
        "fields": [
            {"name": "order", "type": "belongsTo", "required": True, "label": "订单",
             "options": {"target": "demo_orders"}},
            {"name": "product", "type": "belongsTo", "required": True, "label": "产品",
             "options": {"target": "demo_products"}},
            {"name": "quantity", "type": "number", "required": True, "label": "数量"},
            {"name": "unit_price", "type": "currency", "required": False, "label": "单价"},
            {"name": "line_amount", "type": "formula", "required": False, "label": "行金额",
             "options": {"expression": "{quantity} * {unit_price}"}},
        ],
    },
    {
        "name": "demo_order_tasks",
        "title": "演示订单任务",
        "fields": [
            {"name": "order", "type": "belongsTo", "required": True, "label": "关联订单",
             "options": {"target": "demo_orders"}},
            {"name": "title", "type": "text", "required": True, "label": "任务标题"},
            {"name": "description", "type": "text", "required": False, "label": "任务说明"},
            {"name": "assignee_id", "type": "text", "required": False, "label": "负责人ID"},
            {"name": "status", "type": "select", "required": False, "label": "任务状态",
             "options": {"options": ["待处理", "处理中", "阻塞", "已完成"]}},
            {"name": "priority", "type": "select", "required": False, "label": "优先级",
             "options": {"options": ["低", "普通", "高", "紧急"]}},
            {"name": "due_date", "type": "date", "required": False, "label": "截止日期"},
            {"name": "progress", "type": "percent", "required": False, "label": "进度"},
            {"name": "feedback", "type": "text", "required": False, "label": "反馈/验收说明"},
        ],
    },
]

CUSTOMERS = [
    {"name": "云启科技", "company": "云启科技有限公司", "phone": "13800000001",
     "email": "yunqi@example.com", "level": "A"},
    {"name": "海川贸易", "company": "海川贸易有限公司", "phone": "13800000002",
     "email": "haichuan@example.com", "level": "B"},
    {"name": "华东制造集团", "company": "华东制造集团有限公司", "phone": "13800000003",
     "email": "huadong@example.com", "level": "A"},
]

PRODUCTS = [
    {"name": "企业版许可", "sku": "LIC-ENT", "category": "软件", "unit_price": 5000,
     "cost_price": 2000, "active": True},
    {"name": "实施服务", "sku": "SVC-IMPL", "category": "服务", "unit_price": 3000,
     "cost_price": 1500, "active": True},
    {"name": "年度运维", "sku": "SVC-OPS", "category": "服务", "unit_price": 1200,
     "cost_price": 300, "active": True},
]

ORDERS = [
    {
        "order_no": "SO-2026-001", "customer": "云启科技", "order_date": "2026-12-20",
        "status": "处理中", "priority": "高", "remark": "重点客户年度采购",
        "items": [("LIC-ENT", 2, 5000), ("SVC-IMPL", 1, 3000)],
        "tasks": [
            {"title": "完成客户环境部署", "description": "在客户内网完成安装与初始化",
             "status": "处理中", "priority": "高", "due_date": "2027-01-10",
             "progress": 60, "feedback": "环境已就绪，正在迁移基础数据"},
            {"title": "完成管理员培训", "description": "交付管理员操作手册并培训",
             "status": "待处理", "priority": "普通", "due_date": "2027-01-15",
             "progress": 0, "feedback": ""},
        ],
    },
    {
        "order_no": "SO-2026-002", "customer": "海川贸易", "order_date": "2026-12-26",
        "status": "审批中", "priority": "普通", "remark": "等待销售总监审批",
        "items": [("SVC-OPS", 4, 1200)],
        "tasks": [
            {"title": "复核合同条款", "description": "确认运维服务范围与响应时效",
             "status": "待处理", "priority": "普通", "due_date": "2027-01-06",
             "progress": 0, "feedback": ""},
        ],
    },
    {
        "order_no": "SO-2026-003", "customer": "华东制造集团", "order_date": "2026-12-30",
        "status": "草稿", "priority": "低", "remark": "待补充客户开票信息",
        "items": [("LIC-ENT", 1, 5000), ("SVC-OPS", 2, 1200)],
        "tasks": [],
    },
]

VIEWS = [
    {
        "collectionName": "demo_orders", "name": "order_demo_orders_table",
        "title": "订单台账", "type": "table",
        "config": json.dumps({
            "columns": [
                {"field": "order_no", "width": 160},
                {"field": "customer", "width": 180},
                {"field": "status", "width": 120},
                {"field": "priority", "width": 100},
                {"field": "total_amount", "width": 120},
                {"field": "owner_id", "width": 140},
            ],
            "pageSize": 20,
        }, ensure_ascii=False),
    },
    {
        "collectionName": "demo_orders", "name": "order_demo_orders_kanban",
        "title": "订单看板（按状态）", "type": "kanban",
        "config": json.dumps({"groupBy": "status", "cardTitleField": "order_no"},
                             ensure_ascii=False),
    },
    {
        "collectionName": "demo_order_tasks", "name": "order_demo_tasks_table",
        "title": "订单任务清单", "type": "table",
        "config": json.dumps({
            "columns": [
                {"field": "title", "width": 220},
                {"field": "order", "width": 160},
                {"field": "status", "width": 110},
                {"field": "priority", "width": 100},
                {"field": "due_date", "width": 130},
                {"field": "progress", "width": 90},
            ],
            "pageSize": 20,
        }, ensure_ascii=False),
    },
    {
        "collectionName": "demo_order_tasks", "name": "order_demo_tasks_kanban",
        "title": "订单任务看板（按状态）", "type": "kanban",
        "config": json.dumps({"groupBy": "status", "cardTitleField": "title"},
                             ensure_ascii=False),
    },
]

APPROVAL_TEMPLATE_NAME = "订单演示审批"
WORKFLOW_CREATE_NAME = "订单演示：新建订单通知"
WORKFLOW_DAILY_NAME = "订单演示：每日订单通报"
BI_REPORT_NAME = "order_demo_status_report"


def request(method: str, path: str, token: str = None, body=None):
    url = f"{BASE_URL}{path}"
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="ignore")
        return e.code, {"raw": raw[:300]}
    except Exception as e:  # noqa: BLE001
        return 0, {"error": str(e)}


def login():
    status, resp = request("POST", "/api/auth/login", body={"username": USERNAME, "password": PASSWORD})
    if status != 200:
        print(f"❌ 登录失败（HTTP {status}）：{resp}", file=sys.stderr)
        sys.exit(2)
    data = resp.get("data") or resp
    token = data.get("access_token") or data.get("token")
    if not token:
        print(f"❌ 登录响应中无 token：{resp}", file=sys.stderr)
        sys.exit(2)
    return token


def get_current_user(token: str) -> dict:
    status, resp = request("GET", "/api/auth/me", token)
    if status != 200 or not (resp.get("data") or {}).get("id"):
        print(f"❌ 获取当前用户失败（HTTP {status}）：{resp}", file=sys.stderr)
        sys.exit(2)
    return resp["data"]


def ensure_collection(token: str, spec: dict) -> None:
    name = spec["name"]
    status, _ = request("GET", f"/api/collections/{name}", token)
    if status == 200:
        print(f"ℹ️  集合 {name} 已存在，跳过创建")
        return
    st, rr = request("POST", "/api/collections", token, {
        "name": name, "title": spec["title"], "fields": spec["fields"],
    })
    if st not in (200, 201):
        print(f"❌ 创建集合 {name} 失败（HTTP {st}）：{rr}", file=sys.stderr)
        sys.exit(1)
    print(f"✅ 创建集合 {name}")


def relation_id(value):
    """把关联字段值（原始 UUID、{id,title} 或二次展开的字符串）归一化为 UUID。"""
    if isinstance(value, dict):
        value = value.get("id")
    if isinstance(value, str):
        m = UUID_RE.search(value)
        if m:
            return m.group(0)
    return value


def load_record_map(token: str, collection: str, key_field: str) -> dict:
    """返回 key_field 值 -> {id, ...} 的记录映射。"""
    status, resp = request("GET", f"/api/collections/{collection}/records?limit=500", token)
    mapping = {}
    if status != 200:
        return mapping
    for rec in (resp.get("data") or []):
        if not isinstance(rec, dict):
            continue
        val = rec.get(key_field)
        if val is None and isinstance(rec.get("extra"), dict):
            val = rec["extra"].get(key_field)
        val = relation_id(val)
        if val is not None and rec.get("id"):
            mapping[str(val)] = rec
    return mapping


def create_record(token: str, collection: str, payload: dict):
    st, rr = request("POST", f"/api/collections/{collection}/records", token, payload)
    if st not in (200, 201):
        print(f"⚠️  写入 {collection} 记录失败（HTTP {st}）：{rr}")
        return None
    data = rr.get("data") or {}
    return data.get("id")


def ensure_demo_data(token: str, admin_id: str) -> None:
    # 1) 客户
    existing_customers = load_record_map(token, "demo_customers", "name")
    for c in CUSTOMERS:
        if c["name"] in existing_customers:
            continue
        rid = create_record(token, "demo_customers", {**c, "owner_id": admin_id})
        if rid:
            existing_customers[c["name"]] = {"id": rid, **c}
    print(f"✅ 客户记录：共 {len(existing_customers)} 条")

    # 2) 产品
    existing_products = load_record_map(token, "demo_products", "sku")
    for p in PRODUCTS:
        if p["sku"] in existing_products:
            continue
        rid = create_record(token, "demo_products", p)
        if rid:
            existing_products[p["sku"]] = {"id": rid, **p}
    print(f"✅ 产品记录：共 {len(existing_products)} 条")

    # 3) 订单（含金额汇总）
    existing_orders = load_record_map(token, "demo_orders", "order_no")
    for o in ORDERS:
        if o["order_no"] in existing_orders:
            continue
        customer = existing_customers.get(o["customer"])
        if not customer:
            print(f"⚠️  订单 {o['order_no']} 缺少客户 {o['customer']}，跳过")
            continue
        total = sum(qty * price for _, qty, price in o["items"])
        payload = {
            "order_no": o["order_no"],
            "customer": customer["id"],
            "order_date": o["order_date"],
            "status": o["status"],
            "priority": o["priority"],
            "owner_id": admin_id,
            "total_amount": total,
            "remark": o["remark"],
        }
        rid = create_record(token, "demo_orders", payload)
        if rid:
            existing_orders[o["order_no"]] = {"id": rid, **payload}
    print(f"✅ 订单记录：共 {len(existing_orders)} 条")

    # 4) 明细
    existing_items = load_record_map(token, "demo_order_items", "order")
    items_by_order = {}
    for rec in existing_items.values():
        order_val = relation_id(rec.get("order"))
        items_by_order.setdefault(str(order_val), []).append(rec)
    created_items = 0
    for o in ORDERS:
        order = existing_orders.get(o["order_no"])
        if not order or items_by_order.get(str(order["id"])):
            continue
        for sku, qty, price in o["items"]:
            product = existing_products.get(sku)
            if not product:
                continue
            rid = create_record(token, "demo_order_items", {
                "order": order["id"], "product": product["id"],
                "quantity": qty, "unit_price": price,
            })
            if rid:
                created_items += 1
    print(f"✅ 订单明细：新增 {created_items} 条")

    # 5) 任务
    existing_tasks = load_record_map(token, "demo_order_tasks", "title")
    created_tasks = 0
    for o in ORDERS:
        order = existing_orders.get(o["order_no"])
        if not order:
            continue
        for t in o["tasks"]:
            if t["title"] in existing_tasks:
                continue
            rid = create_record(token, "demo_order_tasks", {
                "order": order["id"], "title": t["title"],
                "description": t["description"], "assignee_id": admin_id,
                "status": t["status"], "priority": t["priority"],
                "due_date": t["due_date"], "progress": t["progress"],
                "feedback": t.get("feedback", ""),
            })
            if rid:
                existing_tasks[t["title"]] = {"id": rid, **t}
                created_tasks += 1
    print(f"✅ 订单任务：新增 {created_tasks} 条（共 {len(existing_tasks)} 条）")


def ensure_views(token: str) -> None:
    for v in VIEWS:
        status, resp = request("GET", f"/api/views?collection={v['collectionName']}", token)
        exists = status == 200 and any(
            x.get("name") == v["name"] for x in (resp.get("data") or []))
        if exists:
            print(f"ℹ️  视图 {v['name']} 已存在，跳过")
            continue
        st, rr = request("POST", "/api/views", token, v)
        if st in (200, 201):
            print(f"✅ 创建视图 {v['name']}（{v['title']}）")
        else:
            print(f"⚠️  创建视图 {v['name']} 失败（HTTP {st}）：{rr}")


def ensure_approval_template(token: str, admin_id: str) -> None:
    status, resp = request("GET", "/api/approvals/templates", token)
    exists = status == 200 and any(
        t.get("name") == APPROVAL_TEMPLATE_NAME for t in (resp.get("data") or []))
    if exists:
        print(f"ℹ️  审批模板“{APPROVAL_TEMPLATE_NAME}”已存在，跳过")
        return
    st, rr = request("POST", "/api/approvals/templates/from-preset", token, {
        "name": APPROVAL_TEMPLATE_NAME,
        "category": "订单",
        "levels": 1,
        "approverType": "USER",
        "assignee": admin_id,
        "bindCollection": "demo_orders",
        "statusField": "status",
        "fields": [],
        "approvalKind": "ORDER",
    })
    if st in (200, 201):
        print(f"✅ 创建订单审批模板“{APPROVAL_TEMPLATE_NAME}”（绑定 demo_orders.status）")
    else:
        print(f"⚠️  创建审批模板失败（HTTP {st}）：{rr}")


def ensure_workflows(token: str) -> None:
    status, resp = request("GET", "/api/workflows?limit=100", token)
    existing = {w.get("name") for w in (resp.get("data") or [])} if status == 200 else set()

    if WORKFLOW_CREATE_NAME in existing:
        print(f"ℹ️  工作流“{WORKFLOW_CREATE_NAME}”已存在，跳过")
    else:
        st, rr = request("POST", "/api/workflows", token, {
            "name": WORKFLOW_CREATE_NAME,
            "title": WORKFLOW_CREATE_NAME,
            "description": "订单演示：新建订单即发送站内通知",
            "collectionName": "demo_orders",
            "enabled": True,
            "trigger": json.dumps({"type": "on_create", "collectionName": "demo_orders"}),
            "nodes": json.dumps([
                {"id": "n1", "type": "condition", "config": {"expression": "1 == 1"}},
                {"id": "n2", "type": "notification", "config": {
                    "title": "新订单已创建",
                    "body": "演示流程已触发：新建订单，请及时处理。",
                }},
            ]),
            "edges": "[]",
        })
        if st in (200, 201):
            print(f"✅ 创建工作流“{WORKFLOW_CREATE_NAME}”（on_create）")
        else:
            print(f"⚠️  创建工作流“{WORKFLOW_CREATE_NAME}”失败（HTTP {st}）：{rr}")

    if WORKFLOW_DAILY_NAME in existing:
        print(f"ℹ️  工作流“{WORKFLOW_DAILY_NAME}”已存在，跳过")
    else:
        st, rr = request("POST", "/api/workflows", token, {
            "name": WORKFLOW_DAILY_NAME,
            "title": WORKFLOW_DAILY_NAME,
            "description": "订单演示：每天 09:00 发送订单进度通报提醒",
            "collectionName": "demo_orders",
            "enabled": True,
            "trigger": json.dumps({"type": "cron", "expression": "0 0 9 * * *"}),
            "nodes": json.dumps([
                {"id": "n1", "type": "notification", "config": {
                    "title": "订单日报提醒",
                    "body": "请查看今日订单看板与待处理任务，及时跟进订单履约进度。",
                }},
            ]),
            "edges": "[]",
        })
        if st in (200, 201):
            print(f"✅ 创建工作流“{WORKFLOW_DAILY_NAME}”（每日 09:00 Cron）")
        else:
            print(f"⚠️  创建工作流“{WORKFLOW_DAILY_NAME}”失败（HTTP {st}）：{rr}")


def ensure_bi_report(token: str) -> None:
    status, resp = request("GET", "/api/bi/reports?collectionName=demo_orders", token)
    exists = status == 200 and any(
        r.get("name") == BI_REPORT_NAME for r in (resp.get("data") or []))
    if exists:
        print(f"ℹ️  BI 报表“{BI_REPORT_NAME}”已存在，跳过")
        return
    st, rr = request("POST", "/api/bi/reports", token, {
        "collectionName": "demo_orders",
        "name": BI_REPORT_NAME,
        "title": "订单状态汇总（演示）",
        "type": "PIVOT",
        "config": {
            "rows": ["status"],
            "columns": [],
            "values": [{"field": "total_amount", "agg": "SUM"}],
            "filters": [],
        },
    })
    if st in (200, 201):
        print(f"✅ 创建 BI 报表“{BI_REPORT_NAME}”（按状态汇总订单金额）")
    else:
        print(f"⚠️  创建 BI 报表失败（HTTP {st}）：{rr}")


def main():
    ap = argparse.ArgumentParser(description="Phase 0 订单示例应用种子（默认关闭，需显式开启）")
    ap.add_argument("--seed-order-demo", action="store_true", help="显式开启写入订单示例数据")
    ap.add_argument("--dry-run", action="store_true", help="只打印将执行的动作，不写入")
    args = ap.parse_args()

    enabled = args.seed_order_demo or os.environ.get("ORDER_DEMO_SEED", "").lower() in (
        "1", "true", "yes")

    print("=" * 64)
    print("Phase 0 订单示例应用种子")
    print("=" * 64)
    print(f"目标：{BASE_URL}")
    print(f"计划：{len(COLLECTIONS)} 个集合 / {sum(len(o['items']) for o in ORDERS)} 条明细 / "
          f"{sum(len(o['tasks']) for o in ORDERS)} 条任务 / {len(VIEWS)} 个视图 / "
          f"1 个审批模板 / 2 条工作流 / 1 张 BI 报表")

    if not enabled:
        print("\nℹ️  订单示例数据默认关闭（红线：不得污染生产）。")
        print("   需要写入时请显式开启其一：")
        print("     python3 scripts/seed-order-demo-data.py --seed-order-demo")
        print("     ORDER_DEMO_SEED=true python3 scripts/seed-order-demo-data.py")
        print("\n未写入任何数据。exit 0。")
        return 0

    if args.dry_run:
        print("\n--dry-run：仅打印动作，不写入。")
        for c in COLLECTIONS:
            print(f"  - 集合 {c['name']}（{c['title']}）：{len(c['fields'])} 个字段")
        print("  - 示例订单：{}".format(", ".join(o["order_no"] for o in ORDERS)))
        print("  - 视图：{}".format(", ".join(v["name"] for v in VIEWS)))
        print(f"  - 审批模板：{APPROVAL_TEMPLATE_NAME}")
        print(f"  - 工作流：{WORKFLOW_CREATE_NAME} / {WORKFLOW_DAILY_NAME}")
        print(f"  - BI 报表：{BI_REPORT_NAME}")
        return 0

    token = login()
    user = get_current_user(token)
    admin_id = user["id"]
    print(f"\n✅ 登录成功（用户 {user.get('username')} / {admin_id}）")

    for spec in COLLECTIONS:
        ensure_collection(token, spec)
    ensure_demo_data(token, admin_id)
    ensure_views(token)
    ensure_approval_template(token, admin_id)
    ensure_workflows(token)
    ensure_bi_report(token)

    print("\n✅ 订单示例应用种子完成。")
    print("   提示：行级/字段级 ACL 请按业务角色在「管理后台 → 权限配置」配置；")
    print("        示例订单 owner_id 已写入当前管理员 ID，便于配置 owner=$currentUser 策略。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
