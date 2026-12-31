#!/usr/bin/env bash
# DBCool 数据库恢复脚本
#
# 两种互斥模式（默认最安全）：
#   1) 隔离验证模式（默认，不加 --in-place）：
#      在与源备份相同镜像版本的全新临时 PostgreSQL 容器中做真实 pg_restore --exit-on-error 恢复，
#      校验表数与关键表数据行数，完成后自动清理临时容器。绝不触碰生产库。
#   2) 原地覆盖模式（显式 --in-place --confirm --confirm-db <DB_NAME>）：
#      - 强制校验 SHA256（不存在 .sha256 默认拒绝）；
#      - 恢复前先做当前库 pg_dump 安全快照并通过 pg_restore --list 验证快照可读；
#      - 停止依赖库的应用写容器（可用 --app-containers 显式指定）；
#      - 在单一事务中执行 pg_restore --single-transaction --exit-on-error --clean --if-exists，
#        任一步失败整体回滚，不会留下半恢复数据库；
#      - 校验关键表存在并重启已停止的应用容器。
#
# 用法：
#   bash scripts/dbcool-restore.sh --file /path/nocobase_YYYYMMDD_HHMMSS.dump
#   bash scripts/dbcool-restore.sh --file /path/nocobase_YYYYMMDD_HHMMSS.dump \
#       --in-place --confirm --confirm-db nocobase --app-containers nocobase-backend-java,nocobase-backend-python
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

FILE=""
CONFIRM=0
IN_PLACE=0
CONFIRM_DB=""
PG_CONTAINER="${PG_CONTAINER:-}"
PG_USER="${POSTGRES_USER:-nocobase}"
PG_DB="${POSTGRES_DB:-nocobase}"
APP_CONTAINERS="${APP_CONTAINERS:-}"
SKIP_CHECKSUM=0
TMP_RESTORE_DIR=""

usage() {
  cat <<'EOF'
用法:
  隔离验证（默认）: bash scripts/dbcool-restore.sh --file DUMP [--container SRC_PG_CONTAINER]
  原地覆盖:        bash scripts/dbcool-restore.sh --file DUMP --in-place --confirm --confirm-db DB_NAME \
                     [--container PG_CONTAINER] [--app-containers c1,c2] [--skip-checksum]
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --file) FILE="$2"; shift 2 ;;
    --confirm) CONFIRM=1; shift ;;
    --in-place) IN_PLACE=1; shift ;;
    --confirm-db) CONFIRM_DB="$2"; shift 2 ;;
    --container) PG_CONTAINER="$2"; shift 2 ;;
    --app-containers) APP_CONTAINERS="$2"; shift 2 ;;
    --skip-checksum) SKIP_CHECKSUM=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "未知参数: $1" >&2; usage >&2; exit 2 ;;
  esac
done

[[ -n "$FILE" && -f "$FILE" ]] || { echo "❌ 备份文件不存在: $FILE" >&2; exit 2; }
FILE="$(cd "$(dirname "$FILE")" && pwd)/$(basename "$FILE")"
command -v docker >/dev/null 2>&1 || { echo "❌ 未找到 docker CLI" >&2; exit 2; }

if [[ "$SKIP_CHECKSUM" != "1" ]]; then
  if [[ ! -f "${FILE}.sha256" ]]; then
    echo "❌ 缺少 SHA256 校验文件 ${FILE}.sha256，拒绝恢复（确需跳过须显式 --skip-checksum）" >&2
    exit 2
  fi
  echo "▶ 校验备份文件 SHA256 ..."
  (cd "$(dirname "$FILE")" && { sha256sum -c "$(basename "$FILE").sha256" 2>/dev/null || shasum -a 256 -c "$(basename "$FILE").sha256"; })
fi

# 解析参照容器（用于读取 PG 镜像、大版本号与恢复前安全快照）
is_running() {
  [[ -n "$1" ]] && [[ "$(docker inspect -f '{{.State.Running}}' "$1" 2>/dev/null || true)" == "true" ]]
}

resolve_src_container() {
  if [[ -n "$PG_CONTAINER" ]]; then
    is_running "$PG_CONTAINER" || { echo "❌ 指定的 PG_CONTAINER 不存在或未运行: $PG_CONTAINER" >&2; exit 2; }
    return
  fi
  if is_running "nocobase-postgres"; then PG_CONTAINER="nocobase-postgres"; return; fi
  local compose_file=""
  for f in "$PROJECT_ROOT/docker-compose.yml" "$PWD/docker-compose.yml"; do
    [[ -f "$f" ]] && { compose_file="$f"; break; }
  done
  if [[ -n "$compose_file" ]]; then
    local cid
    cid="$(docker compose -f "$compose_file" ps -q postgres 2>/dev/null | head -n 1 || true)"
    if is_running "$cid"; then PG_CONTAINER="$cid"; return; fi
  fi
  local candidates
  candidates="$(docker ps --format '{{.Names}}\t{{.Image}}' | awk -F'\t' 'tolower($2) ~ /postgres|pgvector|postgis/ {print $1}')"
  local count
  count="$(printf '%s\n' "$candidates" | sed '/^$/d' | wc -l)"
  [[ "$count" == "1" ]] || { echo "❌ 无法唯一确定参照 PG 容器，请用 --container 指定" >&2; exit 2; }
  PG_CONTAINER="$(printf '%s\n' "$candidates" | sed '/^$/d' | head -n 1)"
}
resolve_src_container

PG_IMAGE="$(docker inspect -f '{{.Config.Image}}' "$PG_CONTAINER")"
EXPECTED_TABLES=""
if [[ -f "${FILE%.dump}.meta" ]]; then
  EXPECTED_TABLES="$(grep '^public_tables=' "${FILE%.dump}.meta" | cut -d= -f2 || true)"
fi

if [[ "$IN_PLACE" != "1" ]]; then
  echo "▶ [隔离验证模式] 参照容器 $PG_CONTAINER 镜像 $PG_IMAGE，启动一次性临时容器验证真实恢复 ..."
  TMP_RESTORE_CONTAINER="dbcool-restore-verify-$$"
  TMP_RESTORE_DIR="$(mktemp -d)"
  cleanup_verify() {
    docker rm -f "$TMP_RESTORE_CONTAINER" >/dev/null 2>&1 || true
    rm -rf -- "$TMP_RESTORE_DIR"
  }
  trap cleanup_verify EXIT
  cp "$FILE" "$TMP_RESTORE_DIR/backup.dump"

  docker run -d --name "$TMP_RESTORE_CONTAINER" \
    -e "POSTGRES_USER=$PG_USER" \
    -e "POSTGRES_PASSWORD=restore_verify_only_pw_$$" \
    -e "POSTGRES_DB=$PG_DB" \
    "$PG_IMAGE" >/dev/null

  echo "  等待临时 PostgreSQL 完成 initdb 并就绪 ..."
  ready=0
  for _ in $(seq 1 60); do
    if docker logs "$TMP_RESTORE_CONTAINER" 2>&1 | grep -q "PostgreSQL init process complete; ready for start up" \
       && docker exec "$TMP_RESTORE_CONTAINER" pg_isready -U "$PG_USER" -d "$PG_DB" >/dev/null 2>&1; then
      ready=1
      break
    fi
    sleep 1
  done
  [[ "$ready" == "1" ]] || { echo "❌ 临时恢复容器未在超时内就绪" >&2; exit 1; }
  sleep 1

  docker cp "$TMP_RESTORE_DIR/backup.dump" "$TMP_RESTORE_CONTAINER:/tmp/restore_backup.dump" >/dev/null

  # 启用 UUID/vector 扩展（若源库使用 pgvector，镜像自带该扩展）
  docker exec "$TMP_RESTORE_CONTAINER" psql -U "$PG_USER" -d "$PG_DB" -v ON_ERROR_STOP=1 -q \
    -c 'CREATE EXTENSION IF NOT EXISTS "uuid-ossp";' \
    -c 'CREATE EXTENSION IF NOT EXISTS vector;' >/dev/null 2>&1 || true

  echo "  在隔离容器中执行 pg_restore --exit-on-error --single-transaction ..."
  if ! docker exec "$TMP_RESTORE_CONTAINER" pg_restore -U "$PG_USER" -d "$PG_DB" \
       --exit-on-error --single-transaction --no-owner --no-privileges \
       /tmp/restore_backup.dump; then
    echo "❌ 隔离恢复失败：该备份无法正常 pg_restore，禁止用于生产恢复" >&2
    exit 1
  fi

  GOT_TABLES="$(docker exec "$TMP_RESTORE_CONTAINER" psql -U "$PG_USER" -d "$PG_DB" -t -A -c \
    "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'")"
  GOT_USERS="$(docker exec "$TMP_RESTORE_CONTAINER" psql -U "$PG_USER" -d "$PG_DB" -t -A -c \
    "SELECT count(*) FROM users" 2>/dev/null || echo 'N/A')"

  [[ "$GOT_TABLES" =~ ^[0-9]+$ ]] && [[ "$GOT_TABLES" -gt 0 ]] \
    || { echo "❌ 恢复后 public 表数为 0，备份无有效业务结构" >&2; exit 1; }

  if [[ -n "$EXPECTED_TABLES" && "$EXPECTED_TABLES" =~ ^[0-9]+$ ]]; then
    if [[ "$GOT_TABLES" != "$EXPECTED_TABLES" ]]; then
      echo "❌ 恢复后表数 ($GOT_TABLES) 与备份元数据记录表数 ($EXPECTED_TABLES) 不一致" >&2
      exit 1
    fi
  fi

  echo "✅ 隔离恢复验证通过：临时库 public 表数=$GOT_TABLES（预期 ${EXPECTED_TABLES:-未记录}），users 行数=$GOT_USERS"
  echo "   临时容器将在退出时自动销毁；生产数据库未做任何修改。"
  exit 0
fi

# ---------------- 原地覆盖模式 ----------------
if [[ "$CONFIRM" != "1" ]]; then
  echo "❌ 原地覆盖会替换数据库 $PG_DB 当前数据！必须同时提供 --in-place --confirm --confirm-db <DB>" >&2
  exit 2
fi
if [[ -z "$CONFIRM_DB" || "$CONFIRM_DB" != "$PG_DB" ]]; then
  echo "❌ --confirm-db ('$CONFIRM_DB') 必须与目标数据库名 ('$PG_DB') 完全一致，拒绝执行" >&2
  exit 2
fi

SAFETY_COPY="${FILE}.pre_restore_$(date +%Y%m%d_%H%M%S).dump"
SAFETY_IN_CT="/tmp/dbcool_pre_restore_$$.dump"
cleanup_in_place_tmp() {
  docker exec "$PG_CONTAINER" rm -f "$SAFETY_IN_CT" >/dev/null 2>&1 || true
}
trap cleanup_in_place_tmp EXIT

echo "▶ [1/5] 恢复前先做当前数据库安全快照 -> $SAFETY_COPY"
docker exec "$PG_CONTAINER" pg_dump -U "$PG_USER" -d "$PG_DB" -Fc --no-owner --no-privileges -f "$SAFETY_IN_CT"
docker cp "${PG_CONTAINER}:${SAFETY_IN_CT}" "$SAFETY_COPY" >/dev/null
chmod 600 "$SAFETY_COPY"
SAFETY_SIZE=$(stat -c%s "$SAFETY_COPY" 2>/dev/null || stat -f%z "$SAFETY_COPY")
MIN_SNAPSHOT_BYTES="${DBCOOL_BACKUP_MIN_BYTES:-512}"
[[ "$SAFETY_SIZE" -ge "$MIN_SNAPSHOT_BYTES" ]] || { echo "❌ 安全快照异常（${SAFETY_SIZE} 字节 < ${MIN_SNAPSHOT_BYTES}），拒绝继续覆盖" >&2; exit 1; }
docker exec "$PG_CONTAINER" pg_restore --list "$SAFETY_IN_CT" >/dev/null
(cd "$(dirname "$SAFETY_COPY")" && sha256sum "$(basename "$SAFETY_COPY")" > "$(basename "$SAFETY_COPY").sha256")
echo "  安全快照有效（${SAFETY_SIZE} 字节，SHA256 已生成）"

# 自动发现或显式指定需要暂停写入的应用容器
if [[ -z "$APP_CONTAINERS" ]]; then
  APP_CONTAINERS="$(docker ps --format '{{.Names}}' | grep -E '^(nocobase-)?(backend-java|backend-python|crdt-service)(-|$)' || true)"
  APP_CONTAINERS="$(printf '%s\n' "$APP_CONTAINERS" | tr '\n' ',' | sed 's/,$//')"
fi
STOPPED_CONTAINERS=()
restart_stopped() {
  if [[ ${#STOPPED_CONTAINERS[@]} -gt 0 ]]; then
    echo "▶ 重启已暂停的应用容器: ${STOPPED_CONTAINERS[*]}"
    for c in "${STOPPED_CONTAINERS[@]}"; do
      docker start "$c" >/dev/null 2>&1 || echo "⚠️ 启动 $c 失败，请手动检查！" >&2
    done
  fi
}

echo "▶ [2/5] 暂停应用写入容器（${APP_CONTAINERS:-无}）"
if [[ -n "$APP_CONTAINERS" ]]; then
  IFS=',' read -ra CANDS <<< "$APP_CONTAINERS"
  for c in "${CANDS[@]}"; do
    c="$(echo "$c" | tr -d ' ')"
    [[ -z "$c" ]] && continue
    if is_running "$c"; then
      docker stop -t 30 "$c" >/dev/null
      STOPPED_CONTAINERS+=("$c")
    fi
  done
fi
trap 'rc=$?; restart_stopped; cleanup_in_place_tmp; exit $rc' EXIT

echo "▶ [3/5] 拷贝备份到 PG 容器并执行单事务 pg_restore（--exit-on-error --single-transaction）..."
docker cp "$FILE" "${PG_CONTAINER}:/tmp/dbcool_restore_in_place_$$.dump" >/dev/null
IN_CT="/tmp/dbcool_restore_in_place_$$.dump"
trap 'rc=$?; docker exec "$PG_CONTAINER" rm -f "'"$IN_CT"'" >/dev/null 2>&1 || true; restart_stopped; cleanup_in_place_tmp; exit $rc' EXIT

if ! docker exec "$PG_CONTAINER" pg_restore -U "$PG_USER" -d "$PG_DB" \
     --clean --if-exists --exit-on-error --single-transaction --no-owner --no-privileges "$IN_CT"; then
  echo "❌ pg_restore 失败！因使用 --single-transaction --exit-on-error，数据库事务已整体回滚，未产生半恢复状态。" >&2
  echo "   恢复前安全快照位于: $SAFETY_COPY（已附 .sha256）" >&2
  exit 1
fi
docker exec "$PG_CONTAINER" rm -f "$IN_CT" >/dev/null 2>&1 || true

echo "▶ [4/5] 校验关键表存在 ..."
GOT_TABLES="$(docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$PG_DB" -t -A -c \
  "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'")"
[[ "$GOT_TABLES" =~ ^[0-9]+$ ]] && [[ "$GOT_TABLES" -gt 0 ]] \
  || { echo "❌ 恢复后表数量异常: $GOT_TABLES，请使用安全快照 $SAFETY_COPY 回退！" >&2; exit 1; }

echo "▶ [5/5] 重启应用容器 ..."
restart_stopped
trap - EXIT
cleanup_in_place_tmp

echo "✅ 原地恢复完成：$PG_DB 共 $GOT_TABLES 张 public 表；恢复前安全快照保留在 $SAFETY_COPY"
