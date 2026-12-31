# DBCool 安装支持矩阵

> Wave1 T1.4（2026-10-30）。`install.sh --check` 输出与此文档同源。

| 发行版 | 版本 | 包管理器 | 状态 | 说明 |
|---|---|---|---|---|
| Ubuntu | 22.04+ | apt | ✅ 支持（开发/测试环境实测） | 主路径，含 Adoptium JDK 21 回退 |
| Debian | 12+ | apt | ✅ 支持（开发/测试环境实测） | 同 Ubuntu 路径 |
| RHEL / AlmaLinux | 9+ | dnf | ⚠️ 支持（**未实测**） | JDK 用 `java-21-openjdk(-devel)` |
| Rocky | 9+ | dnf | ⚠️ 支持（**未实测**） | 同上 |
| CentOS Stream | 9+ | dnf | ⚠️ 支持（**未实测**） | 同上 |
| 银河麒麟 Kylin | V10 | yum/dnf | ⚠️ 支持（**未实测**） | 依赖其源内 `java-21-openjdk` |
| openSUSE / SLES | - | - | ❌ 不支持 | 明确报错并打印矩阵 |
| 其他 | - | - | ❌ 不支持 | 明确报错并打印矩阵 |

通用前置（所有发行版）：Docker Engine 20.10+ 与 docker compose 插件（脚本会检测/安装）。

生产 Compose 必须在 `.env` 显式设置 `APP_VERSION` 为**已发布的镜像 tag**（示例 `2.1.6` 或补丁镜像 tag `2.1.6-usability7`，以离线包内 `image-tags.txt` 与 `.env.example` 实际值为准）；
根目录 `VERSION` 是源码版本，不能自动当作镜像 tag。主 compose 不含应用 build，缺镜像或 tag 不可拉取时应失败。
本地源码构建仅用于开发：复制 `.env.dev.example` 为 `.env.dev`，叠加 `docker-compose.dev-build.yml`。

离线安装请解包后运行 `offline/install-offline.sh`（无包管理器依赖）；离线包生成器要求显式传入 `APP_VERSION`。包内按白名单包含 `scripts/db-init/01-extensions.sql`（空卷初始化 `uuid-ossp`/`vector` 扩展所需），安装器强制校验其在 `SHA256SUMS` 中的校验值与文件非空。当前结论（2026-12-31 更新）：**隔离断网首次安装已实测通过**——在 `--network none`、初始镜像数为 0 的全新 Docker-in-Docker 守护进程内，`2.1.6-usability7` 离线包纯 HTTP、`ENABLE_TLS=1` 自签 HTTPS、`PUBLIC_HOST` 非空 + `ENABLE_TLS=0` 强制 HTTP 三种模式安装与健康 smoke 均通过，空卷扩展与 85 条 Flyway 迁移就位，同机 3 实例卷/网络/端口隔离并存正常（完整证据见 `docs/ACCEPTANCE_REPORT_DBCOOL.md` 4.4 节）。边界：DinD 共享宿主内核，下表中标注「未实测」的异构裸机 OS（Rocky / 麒麟 / RHEL 等）与 ARM64 架构上的离线安装仍需按目标现场平台抽验。

### 离线安装器前置条件

- 目标主机已有 Docker Engine 20.10+ 与 `docker compose` 插件；
- 目标主机已有 **Python 3**（安装器用它解析 `.env`、比对 Compose 插值并执行健康探针；缺失时安装器立即 exit 2，不会做任何 Docker 写操作）；
- 首次运行前由人工准备 `.env`：非交互模式（`NON_INTERACTIVE=1`）下缺 `.env` 直接 `exit 2`（`CONFIG_REQUIRED`）；交互模式下只会复制 `.env.example` 生成 `.env` 模板并返回 `exit 2`（`CONFIG_REQUIRED`），不会以占位凭证启动；
- `.env` 中 `APP_VERSION` 与 `IMAGE_REGISTRY` 必须与 `image-tags.txt` 的 4 个应用镜像完全一致（4 个应用 tag 共享同一 `APP_VERSION`）；以下 **9 个强凭证必须填写真实值**（拒绝 `CHANGEME_`/`请设置` 等占位值）：`POSTGRES_USER`、`POSTGRES_PASSWORD`、`MINIO_ROOT_USER`、`MINIO_ROOT_PASSWORD`、`RABBITMQ_USER`、`RABBITMQ_PASSWORD`、`JWT_SECRET`（有效 Base64 且解码后 ≥32 字节）、`INTERNAL_SERVICE_TOKEN`、`INTEGRATION_CREDENTIAL_MASTER_KEY`（有效 Base64 且解码后恰为 32 字节，`openssl rand -base64 32` 生成）；
- 同机多实例并存时，为每个实例设置唯一的 `OFFLINE_INSTANCE_ID`（1–32 位小写字母/数字/下划线/连字符，字母或数字开头，默认 `default`）并错开各宿主端口（如 `FRONTEND_PORT`、`FRONTEND_TLS_PORT`、`JAVA_PORT` 等）；安装器以 `dbcool-offline-<OFFLINE_INSTANCE_ID>` 隔离 Compose 项目、容器名、数据卷与网络；
- 安装器会校验 `image-tags.txt` 中 8 个精确镜像（4 个应用 + 4 个基础镜像）并对每个 `docker image inspect`，任一缺失即在 `compose up` 前失败；离线包 tar 白名单为精确 8 条目（不含 `certs/` 目录），自带镜像不会触发任何外网拉取；
- **HTTPS 与 CA 信任链（smoke 不关闭证书校验，无 insecure 开关）**：`ENABLE_TLS` 非空时按 `1`/`0` 决定（未显式设 `0` 且 `ENABLE_TLS=1` 时启用 TLS），留空时 `PUBLIC_HOST` 非空自动启用 TLS。启用 TLS 且本地无证书时，安装器会自动生成本地占位自签证书到 `FRONTEND_CERT_DIR`（默认 `./certs`）下的 `fullchain.pem` / `privkey.pem`（宿主无 `openssl` 时自动用包内 `pgvector/pgvector:pg16` 容器内 `openssl` 离线生成）；若两路径已是非空目录则拒绝覆盖并报错。`offline-smoke.py` 查找 CA 的顺序为：`SMOKE_CA_BUNDLE` 显式路径 → `FRONTEND_CERT_DIR/fullchain.pem`（相对路径按 `.env` 所在目录解析）→ 脚本同级 `certs/fullchain.pem`（若存在）→ 系统信任库。使用企业正式证书时可放入 `FRONTEND_CERT_DIR` 或配置 `SMOKE_CA_BUNDLE` 指向企业 CA 证书链。
