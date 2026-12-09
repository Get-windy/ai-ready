-- ============================================================
-- 修复销售换货表缺失索引
--
-- 背景：PostgreSQL 的索引名在 schema 内唯一。
--   V11.47.0 先为 erp_purchase_exchange(_item) 建了 idx_exchange_* 系列索引；
--   V11.103.0 为 erp_sale_exchange(_item) 建索引时用了**相同的名字**，
--   且带 IF NOT EXISTS ⇒ 遇到同名索引直接跳过，销售换货表的 7 个索引从未建成。
--   后果：按日期/状态/仓库过滤销售换货单时走全表扫描，且不会报任何错。
--
-- 处理：用不冲突的 idx_sale_exchange_* 名字补齐。不改历史迁移（Flyway checksum）。
-- ============================================================

CREATE INDEX IF NOT EXISTS idx_sale_exchange_date
    ON erp_sale_exchange(exchange_date);
CREATE INDEX IF NOT EXISTS idx_sale_exchange_status
    ON erp_sale_exchange(status);
CREATE INDEX IF NOT EXISTS idx_sale_exchange_in_warehouse
    ON erp_sale_exchange(in_warehouse_id);
CREATE INDEX IF NOT EXISTS idx_sale_exchange_out_warehouse
    ON erp_sale_exchange(out_warehouse_id);

CREATE INDEX IF NOT EXISTS idx_sale_exchange_item_exchange
    ON erp_sale_exchange_item(exchange_id);
CREATE INDEX IF NOT EXISTS idx_sale_exchange_item_product
    ON erp_sale_exchange_item(product_id);
CREATE INDEX IF NOT EXISTS idx_sale_exchange_item_warehouse_type
    ON erp_sale_exchange_item(warehouse_type);
