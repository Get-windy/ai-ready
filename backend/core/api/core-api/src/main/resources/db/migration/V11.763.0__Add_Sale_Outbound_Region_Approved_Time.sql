-- 销售出库单补齐两个被映射丢弃的目标列
--
-- 背景（2026-12-06 实报）：同步日志告警
--   erp_sale_outbound.region×100 / approved_time×13
--   —— 映射里 source `rfullname` → target `region`、source `auditdate` → target `approved_time`，
--   但目标表没有这两列，_filter_by_columns 把值裁掉，页面看不到「客户区域 / 审核时间」。
--
-- 处理：补列而不是改映射（源字段语义清晰，页面也确实需要展示）。
-- 已经写入 sync_records 的历史行可以用引擎的「本地回填」按列重放补齐，不必重拉源系统。

ALTER TABLE erp_sale_outbound ADD COLUMN IF NOT EXISTS region VARCHAR(128);
ALTER TABLE erp_sale_outbound ADD COLUMN IF NOT EXISTS approved_time TIMESTAMP;

COMMENT ON COLUMN erp_sale_outbound.region IS '客户区域（外链同步 source.rfullname）';
COMMENT ON COLUMN erp_sale_outbound.approved_time IS '审核时间（外链同步 source.auditdate）';

-- ── 同批排查到的其它「映射目标列不存在」 ──────────────────────────────
-- 采购订单：折后成交额（source.discountmoney1）此前被裁掉
ALTER TABLE erp_purchase_order ADD COLUMN IF NOT EXISTS bill_amount NUMERIC(18, 4);
COMMENT ON COLUMN erp_purchase_order.bill_amount IS '折后成交额（外链同步 source.discountmoney1）';

-- 销售出库：客户信用额度快照（source.creditlimit）此前被裁掉
ALTER TABLE erp_sale_outbound ADD COLUMN IF NOT EXISTS credit_limit NUMERIC(18, 4);
COMMENT ON COLUMN erp_sale_outbound.credit_limit IS '客户信用额度快照（外链同步 source.creditlimit）';

-- 以下 4 条映射的目标列在目标表里根本不存在，且其同步项由专用逻辑写入，
-- 映射不参与执行 —— 直接下线，避免发布校验/运维页误报：
--   master:goods.qty → erp_product.available_stock（库存不在商品主档）
--   master:partygrade.code → biz_party_grade_relation.party_code（该表只有 party_id）
--   master:productprice.code → erp_product_grade_price.product_code（该表只有 product_id）
--   master:productunit.uid → erp_product_unit.unit_id（该表只有 unit_name）
UPDATE sync_field_mapping
   SET deleted = 1, update_time = now()
 WHERE tenant_id = 0
   AND profile_id = 950000000000000001
   AND mapping_status = 'PUBLISHED'
   AND deleted = 0
   AND (
        (bill_type = 'master:goods'        AND target_field = 'available_stock')
     OR (bill_type = 'master:partygrade'   AND target_field = 'party_code')
     OR (bill_type = 'master:productprice' AND target_field = 'product_code')
     OR (bill_type = 'master:productunit'  AND target_field = 'unit_id')
   );

-- 级别指定价：目标表没有 is_active，实际状态列是 status（0/1）
UPDATE sync_field_mapping
   SET target_field = 'status', update_time = now()
 WHERE tenant_id = 0
   AND profile_id = 950000000000000001
   AND mapping_status = 'PUBLISHED'
   AND deleted = 0
   AND bill_type = 'master:pricerule'
   AND target_field = 'is_active';

