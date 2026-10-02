-- 出库单号唯一约束（2026-10-02）
--
-- 背景：erp_sale_outbound.outbound_no 此前只有普通索引，而发号器是「查当前最大号 +1」
-- 且无锁，并发/多实例下两个单据会拿到同一个号。2026-10-02 巡检实测：单号
-- XSCK202609300001 同时落在两条不同客户、不同金额的单据上，下游没有任何拦截。
--
-- 本迁移做两件事：
--   1. 清洗存量重复：同 (tenant_id, outbound_no) 保留最早创建的一条，其余追加 -DUP 后缀；
--   2. 建部分唯一索引。条件含 deleted = 0，软删的行不参与约束 —— 否则「删掉旧单再建
--      同号新单」会被挡住，那是正常业务动作。
--
-- 唯一索引是**兜底**：发号器的竞态仍要在应用层修掉（改走库内原子号段），
-- 见 erp-sales 的 SaleOutboundServiceImpl#generateOutboundNo。

-- 1) 存量重复改号（保留最早创建的一条，其余加后缀，避免建索引时失败）
WITH dup AS (
    SELECT id,
           row_number() OVER (PARTITION BY tenant_id, outbound_no ORDER BY create_time, id) AS rn
    FROM erp_sale_outbound
    WHERE deleted = 0 AND outbound_no IS NOT NULL
)
UPDATE erp_sale_outbound o
SET outbound_no = o.outbound_no || '-DUP' || d.rn
FROM dup d
WHERE o.id = d.id AND d.rn > 1;

-- 2) 部分唯一索引
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_sale_outbound_tenant_no
    ON erp_sale_outbound (tenant_id, outbound_no)
    WHERE deleted = 0 AND outbound_no IS NOT NULL;
