#!/usr/bin/env bash
# =====================================================================
# Wave1 T1.6 — 版本升级与自动回滚
#
# 用法：
#   bash scripts/upgrade.sh --from <旧版本tag> --to <新版本tag> [--skip-backup] [--restore-db-on-rollback]
#   bash scripts/upgrade.sh --help
#
# 流程：备份（Postgres custom-format dump + TOC 校验）→ 同步切换 APP_VERSION 与
#       BACKEND_JAVA/BACKEND_PYTHON/CRDT_SERVICE/FRONTEND_VERSION 覆盖键 → 等待健康 →
#       冒烟 → 失败自动回滚全部 5 个版本键到升级前值（数据库默认不自动覆盖，显式
#       --restore-db-on-rollback 时才用 dbcool-restore.sh 单事务恢复）
#
# 退出码：0 = 升级成功；1 = 升级失败且已回滚；2 = 前置条件缺失
# =====================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
FROM_TAG=""
TO_TAG=""
SKIP_BACKUP=0
SKIP_PULL=0
RESTORE_DB_ON_ROLLBACK=0
BACKUP_FILE=""
SMOKE_SCRIPT=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --from) FROM_TAG="$2"; shift 2 ;;
    --to)   TO_TAG="$2"; shift 2 ;;
    --skip-backup) SKIP_BACKUP=1; shift ;;
    --skip-pull) SKIP_PULL=1; shift ;;
    --smoke-script) SMOKE_SCRIPT="$2"; shift 2 ;;
    --restore-db-on-rollback) RESTORE_DB_ON_ROLLBACK=1; shift ;;
    --help|-h) grep '^#' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "未知参数: $1"; exit 2 ;;
  esac
done

# 只读取需要的键，不 source 整个 .env 以避免执行任意 shell 代码
env_value() {
  grep -E "^$1=" "$ROOT/.env" | tail -1 | cut -d= -f2- | tr -d '\r' || true
}
PG_USER="$(env_value POSTGRES_USER)"; PG_USER="${PG_USER:-nocobase}"
PG_DB="$(env_value POSTGRES_DB)"; PG_DB="${PG_DB:-nocobase}"
PG_CONTAINER_NAME="$(env_value PG_CONTAINER)"
if [[ -z "$PG_CONTAINER_NAME" ]] && docker inspect -f '{{.State.Running}}' nocobase-postgres 2>/dev/null | grep -q true; then
  PG_CONTAINER_NAME="nocobase-postgres"
fi
BACKUP_SCRIPT="${UPGRADE_BACKUP_SCRIPT:-$ROOT/scripts/dbcool-backup.sh}"
RESTORE_SCRIPT="${UPGRADE_RESTORE_SCRIPT:-$ROOT/scripts/dbcool-restore.sh}"

[[ -z "$FROM_TAG" || -z "$TO_TAG" ]] && { echo "❌ 退出码 2：必须提供 --from <旧tag> --to <新tag>"; exit 2; }
[[ "$FROM_TAG" =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ && "$TO_TAG" =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ ]] || {
  echo "❌ 退出码 2：版本 tag 只能包含字母、数字、点、下划线、连字符（防注入）" >&2
  exit 2
}
[[ -f "$ROOT/.env" ]] || { echo "❌ 退出码 2：缺少 $ROOT/.env"; exit 2; }
CURRENT_ENV_TAG="$(grep -E '^APP_VERSION=' "$ROOT/.env" | tail -1 | cut -d= -f2- || true)"
[[ -n "$CURRENT_ENV_TAG" ]] || { echo "❌ 退出码 2：.env 缺少 APP_VERSION"; exit 2; }
[[ "$CURRENT_ENV_TAG" == "$FROM_TAG" ]] || {
  echo "❌ 退出码 2：.env APP_VERSION=$CURRENT_ENV_TAG 与 --from $FROM_TAG 不一致" >&2
  exit 2
}
command -v docker >/dev/null || { echo "❌ 退出码 2：docker 不可用"; exit 2; }
docker compose version >/dev/null 2>&1 || { echo "❌ 退出码 2：docker compose 不可用"; exit 2; }

COMPOSE="$ROOT/docker-compose.yml"
log() { echo "▶ $*"; }

VERSION_KEYS="APP_VERSION BACKEND_JAVA_VERSION BACKEND_PYTHON_VERSION CRDT_SERVICE_VERSION FRONTEND_VERSION"
PREV_VERSIONS_FILE="$ROOT/.upgrade-prev-versions.$$"

# 纯 awk 读写版本键，不调用 python3 - stdin（部分国产 OS 的 kysec 会拦截 stdin 脚本），
# 且通过 cat 覆盖原文件而非 mv，保留 .env 的 inode、权限位和 kysec 安全标签。
save_current_versions() {
  local k v
  : > "$PREV_VERSIONS_FILE"
  for k in $VERSION_KEYS; do
    v="$(awk -v k="$k" 'index($0, k "=") == 1 {v = substr($0, length(k) + 2); found = 1} END {if (found) printf "%s", v; else printf "__UNSET__"}' "$ROOT/.env")"
    printf '%s=%s\n' "$k" "$v" >> "$PREV_VERSIONS_FILE"
  done
}

# 将全部 5 个版本键统一设为指定 tag（docker-compose.yml 对 BACKEND_JAVA_VERSION 等优先级高于 APP_VERSION）
set_env_app_version() {
  local tag="$1" env_file="$ROOT/.env" tmp_file
  [[ -f "$env_file" ]] || return 0
  tmp_file="${env_file}.upgrade-tmp.$$"
  awk -v tag="$tag" '
    BEGIN { n = split("APP_VERSION BACKEND_JAVA_VERSION BACKEND_PYTHON_VERSION CRDT_SERVICE_VERSION FRONTEND_VERSION", arr, " "); for (i = 1; i <= n; i++) { is_key[arr[i]] = 1; ord[i] = arr[i] } }
    {
      matched = 0
      for (i = 1; i <= n; i++) {
        k = ord[i]
        if (index($0, k "=") == 1) {
          if (!(k in seen)) { print k "=" tag; seen[k] = 1 }
          matched = 1
          break
        }
      }
      if (!matched) print $0
    }
    END { for (i = 1; i <= n; i++) { k = ord[i]; if (!(k in seen)) print k "=" tag } }
  ' "$env_file" > "$tmp_file"
  cat "$tmp_file" > "$env_file"
  rm -f "$tmp_file"
}

# 回滚时精确恢复升级前各覆盖键的值（原先未设置的键恢复为未设置，避免改变 compose 解析行为）
restore_prev_versions() {
  [[ -f "$PREV_VERSIONS_FILE" ]] || { set_env_app_version "$FROM_TAG"; return; }
  local env_file="$ROOT/.env"
  local tmp_file="${env_file}.restore-tmp.$$"
  awk -v state_file="$PREV_VERSIONS_FILE" '
    NR == FNR {
      pos = index($0, "=")
      if (pos > 0) { k = substr($0, 1, pos - 1); prev[k] = substr($0, pos + 1); order[++n] = k }
      next
    }
    {
      for (i = 1; i <= n; i++) {
        k = order[i]
        if (index($0, k "=") == 1) {
          if (!(k in seen)) { if (prev[k] != "__UNSET__") print k "=" prev[k]; seen[k] = 1 }
          next
        }
      }
      print $0
    }
    END {
      for (i = 1; i <= n; i++) {
        k = order[i]
        if (!(k in seen) && prev[k] != "__UNSET__") print k "=" prev[k]
      }
    }
  ' "$PREV_VERSIONS_FILE" "$env_file" > "$tmp_file"
  cat "$tmp_file" > "$env_file"
  rm -f "$tmp_file"
}

# 1) 备份：统一走 dbcool-backup.sh（pg_dump -Fc + 容器内临时文件 docker cp + pg_restore --list 校验 + SHA256）
if [[ $SKIP_BACKUP -eq 0 ]]; then
  [[ -x "$BACKUP_SCRIPT" ]] || { echo "❌ 退出码 2：备份脚本不可执行：$BACKUP_SCRIPT"; exit 2; }
  log "升级前备份 Postgres（custom-format + TOC 校验）"
  BACKUP_DIR="${BACKUP_DIR:-$ROOT/backups}"
  mkdir -p "$BACKUP_DIR"
  backup_args=(--out "$BACKUP_DIR" --keep "${UPGRADE_BACKUP_KEEP:-30}" --db "$PG_DB" --user "$PG_USER" --config-dir "$ROOT")
  [[ -n "$PG_CONTAINER_NAME" ]] && backup_args+=(--container "$PG_CONTAINER_NAME")
  backup_log="$(mktemp)"
  trap 'rm -f "$backup_log" "$PREV_VERSIONS_FILE"' EXIT
  if ! POSTGRES_USER="$PG_USER" POSTGRES_DB="$PG_DB" bash "$BACKUP_SCRIPT" "${backup_args[@]}" | tee "$backup_log"; then
    rm -f "$backup_log"
    echo "❌ 退出码 2：升级前备份失败，未执行任何镜像变更" >&2
    exit 2
  fi
  BACKUP_FILE="$(grep -E '^DUMP_FILE=' "$backup_log" | tail -n 1 | cut -d= -f2-)"
  rm -f "$backup_log"
  if [[ -z "$BACKUP_FILE" || ! -s "$BACKUP_FILE" ]]; then
    echo "❌ 未找到本次新生成的有效备份文件，中止升级" >&2
    exit 2
  fi
  log "备份完成：$BACKUP_FILE（已附 .sha256 与 .meta）"
fi

# 只解析应用服务自己的 image，避免把 postgres/redis 等基础镜像纳入 tag 断言。
# 说明：`docker compose config <svc>` 在多数版本并不会过滤到指定服务（依赖会一并展开），
# 因此这里对完整 config 输出按服务段做精确切分，仅取四个应用服务段落内的第一个 image:。
resolve_compose_app_images() {
  local svc out img
  out="$(docker compose -f "$COMPOSE" config 2>/dev/null)" || return 1
  for svc in backend-java backend-python crdt-service frontend; do
    img="$(printf '%s\n' "$out" | awk -v svc="$svc" '
      $0 ~ ("^  " svc ":$") { target = 1; next }
      target && $0 ~ /^  [A-Za-z0-9_-]+:/ { target = 0 }
      target && $0 ~ /^    image:/ { print $2; exit }
    ')"
    [[ -n "$img" ]] || return 1
    printf '%s\n' "$img"
  done
}

# 升级前探测环境是否能解析出 4 个应用镜像（mock/精简 CLI 无输出时跳过 tag 断言，与旧版 probe 语义一致）
COMPOSE_IMAGES_SUPPORTED=0
probe_compose_images_support() {
  local out
  if out="$(resolve_compose_app_images)" && [[ -n "${out//[[:space:]]/}" ]]; then
    COMPOSE_IMAGES_SUPPORTED=1
  else
    COMPOSE_IMAGES_SUPPORTED=0
  fi
}

# 校验 docker compose 解析后的 4 个应用镜像确实指向期望版本（防覆盖键优先级坑）
assert_compose_images_tag() {
  [[ "$COMPOSE_IMAGES_SUPPORTED" == "1" ]] || return 0
  local expected="$1" resolved
  if ! resolved="$(resolve_compose_app_images)"; then
    echo "❌ docker compose config 解析失败（检查 APP_VERSION 等必填变量）" >&2
    return 1
  fi
  if [[ -z "${resolved//[[:space:]]/}" ]]; then
    echo "❌ docker compose config 未返回应用镜像列表" >&2
    return 1
  fi
  local count=0 img
  while IFS= read -r img; do
    [[ -z "$img" ]] && continue
    count=$((count + 1))
    case "$img" in
      *":$expected"|"$expected") ;;
      *) echo "❌ compose 解析镜像 tag 与期望 $expected 不符：$img" >&2; return 1 ;;
    esac
  done <<< "$resolved"
  [[ "$count" -eq 4 ]] || { echo "❌ compose config 未返回全部 4 个应用镜像（实际 $count）" >&2; return 1; }
}

rollback() {
  log "回滚：恢复升级前版本键（--from $FROM_TAG）"
  restore_prev_versions
  export APP_VERSION="$FROM_TAG"
  for k in BACKEND_JAVA_VERSION BACKEND_PYTHON_VERSION CRDT_SERVICE_VERSION FRONTEND_VERSION; do
    unset "$k" || true
  done
  # 把升级前的各服务版本显式导出到当前 shell，保证紧随其后的 compose pull/up 立即使用回滚版本
  if [[ -f "$PREV_VERSIONS_FILE" ]]; then
    while IFS='=' read -r k v; do
      [[ "$v" == "__UNSET__" || -z "$k" ]] || export "$k=$v"
    done < "$PREV_VERSIONS_FILE"
  fi
  if [[ "$SKIP_PULL" == "1" ]]; then
    log "回滚跳过 pull（--skip-pull，使用本地已有镜像）"
  else
    docker compose -f "$COMPOSE" pull backend-java backend-python crdt-service frontend \
      || { echo "❌ 回滚镜像拉取失败（APP_VERSION=$FROM_TAG）" >&2; return 1; }
  fi
  docker compose -f "$COMPOSE" up -d --no-build backend-java backend-python crdt-service frontend \
    || { echo "❌ 回滚启动失败（APP_VERSION=$FROM_TAG）" >&2; return 1; }
  rm -f "$PREV_VERSIONS_FILE"
  printf '%s\n' "$FROM_TAG" > "$ROOT/.last-deployed-tag"
  if [[ -n "$BACKUP_FILE" ]]; then
    if [[ "$RESTORE_DB_ON_ROLLBACK" == "1" && -x "$RESTORE_SCRIPT" ]]; then
      log "显式启用 --restore-db-on-rollback：使用单事务原地恢复备份数据库"
      local restore_args=(--file "$BACKUP_FILE" --in-place --confirm --confirm-db "$PG_DB")
      [[ -n "$PG_CONTAINER_NAME" ]] && restore_args+=(--container "$PG_CONTAINER_NAME")
      POSTGRES_USER="$PG_USER" POSTGRES_DB="$PG_DB" bash "$RESTORE_SCRIPT" "${restore_args[@]}" || {
        echo "❌ 数据库恢复失败，请人工检查安全快照与备份：$BACKUP_FILE" >&2
        return 1
      }
    else
      log "回滚完成（镜像已回滚）。注意：数据库不会自动覆盖；如需回滚数据请人工确认后执行："
      log "  bash $RESTORE_SCRIPT --file '$BACKUP_FILE'   # 先默认隔离验证可恢复性"
      log "  bash $RESTORE_SCRIPT --file '$BACKUP_FILE' --in-place --confirm --confirm-db '$PG_DB'${PG_CONTAINER_NAME:+ --container $PG_CONTAINER_NAME}"
    fi
  else
    log "回滚完成（本次使用 --skip-backup，未创建数据库备份）"
  fi
}

# 2) 拉取精确版本镜像；生产升级不允许本地 build（离线 docker load 场景用 --skip-pull）
export APP_VERSION="$TO_TAG"
if [[ "$SKIP_PULL" == "1" ]]; then
  log "跳过镜像拉取（--skip-pull），直接校验本地镜像存在"
else
  log "拉取 APP_VERSION=$TO_TAG 的四个应用镜像"
  if ! docker compose -f "$COMPOSE" pull backend-java backend-python crdt-service frontend; then
    echo "❌ 退出码 2：目标镜像缺失或不可拉取（APP_VERSION=$TO_TAG）" >&2
    exit 2
  fi
fi

# 3) 换版本启动（先记录全部版本覆盖键原值，再统一设置为 TO_TAG）
probe_compose_images_support
save_current_versions
log "升级到 $TO_TAG（同步 APP_VERSION 与 *_VERSION 覆盖键）"
set_env_app_version "$TO_TAG"
export BACKEND_JAVA_VERSION="$TO_TAG" BACKEND_PYTHON_VERSION="$TO_TAG" CRDT_SERVICE_VERSION="$TO_TAG" FRONTEND_VERSION="$TO_TAG"
assert_compose_images_tag "$TO_TAG" || { echo "❌ compose 解析版本不符，未启动新容器" >&2; rollback; exit 1; }
if ! docker compose -f "$COMPOSE" up -d --no-build backend-java backend-python crdt-service frontend; then
  echo "❌ 启动失败"; rollback; exit 1
fi

# 4) 等待健康（最多 5 分钟，覆盖 Flyway 迁移时间）
HEALTH_TIMEOUT_SECONDS="${UPGRADE_HEALTH_TIMEOUT_SECONDS:-300}"
deadline=$((SECONDS + HEALTH_TIMEOUT_SECONDS))
healthy=0
while (( SECONDS < deadline )); do
  if [[ "$(docker inspect -f '{{.State.Health.Status}}' nocobase-backend-java 2>/dev/null || echo unknown)" == "healthy" ]]; then
    healthy=1; break
  fi
  sleep 5
done
if [[ $healthy -ne 1 ]]; then
  echo "❌ backend-java 5 分钟内未达到 healthy（含 Flyway 迁移）"; docker logs --tail 50 nocobase-backend-java || true; rollback; exit 1
fi
log "backend-java healthy（Flyway 迁移完成）"

# 5) 冒烟（可用 --smoke-script 指定非破坏性验收脚本；显式指定但文件不存在时视为失败而非静默跳过）
if [[ -n "$SMOKE_SCRIPT" && ! -f "$SMOKE_SCRIPT" ]]; then
  echo "❌ 指定的冒烟脚本不存在：$SMOKE_SCRIPT" >&2
  rollback; exit 1
fi
[[ -z "$SMOKE_SCRIPT" && -f "$ROOT/scripts/smoke.py" ]] && SMOKE_SCRIPT="$ROOT/scripts/smoke.py"
smoke_passed=0
if [[ -n "$SMOKE_SCRIPT" ]]; then
  if [[ "$SMOKE_SCRIPT" == *.py ]]; then
    if python3 "$SMOKE_SCRIPT"; then smoke_passed=1; fi
  else
    if bash "$SMOKE_SCRIPT"; then smoke_passed=1; fi
  fi
  if [[ "$smoke_passed" -eq 1 ]]; then
    rm -f "$PREV_VERSIONS_FILE"
    printf '%s\n' "$FROM_TAG" > "$ROOT/.prev-deployed-tag"
    printf '%s\n' "$TO_TAG" > "$ROOT/.last-deployed-tag"
    log "✅ 升级成功：APP_VERSION $FROM_TAG → $TO_TAG"
    exit 0
  else
    echo "❌ 冒烟未通过"; rollback; exit 1
  fi
else
  echo "ℹ️  未找到 scripts/smoke.py，跳过冒烟（未实测冒烟路径）"
  rm -f "$PREV_VERSIONS_FILE"
  printf '%s\n' "$FROM_TAG" > "$ROOT/.prev-deployed-tag"
  printf '%s\n' "$TO_TAG" > "$ROOT/.last-deployed-tag"
  log "✅ 升级成功（无冒烟验证）：APP_VERSION $FROM_TAG → $TO_TAG"
  exit 0
fi
