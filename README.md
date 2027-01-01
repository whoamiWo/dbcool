<div align="center">

# DBCool

**自部署的企业协作低代码平台 —— 数据表 · 文档 Wiki · 即时通讯 · 看板 · 工作流 · AI，一套全有**

**v2.1.7**（账号安全与 ACL 默认拒绝加固、DBCool 品牌与离线交付版本，2026-12-31）

[![Version](https://img.shields.io/badge/version-2.1.7-blue)](CHANGELOG.md)
[![License](https://img.shields.io/badge/license-Apache--2.0-green)](LICENSE)
[![Tests](https://img.shields.io/badge/tests-3875%20(backend%202889%20%2F%20frontend%20986)-brightgreen)](#-质量)
[![Backend CI](https://img.shields.io/badge/Java%20coverage-80.69%25-success)](#-质量)

**Apache-2.0 开源 · 可私有化部署 · 支持订阅与企业版附加**

</div>

---

## 这是什么

DBCool 是一个 **NocoBase 风格的中文企业协作平台**，把七类工具合为一体，专为「数据不出内网」的企业设计：

> 空气表格（Airtable/NocoDB）+ 文档知识库（Notion）+ 团队 IM（Slack）+ 项目看板（Trello）+ 审批自动化（钉钉 OA）+ AI 助手，**可自部署、可嵌入钉钉/企业微信/飞书/微信**。

**与云 SaaS 的核心区别**：数据全部留在你的 PostgreSQL 里；平台跑在你自己的服务器或 K8s 上。

## 能干什么

| 能力 | 说明 | 对标 |
|---|---|---|
| 🗃️ 数据引擎 | 动态建表、25 种字段类型、公式/汇总/查找、字段级+行级+操作级 ACL、CSV 导入导出、批量操作 | Airtable / NocoDB |
| 📄 文档 Wiki | 块编辑器、版本历史、反向链接、知识库分类、中文分词检索 + pgvector 语义混合检索 | Notion |
| 💬 即时通讯 | 频道/私信/线程/表情回执/已读/置顶/阅后即焚/斜杠命令/@提及/语音 Huddle（WebRTC） | Slack / RocketChat |
| 📋 看板与项目 | 拖拽落库看板、任务清单、标签、截止日、甘特图、双视图模式 | Trello |
| ⚙️ 工作流 | 可视化编排、条件分支、Cron 定时（Redis 分布式锁）、死信队列、审计 | NocoBase / 钉钉 OA |
| 🤖 AI 助手 | Agent 对话、提示词模板、RAG 混合检索（sentence-transformers 768 维） | Notion AI |
| 🔌 平台嵌入 | **钉钉 / 企业微信 / 飞书 / 微信** 四平台 JS-SDK 签名 + OAuth 扫码登录 + 审批回调（验签+防重放） | ——（云 SaaS 做不到） |
| 🏢 企业级 | Schema 级多租户隔离、租户配额、审计日志 39+ 调用点、Prometheus/Loki/Jaeger 全套可观测 | NocoBase |

完整能力矩阵与七强对标实证见 [`docs/PLATFORM_BENCHMARK_ANALYSIS_2026-10-30.md`](docs/PLATFORM_BENCHMARK_ANALYSIS_2026-10-30.md)。

## 首次启动（Docker Compose）

生产 Compose 只拉取已发布镜像，不会在缺镜像时本地构建。先复制环境模板并确认 `APP_VERSION`
指向一个已发布的 GHCR 镜像 tag（当前示例 `2.1.7`；它与源码版本 `VERSION=2.1.7` 是不同概念）：

```bash
git clone https://github.com/whoamiWo/dbcool.git && cd dbcool
cp .env.example .env
# 编辑 .env：替换所有 CHANGEME_* 口令；确认 APP_VERSION 是已发布镜像 tag

docker compose config --images   # 检查解析结果；这一步不证明镜像已发布/可拉取
docker compose pull              # 确认目标 tag 实际可拉取；失败时停止，不要改用本地 build
bash scripts/gen-selfsigned-cert.sh  # 生成本地自签占位证书；生产域名证书请替换 certs/*.pem
docker compose up -d --no-build
```

源码开发构建见下方“部署方式”，通过独立 `.env.dev` 与 `docker-compose.dev-build.yml` 显式启用。

启动后：

| 服务 | 地址 |
|---|---|
| 前端 | http://localhost |
| Java 后端 | http://localhost:8080/api/health |
| Python 后端 | http://localhost:8000/api/health |

## 界面一览

| 工作台 | 数据表设计 | 集合详情 |
|---|---|---|
| ![工作台](docs-site/public/screenshots/workbench.png) | ![数据表设计](docs-site/public/screenshots/collections.png) | ![集合详情](docs-site/public/screenshots/collection-detail.png) |

| 文档知识库 | 即时通讯 | 项目看板 |
|---|---|---|
| ![Wiki](docs-site/public/screenshots/wiki.png) | ![IM](docs-site/public/screenshots/im.png) | ![项目](docs-site/public/screenshots/project.png) |

> 截图由 `scripts/screenshot-demo.mjs`（Playwright，登录态）自动生成，随演示数据一并更新。

## 部署方式

| 方式 | 适用 | 入口 |
|---|---|---|
| **Docker Compose**（推荐） | 单机 / 小团队 | 按上方步骤设置 `APP_VERSION`，执行 `docker compose pull && docker compose up -d --no-build` |
| **离线包**（内网/断网） | 无外网生产环境 | `APP_VERSION=<已发布镜像tag> bash scripts/package-offline.sh` → 解包、准备 `.env` 后运行 `offline/install-offline.sh`（`2.1.6-usability7` 已在 `--network none` 零预置镜像全新 Docker 守护进程内通过 HTTP/HTTPS 首次安装与健康 smoke；特定裸机 OS/ARM64 现场仍建议按平台抽验） |
| **K8s 裸 yaml** | 已有集群 | `kubectl apply -f k8s/` |
| **Helm** | 参数化集群部署 | `helm install dbcool charts/dbcool`（beta，未实测） |
| **升级** | 版本迭代 | `bash scripts/upgrade.sh --from <旧> --to <新>`（自动备份+回滚） |

本地源码构建（仅开发）使用独立变量文件与 Compose override：

```bash
cp .env.dev.example .env.dev
docker compose -f docker-compose.yml -f docker-compose.dev-build.yml \
  --env-file .env.dev up -d --build
```

详见 [`docs/upgrade-runbook.md`](docs/upgrade-runbook.md)、[`docs/blue-green-deploy.md`](docs/blue-green-deploy.md) 与 [`docs/install-support-matrix.md`](docs/install-support-matrix.md)。

## 质量

全部数字可当场复现（最近实测于 2026-11-13 @5504206；以 `target/gate-numbers.json` 为准）：

| 门禁 | 结果 |
|---|---|
| Java `mvn -o verify` | ✅ 2889 tests / 0 Failures / 0 Errors；JaCoCo BUNDLE 行覆盖 **80.69%**（红线 0.79） |
| 前端 `npm run test:run` | ✅ 121 files / **986 passed / 0 failed / 0 unhandled errors**；行覆盖 77.12% |
| TypeScript `tsc --noEmit` | ✅ 0 errors |
| 前后端契约 | ✅ 460 后端端点 × 137 前端调用 → **0 漂移**（含反向自检） |
| 备份/PITR 演练 | ✅ 30/30（2026-11-11 release 模式实测通过） |
| 冒烟 / 租户隔离 | ✅ 14/14 · 24/24 |
| 离线包 / 隔离部署 | ✅ `2.1.6-usability7` 离线包在 `--network none` 零预置镜像全新 DinD 内首次安装（HTTP 与自签 HTTPS）、空卷扩展初始化与同机 3 实例隔离并存通过（2026-12-31，见 [验收报告 4.4 节](docs/ACCEPTANCE_REPORT_DBCOOL.md)）；`2.1.5-3` 历史首次失败记录保留于[归档日志](docs/evidence/offline-install-blocked-network-2.1.5-3.log)（早期“14/14”误判已撤回） |
| v2.1.6 部署验收 | ✅ 已发布镜像干净部署 14/14、租户隔离 24/24、备份恢复 30/30；`2.1.5-3 → 2.1.6` 升级与失败回滚实测（[证据](docs/evidence/2026-12-11/v216-clean-deploy-acceptance.md)） |
| 上线终验 | ✅ 8/8 |
| Playwright E2E | 260 用例 / 13 files（`--list` 实测；最近批次未复跑，以 CI 为准） |

> 注：上表为绑定 `target/gate-numbers.json` 的 2026-11-13 快照门禁数字；P0 安全修复后的最新一轮本地全量门禁（Java 2921 tests、Python 115 passed / 0 skipped、前端 121 files / 985 passed、契约 468×145 零漂移）与离线断网实测见 [`docs/ACCEPTANCE_REPORT_DBCOOL.md`](docs/ACCEPTANCE_REPORT_DBCOOL.md) 4.1、4.4 节。

> **2.1.6 JWT 轮换默认禁用**：`JWT_ROTATION_ENABLED=false`，`POST /api/admin/jwt-keys/rotate`
> 返回 409；现有共享 `JWT_SECRET`（`kid=k-0`）在 Java/Python 两侧继续可用。持久化/共享
> keyring 计划在 2.1.6 提供，详见 [`docs/key-rotation-runbook.md`](docs/key-rotation-runbook.md)。

## 技术栈

**Java 21 · Spring Boot 3.4**（业务后端）｜**Python 3.12 · FastAPI**（AI/集成）｜**React 18 · Vite 5 · TypeScript**（前端）｜**Node · Yjs**（CRDT 协同）｜**PostgreSQL 16 + pgvector** · **Redis** · **RabbitMQ** · **MinIO**

## 文档

| 文档 | 内容 |
|---|---|
| [`docs/PRODUCTIZATION_ROADMAP.md`](docs/PRODUCTIZATION_ROADMAP.md) | 产品化路线图（唯一权威）：展示 / 私有化 / 企业支持 |
| [`docs/VOICE_IOT_PLAN_v2.2.md`](docs/VOICE_IOT_PLAN_v2.2.md) | 语音设备平台（Voice IoT）建设方案：小智音箱私有接入 / IM 虚拟成员 / 录音转日志 / 声纹降噪 |
| [`docs/WAVE1_PRIVATE_DELIVERY_TASKS.md`](docs/WAVE1_PRIVATE_DELIVERY_TASKS.md) | 私有化交付包任务书（镜像/离线包/Helm/升级） |
| [`docs/PLATFORM_BENCHMARK_ANALYSIS_2026-10-30.md`](docs/PLATFORM_BENCHMARK_ANALYSIS_2026-10-30.md) | 七强对标实证与差距清单 |
| [`docs/backup-restore-runbook.md`](docs/backup-restore-runbook.md) / [`docs/key-rotation-runbook.md`](docs/key-rotation-runbook.md) | 备份恢复 / 密钥轮换 |
| [`docs/enterprise-onboarding.md`](docs/enterprise-onboarding.md) / [`docs/acceptance-checklist.md`](docs/acceptance-checklist.md) | 企业客户入职指南 / 上线验收清单 |
| [`SUPPORT.md`](SUPPORT.md) / [`docs/sla.md`](docs/sla.md) | 支持渠道与分级 / 服务级别协议 |
| [`CONTRIBUTING.md`](CONTRIBUTING.md) / [`TRADEMARK.md`](TRADEMARK.md) | 贡献指南 / 商标与署名政策 |
| [`docs/DEVELOPMENT_NOTES.md`](docs/DEVELOPMENT_NOTES.md) | 开发者手册（模块结构 / 里程碑 / 历史工程记录） |

## 路线图与支持

- 当前方向：**项目展示 + 私有化部署 + 企业支持**（不再新增业务功能），见[路线图](docs/PRODUCTIZATION_ROADMAP.md)。
- **支持**：Apache-2.0 核心开源；企业支持与附加组件按订阅提供 —— 渠道与分级见 [SUPPORT.md](SUPPORT.md)，SLA 见 [docs/sla.md](docs/sla.md)，贡献指南见 [CONTRIBUTING.md](CONTRIBUTING.md)。
- **安全**：漏洞披露流程见 [`SECURITY.md`](SECURITY.md)。

## 许可证

[Apache License 2.0](LICENSE)（含专利授权与反诉终止条款）。商标与署名见 [NOTICE](NOTICE)。
