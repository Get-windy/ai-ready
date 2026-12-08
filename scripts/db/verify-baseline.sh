#!/usr/bin/env bash
# 在一次性 PostgreSQL 容器里加载 schema 基线，验证它能从空库完整建起来。
# 用法：bash scripts/db/verify-baseline.sh
# 依赖：docker（本地或 GitHub Actions runner 自带）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BASELINE="$ROOT/backend/sql/baseline/ai-ready-baseline-v11.770.0.sql"
CONTAINER="ai-ready-baseline-verify-$$"
MIN_TABLES="${MIN_TABLES:-500}"

if [[ ! -f "$BASELINE" ]]; then
  echo "[baseline] 找不到基线文件: $BASELINE" >&2
  exit 1
fi

cleanup() {
  docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "[baseline] 启动临时 PostgreSQL..."
docker run -d --name "$CONTAINER" \
  -e POSTGRES_PASSWORD=verify \
  -e POSTGRES_DB=ai_ready \
  postgres:15-alpine >/dev/null

for _ in $(seq 1 60); do
  if docker exec "$CONTAINER" pg_isready -U postgres >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
docker exec "$CONTAINER" pg_isready -U postgres

echo "[baseline] 加载 $BASELINE"
docker exec -i "$CONTAINER" psql -U postgres -d ai_ready -v ON_ERROR_STOP=1 < "$BASELINE" >/dev/null

COUNT="$(docker exec "$CONTAINER" psql -U postgres -d ai_ready -Atc \
  "select count(*) from information_schema.tables where table_schema='public'")"
echo "[baseline] public schema 表数量: $COUNT"

if [[ "$COUNT" -lt "$MIN_TABLES" ]]; then
  echo "[baseline] 表数量少于 $MIN_TABLES，基线可能不完整" >&2
  exit 1
fi

# 关键表/索引抽查：确认基线不是“只建了空壳”
for obj in erp_sale_order erp_stock erp_stock_log crm_customer; do
  docker exec "$CONTAINER" psql -U postgres -d ai_ready -Atc \
    "select 1 from information_schema.tables where table_schema='public' and table_name='$obj'" \
    | grep -q 1 || { echo "[baseline] 缺少关键表: $obj" >&2; exit 1; }
done

for idx in uk_erp_stock_log_source_item uk_erp_sale_order_tenant_no_src uk_erp_retail_order_tenant_no; do
  docker exec "$CONTAINER" psql -U postgres -d ai_ready -Atc \
    "select 1 from pg_indexes where schemaname='public' and indexname='$idx'" \
    | grep -q 1 || { echo "[baseline] 缺少关键索引: $idx" >&2; exit 1; }
done

echo "[baseline] OK"
