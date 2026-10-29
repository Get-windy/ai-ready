-- ═══════════════════════════════════════════════════════════════
-- 发票租户隔离补数据
--
-- invoice / invoice_application 的 tenant_id 列早已存在（VARCHAR(50)），
-- 但历史写入没有赋值 → 发票查询无法按租户过滤。
-- 这里按客户/供应商档案回填；两者都没有的发票保持 NULL，
-- 查询侧 `i.tenantId = :tenantId` 会自然排除（fail-closed）。
-- ═══════════════════════════════════════════════════════════════

UPDATE invoice i
SET tenant_id = COALESCE(
    (SELECT p.tenant_id::text FROM biz_party p WHERE p.id = i.customer_id LIMIT 1),
    (SELECT p.tenant_id::text FROM biz_party p WHERE p.id = i.supplier_id LIMIT 1),
    (SELECT a.tenant_id FROM invoice_application a WHERE a.id = i.application_id LIMIT 1)
)
WHERE i.tenant_id IS NULL;

UPDATE invoice_application a
SET tenant_id = COALESCE(
    (SELECT p.tenant_id::text FROM biz_party p WHERE p.id = a.customer_id LIMIT 1),
    (SELECT p.tenant_id::text FROM biz_party p WHERE p.id = a.supplier_id LIMIT 1)
)
WHERE a.tenant_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_invoice_tenant_id ON invoice (tenant_id);
CREATE INDEX IF NOT EXISTS idx_invoice_application_tenant_id ON invoice_application (tenant_id);
