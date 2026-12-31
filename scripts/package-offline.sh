#!/usr/bin/env bash
# =====================================================================
# Wave1 T1.3 — 离线部署包打包（内网/断网安装用）
#
# 用法：
#   APP_VERSION=<已发布tag> bash scripts/package-offline.sh              # 构建镜像并打包（需联网构建）
#   APP_VERSION=<已发布tag> bash scripts/package-offline.sh --skip-build # 用本地已有镜像打包
#   bash scripts/package-offline.sh --help
#
# 产物：dist/dbcool-offline-<version>.tar.gz（临时 staging，退出时清理）
#   offline/ 目录仅含显式白名单文件；数据库初始化 SQL 位于 offline/scripts/db-init/
#
# 退出码：0 = 成功；2 = 前置条件缺失（APP_VERSION / docker / 镜像缺失）
# =====================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SOURCE_OUT="$ROOT/packaging/offline"
DIST="$ROOT/dist"
SKIP_BUILD=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-build) SKIP_BUILD=1; shift ;;
    --help|-h) grep '^#' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "未知参数: $1"; exit 2 ;;
  esac
done

VERSION="${APP_VERSION:-}"
[[ -z "$VERSION" ]] && { echo "❌ 退出码 2：必须显式设置 APP_VERSION（已发布镜像 tag；不会回退到 VERSION）" >&2; exit 2; }
export APP_VERSION="$VERSION"
# 所有本地前置条件必须在 build-images.sh / docker save 之前验证。
command -v python3 >/dev/null 2>&1 || { echo "❌ 退出码 2：python3 不可用" >&2; exit 2; }
python3 -c 'import yaml' >/dev/null 2>&1 \
  || { echo "❌ 退出码 2：python3 缺少 PyYAML（import yaml 失败）" >&2; exit 2; }
[[ -x "$SOURCE_OUT/install-offline.sh" ]] \
  || { echo "❌ 退出码 2：packaging/offline/install-offline.sh 缺失或不可执行" >&2; exit 2; }
[[ -f "$ROOT/scripts/offline-smoke.py" ]] \
  || { echo "❌ 退出码 2：scripts/offline-smoke.py 缺失" >&2; exit 2; }
[[ -s "$ROOT/scripts/db-init/01-extensions.sql" ]] \
  || { echo "❌ 退出码 2：scripts/db-init/01-extensions.sql 缺失或为空" >&2; exit 2; }
command -v docker >/dev/null || { echo "❌ 退出码 2：docker 不可用"; exit 2; }
REGISTRY="${IMAGE_REGISTRY:-ghcr.io/whoamiwo/dbcool}"
BASE_IMAGES=(pgvector/pgvector:pg16 redis:7.4-alpine \
  minio/minio:RELEASE.2025-09-07T16-13-09Z rabbitmq:3.13.7-management-alpine)

mkdir -p "$DIST"
STAGING="$(mktemp -d "$DIST/.offline-staging.XXXXXX")"
OUT="$STAGING/offline"
mkdir -p "$OUT/scripts/db-init"
cleanup() { rm -rf -- "$STAGING"; }
trap cleanup EXIT HUP INT TERM

if [[ $SKIP_BUILD -eq 0 ]]; then
  bash "$ROOT/scripts/build-images.sh" --load
fi

# 1) 校验镜像都在本地（缺任一即失败，不打半成品包）
#    Wave1 T1.3 实测缺陷修复：基础镜像也必须进包 —— 否则断网安装时 compose
#    会尝试联网拉取 postgres/redis/minio/rabbitmq，违背"断网可用"红线。
for svc in backend-java backend-python crdt-service frontend; do
  image="$REGISTRY/dbcool-$svc:$VERSION"
  if ! docker image inspect "$image" >/dev/null 2>&1; then
    echo "❌ 退出码 2：本地镜像缺失 $image（先运行 build-images.sh --load）" >&2
    exit 2
  fi
done
for base in "${BASE_IMAGES[@]}"; do
  if ! docker image inspect "$base" >/dev/null 2>&1; then
    echo "❌ 退出码 2：基础镜像缺失 $base（离线包必须包含，否则断网安装会联网拉取）" >&2
    exit 2
  fi
done

# 2) 保存全部镜像为 tar（4 应用 + 4 基础）
docker save -o "$OUT/images.tar" \
  "$REGISTRY/dbcool-backend-java:$VERSION" \
  "$REGISTRY/dbcool-backend-python:$VERSION" \
  "$REGISTRY/dbcool-crdt-service:$VERSION" \
  "$REGISTRY/dbcool-frontend:$VERSION" \
  "${BASE_IMAGES[@]}"
echo "✅ images.tar 生成（$(du -h "$OUT/images.tar" | cut -f1)）"

# 3) 生成仅含 image: 的离线 compose（去掉 build 段，保证断网可用）
python3 - "$ROOT" "$OUT" <<'PY'
import sys, yaml, pathlib
root, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
doc = yaml.safe_load((root / 'docker-compose.yml').read_text(encoding='utf-8'))
for svc, cfg in doc.get('services', {}).items():
    if isinstance(cfg, dict):
        cfg.pop('build', None)
        # Wave1 T1.3 实测缺陷修复：主栈的 container_name 是全局唯一名，
        # 离线栈与主栈并存时会直接 Conflict。离线栈改用 compose 项目前缀命名。
        cfg.pop('container_name', None)
# 顶层项目名也必须隔离：固定继承 `nocobase` 会接管或重建同项目的其他容器。
doc['name'] = 'dbcool-offline-${OFFLINE_INSTANCE_ID:-default}'
# ⚠️ 数据安全级修复：主 compose 顶级卷显式命名（name: nocobase-pgdata 等），
# 离线栈若原样复用会与主栈共用数据卷 → 串库/覆盖（实测已复现：离线栈直接挂上
# 主栈 pgdata 导致密码不匹配起不来，主栈数据险些被共存写坏）。离线栈强制独立前缀。
for vol_key, vol_cfg in (doc.get('volumes') or {}).items():
    if isinstance(vol_cfg, dict) and 'name' in vol_cfg:
        vol_cfg['name'] = f"dbcool-offline-${{OFFLINE_INSTANCE_ID:-default}}-{vol_key}"
# 同理：网络名显式命名（name: nocobase-net）会让离线栈与主栈共用网络，
# `postgres` 等 DNS 别名解析到主栈容器 → backend 连到主栈数据库（实测 28P01）。
# 离线栈强制独立网络名；OFFLINE_INSTANCE_ID 允许同机多次验收互不串库。
for net_key, net_cfg in (doc.get('networks') or {}).items():
    if isinstance(net_cfg, dict) and 'name' in net_cfg:
        net_cfg['name'] = f"dbcool-offline-${{OFFLINE_INSTANCE_ID:-default}}-{net_key}"
(out / 'docker-compose.offline.yml').write_text(
    yaml.safe_dump(doc, allow_unicode=True, sort_keys=False), encoding='utf-8')
print('✅ docker-compose.offline.yml 生成（不含 build 段）')
PY

# 4) .env 样例
cat > "$OUT/.env.example" <<EOF
# Wave1 T1.3 离线部署包环境变量样例（拷贝为 .env 后按需修改）
APP_VERSION=$VERSION
IMAGE_REGISTRY=$REGISTRY
# 同机多实例/重复验收时设置唯一小写实例 ID（默认 default）；用于隔离卷与网络。
# OFFLINE_INSTANCE_ID=default
POSTGRES_USER=CHANGEME_postgres_user
POSTGRES_PASSWORD=请设置强密码
POSTGRES_DB=nocobase
MINIO_ROOT_USER=CHANGEME_minio_root_user
MINIO_ROOT_PASSWORD=请设置强密码
RABBITMQ_USER=CHANGEME_rabbitmq_user
RABBITMQ_PASSWORD=请设置强密码
JWT_SECRET=请设置至少32位随机密钥
INTERNAL_SERVICE_TOKEN=请设置服务间调用令牌
# 凭证加密主密钥（32 字节 Base64）：openssl rand -base64 32
# 未配置时后端启动即 fail-fast（PHASE99 红线）
INTEGRATION_CREDENTIAL_MASTER_KEY=请用 openssl rand -base64 32 生成
# 端口（与主 compose 一致，可按需调整）
POSTGRES_PORT=5432
REDIS_PORT=6379
MINIO_PORT=9000
MINIO_CONSOLE_PORT=9001
RABBITMQ_PORT=5672
RABBITMQ_MGMT_PORT=15672
JAVA_PORT=8080
PYTHON_PORT=8000
CRDT_PORT=3100
FRONTEND_PORT=80
# 可选：HTTPS 与域名配置（TLS 默认规则：ENABLE_TLS 非空时按 1/0 决定；留空时 PUBLIC_HOST 非空即启用 TLS）
# 启用 TLS 且证书目录下无证书时，安装器自动生成自签证书到 FRONTEND_CERT_DIR（默认 ./certs），
# smoke 以该证书链严格校验（check_hostname=True、CERT_REQUIRED，绝不关闭校验）
# PUBLIC_HOST=
# ENABLE_TLS=
# FRONTEND_TLS_PORT=443
# 证书目录（nginx 挂载 <目录>/fullchain.pem 与 privkey.pem；企业 CA 证书链放此目录即可）
# FRONTEND_CERT_DIR=./certs
# 可选：前端非回环绑定地址（smoke 优先探测该地址；留空用 127.0.0.1）
# FRONTEND_BIND_ADDR=127.0.0.1
# 可选：仅 smoke 客户端信任的 CA 包路径（例如企业 CA 根证书，与 nginx 服务端证书目录分开时设置）
# SMOKE_CA_BUNDLE=/path/to/ca-bundle.pem
# 可选：通用 OIDC 单点登录（需 IdP 侧登记回调 <外部基址>/login/oauth2/code/nocobase-oidc）
# OIDC_ENABLED=false
# OIDC_ISSUER_URI=https://keycloak.example.com/realms/dbcool
# OIDC_CLIENT_ID=dbcool
# OIDC_CLIENT_SECRET=replace-with-client-secret
# OIDC_SUCCESS_REDIRECT=/oidc/callback
EOF

# 5) 只复制白名单资产；staging 为空目录，不继承源码目录中的证书或未知文件。
cp "$SOURCE_OUT/install-offline.sh" "$OUT/install-offline.sh"
cp "$ROOT/scripts/offline-smoke.py" "$OUT/offline-smoke.py"
cp "$ROOT/scripts/db-init/01-extensions.sql" "$OUT/scripts/db-init/01-extensions.sql"
chmod 755 "$OUT/install-offline.sh" "$OUT/offline-smoke.py"
{
  for svc in backend-java backend-python crdt-service frontend; do
    printf '%s\n' "$REGISTRY/dbcool-$svc:$VERSION"
  done
  printf '%s\n' "${BASE_IMAGES[@]}"
} > "$OUT/image-tags.txt"

# 6) 校验和覆盖全部负载文件（清单自身除外），包括 PostgreSQL initdb SQL。
(cd "$OUT" && sha256sum images.tar docker-compose.offline.yml .env.example \
  install-offline.sh offline-smoke.py image-tags.txt scripts/db-init/01-extensions.sql > SHA256SUMS)
echo "✅ SHA256SUMS 生成"

# 7) 显式白名单打包，禁止递归收纳 staging 外的 certs/、私钥或未知文件。
tar -czf "$DIST/dbcool-offline-$VERSION.tar.gz" -C "$STAGING" \
  offline/docker-compose.offline.yml \
  offline/.env.example \
  offline/install-offline.sh \
  offline/offline-smoke.py \
  offline/image-tags.txt \
  offline/SHA256SUMS \
  offline/images.tar \
  offline/scripts/db-init/01-extensions.sql
echo "✅ 打包完成：$DIST/dbcool-offline-$VERSION.tar.gz（$(du -h "$DIST/dbcool-offline-$VERSION.tar.gz" | cut -f1)）"
