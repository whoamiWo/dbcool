# DBCool 管理员手册与生产运维基线

> 适用对象：系统管理员、IT 运维人员  
> 部署目标：`192.168.3.14`（Docker Compose 私有化部署）

---

## 1. 上线第一天必做（安全基线清单）

| 序号 | 检查项 | 当前系统行为 | 操作步骤 |
|---|---|---|---|
| 1 | 管理员密码状态 | 现场 `admin` 已于 2026-12-29 完成改密（数据库实测 `must_change_password=false`）；通过界面新建员工或由管理员重置密码的账号仍会自动标记 `must_change_password=true` 强制改密 | 妥善保管 admin 密码；新员工首次登录按页面提示设置强密码（≥8位、字母+数字、不含用户名）→ 旧密码与旧会话立即失效 |
| 2 | 密码复杂度 | 服务端统一 `PasswordPolicy`：≥8 位、含字母和数字、不含用户名、非弱口令黑名单 | 全局强制，无需配置 |
| 3 | 暴力破解防护 | ① 单账号连续错 5 次锁 15 分钟；② 登录接口按 `IP` 限流默认 `60 次/5 分钟`（解决旧版 5 次/5 分钟导致全公司共用出口 IP 连坐 429 问题，可用环境变量 `RATELIMIT_LOGIN_LIMIT` 调节） | 全局强制开启 |
| 4 | HTTPS 证书 | 内网已启用自签证书（`certs-active/`，含 `IP:192.168.3.14` SAN），`http://192.168.3.14` 已 301 跳转到 `https://192.168.3.14:5443`，HTTPS 返回 200 | 正式对外使用前替换为企业证书：将 `fullchain.pem` 与 `privkey.pem`（**文件类型，不是目录**）放入 `~/dbcool/certs-active/`，重启 `nocobase-frontend`。自签证书浏览器会提示不受信任，生产上线必须更换 |
| 4b | CORS 白名单 | 后端通过 `APP_CORS_ALLOWED_ORIGINS` / `SPRING_APPLICATION_JSON` 放行实际访问来源 `https://192.168.3.14:5443`，浏览器登录与业务请求 200 | 更换域名或端口时同步更新 `.env` 的 `APP_CORS_ALLOWED_ORIGINS` 并重建 `nocobase-backend-java`，否则浏览器带 Origin 的请求会被拒（403 Invalid CORS request） |
| 5 | 数据库/Redis/MinIO 端口 | 均仅绑定在宿主机 `127.0.0.1`，外网不可直接连接 | 保持现状，切勿改为 `0.0.0.0` |
| 6 | 备份策略 | 提供 `scripts/dbcool-backup.sh` 与 `scripts/dbcool-restore.sh` | 见第 4 节「备份与恢复」 |

---

## 2. 组织人员与角色管理

路径：**左下角「管理后台」→「用户管理」**（仅 `admin` 可见，普通成员左侧不显示「管理后台」）。

### 2.1 新建员工
1. 点击「新建用户」，填写用户名、初始密码（≥8位含字母数字）、真实姓名，并可选择「直属上级」。
2. 新用户自动拥有普通成员角色 `user`，首次登录强制改密。
3. 若后端 `roles` 表中不存在 `user` 角色，请先在角色管理中创建名为 `user` 的角色。

### 2.2 配置直属上级（上级审批 MANAGER 的前提）
1. 在用户列表找到该员工，点击 **「查看权限」** 展开详情。
2. 在 **「直属上级与角色分配」** 中选择上级，点击「保存」。
3. 保存后，`approverType = MANAGER` 的审批模板会立即解析该员工的上级作为审批人。

### 2.3 重置员工密码
- 展开该员工详情，在「重置登录密码」中输入新初始密码点击「重置」。
- 系统会：吊销该员工全部 Refresh Token、标记 `must_change_password=true`、清除失败锁定计数。

---

## 3. 开通标准审批模板与业务台账

路径：**左侧「审批中心」→ 右侧下方展开「模板配置（管理员）」**。

### 3.1 一键开通标准模板
点击 **「一键开通标准审批模板」**，系统自动创建两个模板（若已存在同名绑定模板的会自动跳过）：

| 模板名称 | 审批人规则 | 绑定业务表 | 状态字段 |
|---|---|---|---|
| 请假申请 | 直属上级（MANAGER） | `leave_requests`（请假管理） | `status` |
| 费用报销 | 直属上级（MANAGER） | `expense_claims`（费用报销） | `status` |

**闭环机制说明**：
- 模板绑定 `bindCollection` 后，员工在审批中心提交申请且未显式关联已有记录 ID 时，系统会自动在绑定业务表中插入一条记录并写入 `status = "审批中"`。
- 审批终态（`APPROVED` / `REJECTED` / `CANCELED`）统一触发 `ApprovalService.onApprovalStatusChanged` 回写台账状态字段，并写入审计日志（`approval.approved` / `approval.rejected` / `approval.canceled`）。

### 3.2 自建审批模板
- 支持选择「直属上级审批」或「指定人审批」，填写模板名称、分类和级数（多级模板按顺序串行流转）。

### 3.3 业务权限模型（安全说明）
- **元数据管理收口**：新建/删除数据表、修改字段、批量 CSV 导入、字段结构变更均要求 `ADMIN` 角色。
- **默认最小权限（默认拒绝）**：新建业务表**只为 `admin` 角色**播种管理员权限，**不再自动给普通 `user` 角色放权**。普通成员要访问某张表，必须由管理员在「角色权限 / 行策略」中显式授予 `READ`（及需要的 `CREATE`/`UPDATE`/`DELETE`）动作权限与对应的行级策略（例如仅本人数据 `created_by == $currentUser`，或部门数据范围）。
- **关于 V86 与 V87**：
  - 旧版本中的 V86 迁移曾给存量业务表的 `user` 角色批量写入默认 `ACTION` 权限与行策略；V86 迁移文件保持原字节不动（避免 Flyway 校验失败），由后续 **V87 迁移**精确清理“V86 本次新插入且未被人工改动特征”的默认放权行（含 V86 后被删集合遗留的孤儿放权；V86 之前或窗口之外人工配置的权限保留）。被清理的行先归档到 `acl_v87_revoked_archive` 表，可回滚。
  - **现场状态（2026-12-31 已执行）**：`192.168.3.14` 已随 `2.1.6-usability7` 执行 V87，精确撤销并归档了 **44 条 `acl_policies` + 33 条 `acl_row_policy`（共 77 条）**；当前普通 `user` 角色已不再持有任何 V86 默认放权（数据库中现存 27 条行策略均属于窗口外的既有配置）。
  - 请管理员立即在「角色权限 / 行策略」中按实际岗位职责为 `user` 或业务角色显式配置权限并授权员工使用；不要依赖默认放权。
- **行策略匹配原则**：若某表/某动作配置了行策略集合，但当前用户所属角色没有任何一条策略适用，系统按**拒绝访问**处理（fail-closed），不会隐式放行。

### 3.4 管理员显式授权操作步骤（2026-12-31 实测）

> 本节命令已在本地隔离容器栈（真实 PostgreSQL + 真实 Java 后端，接口与 `192.168.3.14` 当前运行的 `2.1.6-usability7` 一致）上逐条实测通过；**并于 2026-12-31 18:19–18:22 在 `192.168.3.14`（`2.1.6-aclfix`）完成现场全链路实测 29/29 PASS**（管理员临时改密 → 建测试员工/角色 → 默认拒绝 403 → ACTION/FIELD 授权 → 行策略 → 撤权 → 删除测试数据 → **恢复 admin 原密码哈希并核验 `failed_login_attempts=0`**，现场库保持 `users=1/roles=2/acl_policies=128/acl_row_policy=27` 与测试前一致）。

**先看界面可用性（重要）**：
- `2.1.6-usability7` 的 **「行级权限」页面（`/admin/row-acl`）可用**，可直接在页面新增/编辑/删除行策略（对象下拉读取 `/api/collections`）。
- `2.1.6-usability7` 的 **「权限配置」页面（`/admin/acl`）存在缺陷**：授权对象下拉写死只有 `customer`，类型含后端不消费的 `ROW`，且 `FIELD` 不提交 `action`（写入 `action=NULL` 不生效）。**在升级到包含前端修复的新镜像之前，业务表的 ACTION / FIELD 策略请按本节用管理 API（curl）配置**；新镜像已修复为动态集合下拉、仅 ACTION/FIELD 且 `FIELD` 默认 `READ`、可选数据范围。
- 所有管理写操作均写审计日志，不要用 SQL 直接插表（会绕过审计）。

**准备变量**（在能访问目标机的终端执行；目标机 HTTPS 为内网自签证书，故用 `-k`；若已换企业 CA 改为 `--cacert /path/to/ca.pem`）：

```bash
BASE="https://192.168.3.14:5443"
ADMIN_TOKEN=$(curl -sk -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<管理员密码>"}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["access_token"])')
# 查看表名（name）与显示名（title）
curl -sk "$BASE/api/collections" -H "Authorization: Bearer $ADMIN_TOKEN" \
  | python3 -c 'import sys,json;[print(x["name"], x.get("title")) for x in json.load(sys.stdin)["data"]]'
```

**步骤 1：确认未授权默认拒绝**（用测试员工账号，首次登录须先改密）：

```bash
# 员工初始 token
EMP_TOKEN=$(curl -sk -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
  -d '{"username":"<员工用户名>","password":"<初始密码>"}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["access_token"])')
# 首次登录/被重置后改密（之后用新密码重新登录）
curl -sk -X POST "$BASE/api/auth/password" -H "Authorization: Bearer $EMP_TOKEN" -H 'Content-Type: application/json' \
  -d '{"oldPassword":"<初始密码>","newPassword":"<新密码>"}'
# 未授权访问任意业务表 → 403 ACL 拒绝
curl -sk -o /dev/null -w "HTTP=%{http_code}\n" "$BASE/api/collections/<表名>/records" \
  -H "Authorization: Bearer $EMP_TOKEN"
```

**步骤 2：建业务角色并绑定给员工**（也可复用内置 `user` 角色 `00000000-0000-0000-0000-000000000011`；按角色分别授权更利于按岗位收口）：

```bash
ROLE_ID=$(curl -sk -X POST "$BASE/api/admin/roles" -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"emp_clerk","description":"普通员工-台账经办"}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["id"])')
# 绑定角色（无请求体；成功返回 {"message":"assigned","code":0}）
curl -sk -X POST "$BASE/api/admin/users/<员工用户UUID>/roles/$ROLE_ID" -H "Authorization: Bearer $ADMIN_TOKEN"
```

**步骤 3：授予表级动作权限（ACTION）**：

```bash
# action 取值：CREATE / READ / UPDATE / DELETE；按需逐条授予
curl -sk -X POST "$BASE/api/admin/acl" -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -d "{\"roleId\":\"$ROLE_ID\",\"type\":\"ACTION\",\"subject\":\"<表名>\",\"action\":\"READ\",\"config\":\"{}\",\"data_scope_type\":\"ALL\"}"
# 授权后员工列表接口变为 200（立即生效，无缓存；撤权 DELETE /api/admin/acl/{id} 后同样立即恢复 403）
```

**步骤 4：字段级权限（FIELD，必须显式传 `action`）**：

```bash
# 读取隐藏字段 secret_note
curl -sk -X POST "$BASE/api/admin/acl" -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -d "{\"roleId\":\"$ROLE_ID\",\"type\":\"FIELD\",\"subject\":\"<表名>\",\"action\":\"READ\",\"config\":\"{\\\"hidden\\\":[\\\"secret_note\\\"],\\\"readonly\\\":[]}\",\"data_scope_type\":\"ALL\"}"
# 禁止修改字段 amount（UPDATE 时 hidden 即禁写字段；写入被拒返回 403）
curl -sk -X POST "$BASE/api/admin/acl" -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -d "{\"roleId\":\"$ROLE_ID\",\"type\":\"FIELD\",\"subject\":\"<表名>\",\"action\":\"UPDATE\",\"config\":\"{\\\"hidden\\\":[\\\"amount\\\"],\\\"readonly\\\":[]}\",\"data_scope_type\":\"ALL\"}"
```
注意：`config` 是 **JSON 字符串**（不是对象）；`FIELD` 不传 `action` 不会生效。

**步骤 5：行级策略（推荐在「行级权限」页面 `/admin/row-acl` 配置，或调 API）**：

```bash
curl -sk -X POST "$BASE/api/admin/row-acl" -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -d '{"collection":"<表名>","principal_type":"role","principal_id":"emp_clerk","action":"read",
       "expression":{"field":"title","op":"contains","value":"单据"},"priority":0,"enabled":true,"description":"仅标题含单据的行"}'
```
- `principal_type`：`role` 时 `principal_id` 填**角色名**；`user` 时填**用户 UUID**。
- `action`：`read` / `create` / `update` / `delete`。
- `expression.op`：`eq`、`neq`、`in`、`is_null`、`not_null`、`contains`；`value` 可用占位符 `$currentUser`（当前用户 UUID）与 `$currentRoles`（角色名数组），例如仅本人数据：`{"field":"created_by","op":"eq","value":"$currentUser"}`。
- 命中规则按角色 fail-closed：某表/动作配了行策略但当前用户无任何适用策略 → 拒绝访问；列表只返回命中行，非命中记录单条 GET 返回 **404**（不泄露存在性）。

**步骤 6：数据范围 `data_scope_type`（务必只设一种）**：

- 取值 `ALL` / `SELF` / `DEPT`（`CUSTOM` 直接返回 400「自定义数据范围（CUSTOM）暂不支持」）；`SELF` 按 `created_by = 当前用户` 过滤。
- **当前实现限制（实测确认）**：`AclEnforcer.resolveScopeKind` 会遍历该用户所属**全部角色**的所有策略，取**第一个非 `ALL` 的值**作为整个用户的全局数据范围，**不区分表和动作**。若同一用户既有 A 表 `ALL` 又有 B 表 `SELF`，A 表也会被按 `SELF` 过滤（实测该用户在 A 表可见 5 条时只能看到 0 条）。
- 因此：**对同一批员工不要在 A 表配 `SELF`、B 表配 `ALL` 混用**。需要按表/按人隔离时，统一用 `data_scope_type: "ALL"` + 上面的**行级策略**（如 `created_by == $currentUser`）实现；或为不同岗位建不同角色、且范围内的员工整体只使用同一种数据范围。

**步骤 7：撤权**：

```bash
# 列出角色策略并逐条删除
curl -sk "$BASE/api/admin/acl?roleId=$ROLE_ID" -H "Authorization: Bearer $ADMIN_TOKEN" \
  | python3 -c 'import sys,json;[print(p["id"]) for p in json.load(sys.stdin)["data"]]'
curl -sk -X DELETE "$BASE/api/admin/acl/<策略id>" -H "Authorization: Bearer $ADMIN_TOKEN"
# 删除行策略：DELETE /api/admin/row-acl/<id>
# 删除角色：DELETE /api/admin/roles/$ROLE_ID（会级联清理其 ACL 策略）
```

**2026-12-31 本地实测结论**（隔离容器栈，管理员 `admin` + 普通员工账号）：

| 检查项 | 结果 |
|---|---|
| 未授权访问业务表 | 403 `ACL 拒绝: user=<id> 不能 READ collection=<表>` |
| 授 ACTION `READ` 后 | 列表 200、单条详情 200 |
| FIELD `READ` 隐藏 `secret_note` | 返回记录不含 `secret_note`，`amount`/`title` 保留 |
| FIELD `UPDATE` 禁改 `amount` / 允许改 `title` | 改 `amount` 403、改 `title` 200 |
| 未授权 `DELETE` / `CREATE` | 403 |
| 行策略 `role=user, read, title contains 单据` | 列表仅返回命中行；非命中单条 GET 404；命中单条 200 |
| 仅给 `user` 配行策略时 `admin` 本人读取 | 0 条（fail-closed 生效；如需 admin 读取应为其角色配置策略或权限） |
| 撤权后 | 立即 403（`AclEnforcer` 每次实时查库，无缓存） |
| 权限配置页（`/admin/acl`）新建/列表/删除策略 | UI 可用（工作树新版前端）；`usability7` 旧前端按上文用 API |
| 行级权限页（`/admin/row-acl`）新增/删除 | 可用（`usability7` 与新版均可用） |
| 页面新建员工后删除员工（`DELETE /api/admin/users/{id}`） | 200（修复了事务内删除顺序导致 500 的缺陷，见验收报告 4.5） |
| **`192.168.3.14` 现场全链路（2026-12-31，`2.1.6-aclfix`）** | **29/29 PASS**：默认拒绝 403 → 建测试员工（首登强制改密）→ 建角色绑定 → ACTION READ 后列表 200 → FIELD READ 隐藏 `owner` → FIELD UPDATE 禁改 `amount`（403）但允许改 `stage`（200）→ 行策略只返回命中行 → 撤权立即 403 → 删除测试员工/角色/记录均 200 → admin 原密码哈希逐字节恢复、`failed_login_attempts=0`、库计数保持 `users=1/roles=2/acl_policies=128/acl_row_policy=27` |

---

## 4. 备份、恢复与升级回滚

### 4.1 日常数据库备份
将项目中的 `scripts/dbcool-backup.sh` 放到服务器 `/home/langchao/dbcool/scripts/` 后执行：

```bash
mkdir -p /home/langchao/dbcool/scripts /home/langchao/dbcool/backups
cp dbcool-backup.sh dbcool-restore.sh /home/langchao/dbcool/scripts/
chmod +x /home/langchao/dbcool/scripts/*.sh

# 手动执行一次备份（默认输出到 ~/dbcool/backups，保留最近 7 份）
bash /home/langchao/dbcool/scripts/dbcool-backup.sh --keep 7

# 建议加入 crontab：每天凌晨 2:00 自动备份
# 0 2 * * * /usr/bin/bash /home/langchao/dbcool/scripts/dbcool-backup.sh --keep 7 >> /home/langchao/dbcool/backups/cron.log 2>&1
```

脚本特性：使用 `pg_dump -Fc` 自定义压缩格式（在数据库容器内先写临时文件再 `docker cp` 出来，避免标准输出管道损坏二进制数据），随后用 `pg_restore --list` 校验 TOC 非空可读，体积下限默认 512B（可用环境变量 `DBCOOL_BACKUP_MIN_BYTES` 调整），生成 `.sha256` 校验和与 `.meta` 元数据（含 public 表数、PG 版本、用户数等），并打包配置目录为 tar.gz。
- 数据库容器解析优先级：`--container` / `PG_CONTAINER` > 运行中的 `nocobase-postgres` > compose `postgres` 服务 > 唯一运行中的 PostgreSQL 容器；存在多个候选且无法唯一确定时报错退出（exit 2），不会备份错库。旧脚本硬编码默认容器名 `nocobase-postgres` 与部分 compose 环境的 `nocobase-postgres-1` 不一致的问题已修复。
- 保留策略 `--keep N` 清理过期 dump 时会同步清理对应的 `.sha256` 和 `.meta` 文件。

### 4.2 数据库恢复
恢复脚本默认执行**隔离验证模式**（不改动源库）：自动用源库相同镜像启动一个一次性临时 PostgreSQL 容器，真实执行 `pg_restore --exit-on-error --single-transaction` 恢复备份，核对 public 表数与备份时 `.meta` 记录是否一致，完成后自动删除临时容器。

```bash
# 1) 默认：隔离恢复验证（推荐日常巡检和升级前必做，绝不碰生产库）
bash /home/langchao/dbcool/scripts/dbcool-restore.sh \
  --file /home/langchao/dbcool/backups/nocobase_YYYYMMDD_HHMMSS.dump

# 2) 原地覆盖生产库（高危）：必须同时提供 --in-place --confirm 和与 PG_DB 完全一致的 --confirm-db
#    脚本会自动：校验 SHA256 -> 先为当前库做一份安全快照并通过 pg_restore --list 验证 -> 暂停应用写容器
#    -> 单事务 pg_restore（失败整体回滚，不会留下半截库）-> 完成后重启应用容器
bash /home/langchao/dbcool/scripts/dbcool-restore.sh \
  --file /home/langchao/dbcool/backups/nocobase_YYYYMMDD_HHMMSS.dump \
  --in-place --confirm --confirm-db nocobase
```
- 默认强制校验同目录 `.sha256` 文件，缺失或摘要不匹配直接拒绝执行（特殊场景才可用 `--skip-checksum` 显式跳过，不建议在生产使用）。
- 如应用容器名不是默认的 `nocobase-backend-java` / `nocobase-backend-python` / `nocobase-crdt-service`，原地恢复时用 `--app-containers "容器1 容器2"` 指定需要在恢复期间暂停写入的应用容器。

### 4.3 镜像升级与回滚（2026-12-31 实测流程）

**当前目标机运行状态（全部已归入 Docker Compose 管理，project name 为 `nocobase`）**：
- `docker-compose.yml` 的 4 个应用镜像均走变量插值（`${BACKEND_JAVA_VERSION:-${APP_VERSION}}` 等），**不再硬编码 tag**；8 个容器均带 `com.docker.compose.*` 标签。
- 当前 `.env` 5 个版本键统一为 `2.1.6-usability7`（`APP_VERSION`、`BACKEND_JAVA_VERSION`、`BACKEND_PYTHON_VERSION`、`CRDT_SERVICE_VERSION`、`FRONTEND_VERSION`），产品版本号仍为 `2.1.6`。
- **切勿再用 `docker rm -f` + `docker run` 手工重建业务容器**：那样会再次产生无 Compose 标签的“游离容器”，导致后续 `docker compose up` / `scripts/upgrade.sh` 报 `container name ... is already in use`。所有启停、升级、回滚统一在 `/home/langchao/dbcool` 下走 `scripts/upgrade.sh` 或 `docker compose`。
- **kysec 注意事项**：本机开启 kysec 强制模式。从外部新拷贝/解压覆盖的 `.sh`、`.py` 文件须先执行 `/usr/sbin/kysec_set -n exectl -v original <绝对路径>`（文件属主执行即可，无需 sudo）才能被 `bash`/`python3` 运行；且不要用 `python3 - <<'EOF'`（stdin 会被拦截），可写成临时 `.py` 文件打标签后运行。

**升级前记录留档（已归档）**：
- 原始 `.env`、`docker-compose.yml` 与旧脚本：`/home/langchao/dbcool-backup-20261231-071218/`；归口前后 compose 快照：`/home/langchao/dbcool-preupgrade-snapshots/`。
- 升级前隔离验证备份：`backups/nocobase_20261231_071525.dump`；`upgrade.sh` 升级时自动备份：`backups/nocobase_20261231_072248.dump` 及 `config_20261231_072248.tar.gz`。

**若新版本出现严重问题需要回滚容器镜像**（V87 只删除 `user` 放权记录到归档表，schema 向后兼容）：

1. **仅回滚镜像（保留当前 ACL 清理结果）**：恢复 `.env` 升级前 5 个版本键并用 Compose 重启（不要删库、不要删 `flyway_schema_history` 的 V87 记录）：

```bash
cd /home/langchao/dbcool
# 先备份当前 .env
cp -a .env .env.rollback-ref
# 将 5 个版本键写回升级前值（注意改 .env 用保留 inode 的方式，或改完确认权限仍为 0600）：
#   APP_VERSION=2.1.6
#   BACKEND_JAVA_VERSION=2.1.6-usability3
#   BACKEND_PYTHON_VERSION=2.1.6
#   CRDT_SERVICE_VERSION=2.1.6
#   FRONTEND_VERSION=2.1.6-usability6
docker compose up -d --no-build --no-deps backend-java backend-python crdt-service frontend
docker compose ps
```

2. **若需同时恢复 V87 清理掉的 77 条权限**：按 `docs/upgrade-runbook.md` 第 5B 节执行归档回插 SQL（先事务内核对行数再 COMMIT；该 SQL 已于 2026-12-31 在现场归档表上实测可完整回插 44 + 33 行）。
3. **整库回滚（极端灾难场景，会覆盖升级后新数据）**：见 `docs/upgrade-runbook.md` 第 5C 节，使用 `scripts/dbcool-restore.sh --in-place --confirm --confirm-db nocobase`。

> 注意：回退到旧版 `usability3`/`usability6` 镜像只是应急止血——旧代码不含本轮登录防爆破、会话失效、审批回调幂等与分页安全修复，事后应重新升级到修复镜像。

### 4.4 健康检查与日志
```bash
# 容器健康状态（8/8 应为 healthy）
docker ps --format '{{.Names}}\t{{.Status}}'

# 后端健康检查接口（HTTP 80 会 301 跳转 HTTPS；直连 Java 容器端口或 HTTPS 自签 -k）
curl -sS http://127.0.0.1:8080/api/health
curl -sk https://127.0.0.1:5443/api/health

# 查看后端错误日志
docker logs --tail 200 --since 10m nocobase-backend-java | grep -iE "error|exception"

# 确认 Flyway 迁移版本
docker exec nocobase-postgres psql -U nocobase -d nocobase -c \
  "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;"
```
