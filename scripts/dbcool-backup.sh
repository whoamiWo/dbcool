#!/usr/bin/env bash
# DBCool 数据库与配置备份脚本（私有化部署日常备份 / 升级前备份）
#
# 用法：
#   bash scripts/dbcool-backup.sh [--out /backup/dir] [--keep 7] [--container <PG容器>]
#
# 与既有备份体系的关系：
# - 采用与 scripts/backup-e2e-verify.py 完全一致的 pg_dump -Fc --no-owner --no-privileges 格式，
#   产出可被 pg_restore 及 backup-e2e-verify.py 直接消费。
# - PITR（恢复到任意时间点）依赖 docker-compose.yml 中 postgres 的 WAL 归档配置，
#   请使用 scripts/backup-e2e-verify.py 做独立容器的 PITR 验证，不要用本脚本替代 PITR。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

OUT_DIR="${DBCOOL_BACKUP_DIR:-$HOME/dbcool/backups}"
KEEP="${DBCOOL_BACKUP_KEEP:-7}"
PG_CONTAINER="${PG_CONTAINER:-}"
PG_USER="${POSTGRES_USER:-nocobase}"
PG_DB="${POSTGRES_DB:-nocobase}"
CONFIG_SRC="${DBCOOL_CONFIG_DIR:-}"
# 小库压缩后可能只有几 KB；是否有效以 pg_restore --list 校验 TOC 为准，体积仅作粗筛。
MIN_DUMP_BYTES="${DBCOOL_BACKUP_MIN_BYTES:-512}"

usage() {
  echo "用法: bash scripts/dbcool-backup.sh [--out DIR] [--keep N] [--container NAME] [--config-dir DIR] [--db NAME] [--user NAME]"
  echo "  --container  显式指定 PostgreSQL 容器（推荐；未指定时按运行中容器自动发现）"
  echo "  --out        备份输出目录（默认 \${DBCOOL_BACKUP_DIR:-\$HOME/dbcool/backups}）"
  echo "  --keep       保留最近 N 份备份（默认 7），同步清理对应 .sha256 与 .meta"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --out) OUT_DIR="$2"; shift 2 ;;
    --keep) KEEP="$2"; shift 2 ;;
    --container) PG_CONTAINER="$2"; shift 2 ;;
    --config-dir) CONFIG_SRC="$2"; shift 2 ;;
    --db) PG_DB="$2"; shift 2 ;;
    --user) PG_USER="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "未知参数: $1" >&2; usage >&2; exit 2 ;;
  esac
done

[[ "$KEEP" =~ ^[0-9]+$ ]] || { echo "❌ --keep 必须是非负整数" >&2; exit 2; }

command -v docker >/dev/null 2>&1 || { echo "❌ 未找到 docker CLI" >&2; exit 2; }

# 容器发现：显式 PG_CONTAINER > 运行中的 nocobase-postgres > compose postgres 服务 > 唯一运行中的 PG 容器。
# 绝不随便挑一个名字像 postgres 的容器去导库（本机可能同时运行多套环境）。
is_running() {
  [[ -n "$1" ]] && [[ "$(docker inspect -f '{{.State.Running}}' "$1" 2>/dev/null || true)" == "true" ]]
}

resolve_container() {
  if [[ -n "$PG_CONTAINER" ]]; then
    is_running "$PG_CONTAINER" || { echo "❌ 指定的 PG_CONTAINER 不存在或未在运行: $PG_CONTAINER" >&2; exit 1; }
    return
  fi
  if is_running "nocobase-postgres"; then
    PG_CONTAINER="nocobase-postgres"
    return
  fi
  local compose_file=""
  for f in "$PROJECT_ROOT/docker-compose.yml" "$PWD/docker-compose.yml" "$PWD/compose.yml"; do
    [[ -f "$f" ]] && { compose_file="$f"; break; }
  done
  if [[ -n "$compose_file" ]]; then
    local cid
    cid="$(docker compose -f "$compose_file" ps -q postgres 2>/dev/null | head -n 1 || true)"
    if is_running "$cid"; then
      PG_CONTAINER="$cid"
      return
    fi
  fi
  local candidates
  candidates="$(docker ps --format '{{.Names}}\t{{.Image}}' | awk -F'\t' 'tolower($2) ~ /postgres|pgvector|postgis/ {print $1}')"
  local count
  count="$(printf '%s\n' "$candidates" | sed '/^$/d' | wc -l)"
  if [[ "$count" != "1" ]]; then
    echo "❌ 无法唯一确定 PostgreSQL 容器（候选 $count 个），请用 --container 或 PG_CONTAINER 显式指定：" >&2
    printf '%s\n' "$candidates" >&2
    exit 2
  fi
  PG_CONTAINER="$(printf '%s\n' "$candidates" | sed '/^$/d' | head -n 1)"
}
resolve_container

if [[ -z "$CONFIG_SRC" ]]; then
  for d in "$HOME/dbcool" "/home/langchao/dbcool" "$PROJECT_ROOT" "$(pwd)"; do
    if [[ -f "$d/.env" || -f "$d/docker-compose.yml" ]]; then CONFIG_SRC="$d"; break; fi
  done
fi

umask 077
mkdir -p "$OUT_DIR"
STAMP="$(date +%Y%m%d_%H%M%S)"
DUMP_FILE="$OUT_DIR/nocobase_${STAMP}.dump"
CONFIG_FILE="$OUT_DIR/config_${STAMP}.tar.gz"
META_FILE="$OUT_DIR/nocobase_${STAMP}.meta"
TMP_DUMP="$OUT_DIR/.nocobase_${STAMP}.$$.tmp"
TMP_CONFIG="$OUT_DIR/.config_${STAMP}.$$.tmp.tar.gz"
CONTAINER_TMP="/tmp/dbcool-dump-$$.pg"
cleanup_tmp() {
  rm -f -- "$TMP_DUMP" "$TMP_CONFIG"
  docker exec "$PG_CONTAINER" rm -f -- "$CONTAINER_TMP" >/dev/null 2>&1 || true
}
trap cleanup_tmp EXIT

echo "▶ [1/4] 导出 PostgreSQL 数据库 ($PG_DB @ $PG_CONTAINER) ..."
if ! docker exec "$PG_CONTAINER" pg_dump -U "$PG_USER" -d "$PG_DB" -Fc --no-owner --no-privileges -f "$CONTAINER_TMP"; then
  echo "❌ pg_dump 执行失败，已中止，不生成伪备份" >&2
  exit 1
fi
docker cp "${PG_CONTAINER}:${CONTAINER_TMP}" "$TMP_DUMP" >/dev/null
mv -f "$TMP_DUMP" "$DUMP_FILE"
chmod 600 "$DUMP_FILE"

SIZE=$(stat -c%s "$DUMP_FILE" 2>/dev/null || stat -f%z "$DUMP_FILE")
if [[ "$SIZE" -lt "$MIN_DUMP_BYTES" ]]; then
  echo "❌ 备份文件异常过小（${SIZE} 字节 < ${MIN_DUMP_BYTES}），已中止并保留现场: $DUMP_FILE" >&2
  exit 1
fi

# 校验归档 TOC 可读且非空（在源 PG 容器内用同版本 pg_restore --list 验证，无需宿主机安装客户端）
if ! docker exec "$PG_CONTAINER" pg_restore --list "$CONTAINER_TMP" > /dev/null 2>&1; then
  echo "❌ pg_restore --list 无法解析归档目录，备份无效！已保留现场: $DUMP_FILE" >&2
  exit 1
fi
TOC_COUNT="$(docker exec "$PG_CONTAINER" pg_restore --list "$CONTAINER_TMP" | grep -c -v -E '^;|^$' || true)"
if ! [[ "$TOC_COUNT" =~ ^[0-9]+$ ]] || [[ "$TOC_COUNT" -lt 1 ]]; then
  echo "❌ pg_restore --list 校验失败：归档目录为空，已保留现场: $DUMP_FILE" >&2
  exit 1
fi
PG_SERVER_VERSION="$(docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$PG_DB" -t -A -c 'SHOW server_version' 2>/dev/null || echo unknown)"
TABLE_COUNT="$(docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$PG_DB" -t -A -c "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'" 2>/dev/null || echo unknown)"
USER_COUNT="$(docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$PG_DB" -t -A -c "SELECT count(*) FROM users" 2>/dev/null || echo unknown)"

if command -v sha256sum >/dev/null 2>&1; then
  (cd "$OUT_DIR" && sha256sum "$(basename "$DUMP_FILE")" > "$(basename "$DUMP_FILE").sha256")
else
  (cd "$OUT_DIR" && shasum -a 256 "$(basename "$DUMP_FILE")" > "$(basename "$DUMP_FILE").sha256")
fi

cat > "$META_FILE" <<EOF
created_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)
pg_container=$PG_CONTAINER
pg_database=$PG_DB
pg_user=$PG_USER
pg_server_version=$PG_SERVER_VERSION
size_bytes=$SIZE
toc_entries=$TOC_COUNT
public_tables=$TABLE_COUNT
users_count=$USER_COUNT
EOF
chmod 600 "$META_FILE"

echo "▶ [2/4] 备份部署配置（.env / compose / 证书）..."
if [[ -n "$CONFIG_SRC" && -d "$CONFIG_SRC" ]]; then
  CONFIG_ITEMS=()
  for item in .env docker-compose.yml compose.yml .env.example certs scripts; do
    # 仅打包当前实际存在的项；.env 不存在不伪造成功（在 .meta 中记录）
    [[ -e "$CONFIG_SRC/$item" ]] && CONFIG_ITEMS+=("$item")
  done
  if [[ ${#CONFIG_ITEMS[@]} -gt 0 ]]; then
    tar -czf "$TMP_CONFIG" -C "$CONFIG_SRC" "${CONFIG_ITEMS[@]}" 2>/dev/null || {
      echo "❌ 配置打包失败（可能含权限不足的子目录）: $CONFIG_SRC" >&2
      exit 1
    }
    mv -f "$TMP_CONFIG" "$CONFIG_FILE"
    chmod 600 "$CONFIG_FILE"
    echo "    配置来源: $CONFIG_SRC -> $CONFIG_FILE"
  else
    echo "    ⚠️ 配置目录 $CONFIG_SRC 下未找到可打包文件，未生成配置文件包" >&2
  fi
else
  echo "    ⚠️ 未找到配置目录（.env / docker-compose.yml），跳过配置打包；可传 --config-dir 显式指定" >&2
fi

echo "▶ [3/4] 清理超过 $KEEP 份的历史备份（同步清理 .sha256 / .meta / 对应配置包）..."
ls -1t "$OUT_DIR"/nocobase_*.dump 2>/dev/null | tail -n +$((KEEP + 1)) | while read -r f; do
  rm -f -- "$f" "${f}.sha256" "${f%.dump}.meta"
done
if ls "$OUT_DIR"/config_*.tar.gz >/dev/null 2>&1; then
  ls -1t "$OUT_DIR"/config_*.tar.gz | tail -n +$((KEEP + 1)) | while read -r c; do
    rm -f -- "$c"
  done
fi

echo "▶ [4/4] 完成"
echo "✅ 备份完成：$DUMP_FILE（${SIZE} 字节，TOC 条目 $TOC_COUNT，表 $TABLE_COUNT）"
echo "DUMP_FILE=$DUMP_FILE"
echo "   已生成 .sha256 与 .meta；恢复前可用 scripts/dbcool-restore.sh 默认隔离模式验证可恢复性"
