# v2.1.6 干净部署与升级回滚验收

日期：2026-12-11

范围：已发布镜像 `2.1.6`（Release [`v2.1.6`](https://github.com/whoamiWo/dbcool/releases/tag/v2.1.6)，应用源码 `77833c9`）。验收在独立 Compose 栈内完成，不读写既有 `2.1.5-3` 部署数据。

## 环境

- 独立实例：`OFFLINE_INSTANCE_ID=v216-clean`，Compose 项目 `dbcool-offline-v216-clean`。
- 独立端口与随机凭据保存在被忽略的 `target/acceptance-2.1.6/offline/`，不进入仓库。
- 8 个服务全部 `healthy`：PostgreSQL、Redis、MinIO、RabbitMQ、backend-java、backend-python、crdt-service、frontend。
- 另需显式配置 `INTEGRATION_CREDENTIAL_MASTER_KEY`（32 字节 Base64），缺失时后端按 fail-closed 拒绝启动；这是预期安全行为，不是镜像缺陷。

## 实测结果

| 项目 | 结果 | 说明 |
|---|---|---|
| 服务健康 | 8/8 healthy | `/api/health` 返回 `version=2.1.6` |
| 镜像版本 | 四镜像 `2.1.6` | 与 Release manifest digest 一致 |
| 核心冒烟 `scripts/smoke.py` | 14/14 PASS | 登录、租户、集合/记录、视图、Wiki、IM、MinIO 附件、工作流、审计、公开表单、XLSX 导出、组织→审批→通知→搜索 |
| 租户隔离 | 24/24 PASS | 使用隔离 PG 容器 |
| 前端入口 | HTTP 301 → HTTPS 200 | 自签 CA 校验通过 |
| 备份与独立恢复 | 30/30 PASS | 真实 `/api/admin/backup` 归档；恢复使用独立容器，未改动业务库 |
| `2.1.5-3 → 2.1.6` 升级 | 成功 | 持久卷保留，升级后冒烟 14/14；升级后 `information_schema` 表数 91 → 97 |
| 失败回滚 | 成功 | 目标镜像不可用时切回 `2.1.5-3`，健康检查恢复并冒烟 14/14 |

## 本轮发现并修正的文档问题

- `docs/backup-restore-runbook.md` 的手动备份/恢复示例使用旧路径 `/api/backup`，实测返回 404；真实端点为 `/api/admin/backup` 与 `/api/admin/backup/<id>/restore`。
- `.env.example` 与 README 的部署示例仍指向 `2.1.5-3`；在发布镜像验证后更新为 `2.1.6`，同时保留 2.1.5-3 的离线安装历史证据。

## 边界

- 本次验收在现有宿主机上使用隔离 Compose 栈，不等同于“全新 4C8G Ubuntu 30 分钟部署”的陌生人验收。
- 未测试 K8s 裸 yaml 与 Helm 路径。
- 回滚演练使用镜像切换与 Compose 重建，未执行数据库降级迁移；跨大版本降级需按 Runbook 先恢复备份。
