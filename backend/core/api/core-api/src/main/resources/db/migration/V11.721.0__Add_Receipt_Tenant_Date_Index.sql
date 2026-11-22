-- 工作台 /api/dashboard/stats 的「今日回款」按 tenant_id + receipt_date 过滤，
-- 但 erp_receipt 原先没有日期索引（只有 pkey / customer_id / receipt_no / tenant_id），
-- 只能全表顺序扫描。2026-11-22 实测 EXPLAIN：26,006 buffers ≈ 203MB/次，
-- 冷缓存或并发时会把工作台首屏拖进十几秒。
--
-- 部分索引与查询谓词 deleted = 0 对齐，避免把已删除行也放进索引。
CREATE INDEX IF NOT EXISTS idx_receipt_tenant_date
    ON erp_receipt (tenant_id, receipt_date)
    WHERE deleted = 0;
