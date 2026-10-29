-- ═══════════════════════════════════════════════════════════════
-- 外部 AI 下单幂等键
--
-- 外部 AI 系统使用普通账号登录（Post /api/user/login），下单时传
-- external_order_id + 可选 source；本系统写入：
--   erp_sale_order.third_party_order_no = <source>:<external_order_id>
--
-- source 为空时取当前登录账号的用户名，因此不同 AI 账号之间天然隔离。
-- 本索引保证同一租户、同一 source、同一外部单号只会落一张销售订单；
-- 并发重复提交时由数据库兜底，应用层捕获唯一键冲突后回查。
--
-- ⚠️ 上线前必须先查重；若已有重复行，本索引会创建失败：
--   SELECT tenant_id, third_party_order_no, COUNT(*)
--   FROM erp_sale_order
--   WHERE third_party_order_no IS NOT NULL AND deleted = 0
--   GROUP BY tenant_id, third_party_order_no
--   HAVING COUNT(*) > 1;
--
-- 部分唯一索引：NULL 不参与，软删行不阻塞重新下单。
-- ═══════════════════════════════════════════════════════════════
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_sale_order_tenant_third_party_no
    ON erp_sale_order (tenant_id, third_party_order_no)
    WHERE third_party_order_no IS NOT NULL AND deleted = 0;

-- ═══════════════════════════════════════════════════════════════
-- 售后单幂等键：退货申请单 / 换货单
-- 外部 AI 传 external_return_id / external_exchange_id，落库为
--   third_party_no = <source>:<external_id>
-- ═══════════════════════════════════════════════════════════════
ALTER TABLE erp_sale_return
    ADD COLUMN IF NOT EXISTS third_party_no VARCHAR(200);

ALTER TABLE erp_sale_exchange
    ADD COLUMN IF NOT EXISTS third_party_no VARCHAR(200);

CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_sale_return_tenant_third_party_no
    ON erp_sale_return (tenant_id, third_party_no)
    WHERE third_party_no IS NOT NULL AND deleted = 0;

CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_sale_exchange_tenant_third_party_no
    ON erp_sale_exchange (tenant_id, third_party_no)
    WHERE third_party_no IS NOT NULL AND deleted = 0;
