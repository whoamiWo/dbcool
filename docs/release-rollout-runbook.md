# 发布、灰度与回滚 Runbook（PHASE110）

> 目标：值班同学可据此完成「版本发布与补发」「分批放量」与「快速回滚」，无需读部署脚本源码。
> 部署形态：Docker Compose 单机（无服务网格，不做流量染色）。
> 发布与补发（tag / `workflow_dispatch`）见 [§6](#6-发布与补发release--workflow_dispatch)。

---

## 1. 灰度（分批放量）

单机 Compose 没有蓝绿/金丝雀基础设施，灰度采用「**前置门禁 + 实例分批**」轻量方案：

### 1.1 分批原则

| 阶段 | 动作 | 前置门禁（必须全绿才进入下一阶段） |
|---|---|---|
| 0 预发 | 在 staging 环境完整部署 + 跑 `launch-final-verify.py` | 全部门禁 PASS |
| 1 内部 | 仅内部用户/管理员访问 | smoke + admin-authz + backup-e2e PASS |
| 2 小流量 | 放 10% 外部租户（白名单） | 观察告警 + 容量基线 |
| 3 全量 | 放开全部 | 容量拐点确认（见 §3） |

### 1.2 每阶段观察项

```bash
# 健康与资源
docker compose ps
# 容量基线（拐点 50 VU，PHASE102 T3）
./scripts/perf-load.sh --duration 30 --threads 8 --connections 50
# 告警
docker compose logs backend-python 2>&1 | grep -E "FAILED|alert" | tail -10
```

**判定**：QPS/P95 在容量基线内、无 5xx 激增、无备份/告警失败 → 进入下一阶段；任一超标 → 停止放量并回滚。

---

## 2. 快速回滚

### 2.1 触发条件

- 健康检查连续失败
- 5xx 错误率 > 阈值（`observability/alerts.yml` 的 5xx > 5% 规则触发）
- 备份/数据完整性异常
- 越权或数据泄露类安全事件

### 2.2 回滚步骤

```bash
# 一键回滚到上一个已知可用版本（tag 记录 + 带重试健康检查）
./deploy.sh rollback
```

`deploy.sh rollback` 行为（PHASE110 强化后）：
1. 读取 `.prev-deployed-tag` 得到回滚目标 tag
2. 校验 tag 非空、记录当前 → 目标 tag 对比
3. 用目标 tag 重新拉起
4. **带重试健康检查**（最多 6 次 × 10s，避免首次仍在启动时误判）
5. 仍不通 → 明确提示人工介入（不回退 tag）

### 2.3 数据兼容性说明

- 应用回滚只切镜像 tag，**PostgreSQL 数据不回滚**（数据库 schema 变更需另行评估）
- 若回滚涉及不兼容的 schema 变更，须先执行 `docs/backup-restore-runbook.md` 的恢复流程

### 2.4 V81–V85 迁移影响与回滚（N2 批次）

| 迁移 | 内容 | 对数据的影响 | 回滚语义 |
|---|---|---|---|
| **V81** | 通知类型纠偏：`workflow` → `WORKFLOW_NOTICE`；按 V79 安装时间边界把误标的 `WORKFLOW_FAILED` 回填为流程通知；新增 `messages.last_event_at` | 历史通知类型被改写；无 Flyway history 的库**不改数据**并 `RAISE NOTICE`；`last_event_at` 对旧行为空 | 类型回填**不可逆**（原始值未保留）→ 需从备份恢复；降级应用不需降级 DB |
| **V82** | `users.external_source/external_id/disable_reason` + `(tenant_id, source, external_id)` 唯一索引；历史 `external_id` 为**近似值**（WeCom/WeChat 为 12 位摘要，LDAP/OIDC 不回填） | 首次同步会用完整 id 覆盖近似值；同租户重复外部 id 会让迁移失败 → 先清理冲突再重跑，禁止删用户绕过 | 需备份恢复（索引与列） |
| **V83** | 钉钉审批外部绑定/回调事件表、`approval_template.external_config`、`approval_request.external_push_status/external_push_error` | 仅新增表/列，不改写历史审批归属；历史无绑定 request 保持本地流程 | 需备份恢复；回滚应用时须同时关闭钉钉外推 |
| **V84** | 回调事件主键改为 `(corp_id, event_id)`、回填 corpId；新增 `oidc_login_code`（仅存 code 哈希） | **孤儿事件（无法确定 corpId）会阻止升级** → 先对账清理再重跑；`oidc_login_code` 不含 JWT | 需备份恢复；回滚应用时须同时关闭 OIDC 与钉钉回调 |
| **V85** | 补列 `approval_callback_event.event_type/claimed_at`（`ADD COLUMN IF NOT EXISTS`，幂等） | 修复 V83 `CREATE TABLE IF NOT EXISTS` 在已有表上整体跳过、后续补列缺失导致的 Hibernate schema-validation 启动失败；`event_type` 默认 `'finish'`——`ApprovalCallbackEventService` 只接收 `instanceAction=finish` 的事件，历史落库事件必然都是 finish，默认值语义安全 | 仅新增列，降级应用不受影响（旧版本不读新列）；无需数据回滚 |

**发布前必读**：

- V81 通知回填与 V82 前缀回填都不可逆，回滚应用 ≠ 降级 DB；必须按 `docs/backup-restore-runbook.md` 恢复。
- 升级前确认目标容器内 `pg_dump/pg_restore` 可用且 `PG_CONTAINER` 固定；宿主缺 `pg_dump` 不构成失败依据。
- 备份/PITR 门禁在 `--release` 下 SKIP 即 FAIL，不得以历史 30/30 作为本次证据。

---

## 3. 容量与放量上限

来自 PHASE102 T3 容量基线：
- 拐点 **50 VU**（QPS 413/102/99 @ 20/50/100 VU，P95 153/274/517ms）
- 瓶颈：HikariCP 连接池 10 + IM 限流 30/60s
- 放量前确认目标并发在拐点内，否则先扩连接池或加实例

---

## 4. 可验证的回滚验收（红线：不得恒真）

| 验收 | 命令 | 期望 |
|---|---|---|
| tag 已记录 | `cat .last-deployed-tag` | 非空、与镜像一致 |
| 回滚后健康 | `./deploy.sh rollback` 末段 | `/api/health 通` |
| 回滚目标正确 | `docker inspect $(docker compose ps -q backend-java) \| grep -i image` | 含 PREV_TAG |
| 失败可感知 | 人为停库后 rollback | 健康检查 6 次后 **非 0 退出** |

> 最后一条为**可失败性验证**：必须实际制造一次「回滚后 /api/health 不通」确认 `err` 路径会 `exit 1`，不得仅凭代码走查宣布「能回滚」。

---

## 5. 关键文件

| 文件 | 作用 |
|---|---|
| `deploy.sh` | `prod`（阻断默认口令/主密钥、记录 tag）/ `rollback`（带重试健康检查） |
| `.last-deployed-tag` / `.prev-deployed-tag` | 分别记录当前部署 tag / 上一版回滚目标 tag；rollback 读取后者 |
| `scripts/launch-final-verify.py` | 上线前全量门禁编排 |
| `.github/workflows/release.yml` | tag 发布 / `workflow_dispatch` 补发；双架构 digest + manifest 校验 |
| `scripts/release-preflight-verify.py` | 发布前置静态校验（required 的 `🛡️ Regression Scripts` 内执行） |
| `docs/backup-restore-runbook.md` | 数据层恢复 |

---

## 6. 发布与补发（Release / workflow_dispatch）

> 发布由 `.github/workflows/release.yml` 执行：每个架构只推 digest，`manifest` job 组装并校验
> `linux/amd64` + `linux/arm64` 双架构与 OCI `revision`/`version` 标签，任一架构失败即阻断。

### 6.1 正式发布（tag 触发）

```bash
# 1) 本地前置校验（CI required 的 Regression Scripts 也会跑预检）
python3 scripts/version-consistency-verify.py
python3 scripts/release-preflight-verify.py

# 2) tag 必须与源码版本严格一致
TAG=v2.1.7
test "v$(tr -d '[:space:]' < VERSION)" = "$TAG"

# 3) 在目标提交创建 annotated tag 并推送，触发 release.yml
git tag -a "$TAG" -m "$TAG"
git push origin "$TAG"
```

发布成功后产出：

- 镜像 `ghcr.io/whoamiwo/dbcool/dbcool-{backend-java,backend-python,crdt-service,frontend}:2.1.7`，均含 `amd64` / `arm64`；
- GitHub Release，附件 `RELEASE_NOTES-v2.1.7.md` 与 `SHA256SUMS.txt`。

### 6.2 补发 / 重发（workflow_dispatch）

tag 已存在但流水线因临时故障（镜像源、网络、限流）失败时，**不要移动已发布的 tag**，用显式输入重跑：

```bash
gh workflow run release.yml --ref main -f tag=v2.1.7
gh run list --workflow=release.yml --limit 3
```

行为要点：

- `--ref main` 只是触发分支；`build` / `release` job 会 **checkout `tag` 指向的提交**，因此使用的是该 tag 内的构建脚本。
- 发布版本统一由 `RELEASE_TAG` 解析：`workflow_dispatch` 取 `inputs.tag`，tag push 取 `github.ref_name`；`Validate dispatch tag` 会校验格式与 `VERSION` 一致。
- 若修复只落在 `main` 而未进入 tag，dispatch 仍会用 tag 内的旧脚本；此时应发布**新版本 tag**，而不是改写已发布 tag。

### 6.3 常见失败与处置

| 现象 | 根因 | 处置 |
|---|---|---|
| `Version consistency` 失败 | `VERSION` 与 tag 不一致 | 走版本升级 PR 统一 `VERSION`/各组件版本后再打 tag |
| `tag is needed when pushing to registry` | digest 构建缺少镜像名 | 确认 `scripts/build-images.sh` 的 digest 输出含 `name=${image%:*},push=true,push-by-digest=true` |
| Maven `429 Too Many Requests` | Maven Central 限流 | 重跑该 run；CI 已移除 fresh checkout 不必要的 `mvn clean` |
| Debian 镜像 `403 Forbidden` | 使用了 HTTP 镜像源 | 改用 HTTPS 镜像源（见 `backend-python/Dockerfile`） |

> 上述结构性错误在 PR 阶段即被 `scripts/release-preflight-verify.py` 拦截，避免带病 tag 进入发布。
