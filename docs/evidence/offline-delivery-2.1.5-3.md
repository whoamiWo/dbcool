# v2.1.5-3 离线交付复验

日期：2026-11-28

范围：`fix/offline-installer-fail-closed` 工作区；应用镜像保持已发布的 `2.1.5-3`。

## 本轮改动

- 离线 Compose 项目、数据卷和网络按 `OFFLINE_INSTANCE_ID` 隔离，避免与主栈或其他验收实例串用资源。
- 安装器在 Docker 写操作前校验实例 ID；非法值（包括 `../unsafe`）直接失败。
- 安装失败矩阵补齐实例 ID 反向测试，确认未执行 `docker load` 或 `compose up`。
- 移除仓库中的自签证书和私钥；`certs/*.pem` 加入忽略规则，CI 拒绝提交私钥。
- README 首次启动显式生成本地占位证书，一键部署在 preflight 前生成证书。

## 实测

| 门禁 | 结果 | 证据 |
|---|---|---|
| 部署/离线自检（历史记录） | 当时记录的本地包验证通过；不代表隔离离线部署通过 | `docs/evidence/offline-selfcheck-2.1.5-3.log` |

历史记录中的其他本地门禁（Java、前端、Python、版本/API 契约）不在本轮离线修复中重跑，不据此刷新通过结论。

| 最终包断网安装（首次尝试） | **失败**：frontend `/api/health` 与 `/api/health/ready` 持续失败 | `docs/evidence/offline-install-blocked-network-2.1.5-3.log` |
| 断网核心冒烟 | **未通过，不是 14/14**；保留真实失败日志，不作为通过证据 | 同上 |

首次尝试虽通过 iptables 拒绝了当前用户的出站流量，且访问 `ghcr.io` 失败，但这只能证明网络阻断生效，不能证明部署成功。统一结论：**本地包验证通过，隔离离线部署未验证**。
该日志对应的历史包 SHA256 为 `f8dabbffdd38dfa32677f640292f56d27d578c10cd40a83a0a5ab781464f734a`，不代表修复后的新包。

## 边界

- 首次失败尝试发生在 WSL；该失败日志不替代干净 Ubuntu VM、Rocky、麒麟或 ARM64 验收。
- 旧自签私钥仍存在于 Git 历史，必须按已泄露处理；曾使用该证书的环境需替换。此次仅停止继续分发，未重写远程历史。
- 首次失败记录所述的临时测试实例、卷、凭证和网络拦截规则已清理；本轮未执行真实隔离部署。

commit & push：待用户授权。

---

## 后续更新（2026-12-31）：新离线包隔离断网端到端验收已通过

上文保留的是 `2.1.5-3` 首次尝试失败的历史记录，不作改写。针对镜像 tag `2.1.6-usability7` 重新打包的正式离线包（含 `01-extensions.sql`、离线 TLS 自动判定与 smoke CA 校验修复），已于 2026-12-31 在 `--network none`、初始镜像数为 0 的全新 Docker-in-Docker 守护进程内完成首次离线安装验收：HTTP 与自签 HTTPS 模式均安装成功并通过健康检查，空卷 `uuid-ossp`/`vector` 扩展与 85 条 Flyway 迁移全部就位，同机最多 3 实例（24 容器）网络/数据卷隔离并存通过。完整证据与边界说明见 `docs/ACCEPTANCE_REPORT_DBCOOL.md` 第 4.4 节。
