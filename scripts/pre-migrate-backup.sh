#!/bin/bash
# ============================================================
# 迁移前备份 / 预检（审计 C3）
#
# 为什么需要它：本应用启动时由 Flyway 自动执行迁移，而当前**没有**
#   ① 迁移前的数据库备份；② 迁移前的预检（待执行版本、是否有 out-of-order）。
# 迁移是不可逆的（回滚镜像不会回滚数据库），所以"发布前留一份可还原的档"
# 是唯一的安全网。
#
# 用法：
#   DB_PASSWORD=xxx scripts/pre-migrate-backup.sh
#   # 或用与 docker-compose 一致的参数
#   PGHOST=localhost PGPORT=5432 PGDATABASE=devdb PGUSER=devuser PGPASSWORD=xxx \
#       scripts/pre-migrate-backup.sh
#
# 退出码：0 = 备份成功且可读；非 0 = 备份失败（**部署流程应据此中止**）。
# ============================================================
set -euo pipefail

PGHOST="${PGHOST:-localhost}"
PGPORT="${PGPORT:-5432}"
PGDATABASE="${PGDATABASE:-devdb}"
PGUSER="${PGUSER:-postgres}"
# 兼容两种口令变量名（compose 用 DB_PASSWORD）
export PGPASSWORD="${PGPASSWORD:-${DB_PASSWORD:-}}"

BACKUP_DIR="${BACKUP_DIR:-backups}"
STAMP="$(date '+%Y%m%d_%H%M%S')"
DUMP_FILE="${BACKUP_DIR}/${PGDATABASE}_premigrate_${STAMP}.dump"
META_FILE="${BACKUP_DIR}/${PGDATABASE}_premigrate_${STAMP}.flyway.txt"

# pg_dump / pg_restore 可能不在 PATH（Windows 上尤为常见），允许显式指定 bin 目录；
# 未指定时自动探测本机 PostgreSQL 安装（2026-10-02：本机装了 PostgreSQL 18 但不在 PATH）。
PG_BIN_DIR="${PG_BIN_DIR:-}"
if [[ -z "$PG_BIN_DIR" ]] && ! command -v pg_dump >/dev/null 2>&1; then
    for cand in /c/Program\ Files/PostgreSQL/*/bin /c/Program\ Files\ \(x86\)/PostgreSQL/*/bin; do
        if [[ -x "$cand/pg_dump" || -x "$cand/pg_dump.exe" ]]; then
            PG_BIN_DIR="$cand"
            break
        fi
    done
fi
if [[ -n "$PG_BIN_DIR" ]]; then
    export PATH="${PG_BIN_DIR}:${PATH}"
fi

log()  { echo "[pre-migrate] $*"; }
fail() { echo "[pre-migrate][FAIL] $*" >&2; exit 1; }

log "使用 PG 客户端目录：${PG_BIN_DIR:-（PATH 中）}"
command -v pg_dump    >/dev/null 2>&1 || fail "找不到 pg_dump。装 PostgreSQL 客户端，或设置 PG_BIN_DIR 指向其 bin 目录。"
command -v pg_restore >/dev/null 2>&1 || fail "找不到 pg_restore（备份完整性校验需要它）。"

mkdir -p "$BACKUP_DIR"

log "备份 ${PGUSER}@${PGHOST}:${PGPORT}/${PGDATABASE} → ${DUMP_FILE}"
# -Fc = 自定义格式：支持 pg_restore 选择性还原与校验；比纯文本更小更快
pg_dump -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDATABASE" -Fc -f "$DUMP_FILE" \
    || fail "pg_dump 失败（口令/连通性/权限？）"

# 完整性校验：能列出目录才说明 dump 没截断
pg_restore --list "$DUMP_FILE" >/dev/null 2>&1 || fail "备份文件校验失败（pg_restore --list 读不出来），不要继续部署。"

DUMP_SIZE="$(wc -c < "$DUMP_FILE" | tr -d ' ')"
[[ "$DUMP_SIZE" -gt 0 ]] || fail "备份文件为空。"
log "备份完成，大小 ${DUMP_SIZE} 字节，校验通过。"

# 记录迁移前状态：待发布版本与已执行版本对比，便于事后定位"是哪次迁移改坏的"
{
    echo "# 迁移前快照 ${STAMP}"
    echo "# 数据库 ${PGHOST}:${PGPORT}/${PGDATABASE}"
    echo "## 已执行迁移（flyway_schema_history）"
    psql -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDATABASE" -A -F'|' -c \
        "SELECT installed_rank, version, description, success
           FROM flyway_schema_history
          ORDER BY installed_rank DESC
          LIMIT 20" 2>/dev/null || echo "(读不到 flyway_schema_history —— 库尚未初始化或表名不同)"
    echo
    echo "## 迁移目录里最新 10 个版本（发布后应包含在 history 中）"
    ls -1 backend/core/api/core-api/src/main/resources/db/migration/ 2>/dev/null \
        | grep -E '^V[0-9]' | sort -V | tail -10 || echo "(未找到迁移目录，请从仓库根目录运行)"
} > "$META_FILE"

log "迁移前状态已记录 → ${META_FILE}"
log "如需还原：pg_restore -h $PGHOST -p $PGPORT -U $PGUSER -d $PGDATABASE --clean --if-exists $DUMP_FILE"
log "OK"
