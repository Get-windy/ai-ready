-- ============================================================
-- V11.697.0: 回填 finance_receivable 缺失的 tenant_id
--
-- 现状（2026-11-20 生产只读核对）：
--   finance_receivable 共 9149 行，其中 tenant_id IS NULL 的 3015 行，
--   source_type 全部为 SALE_SHIPMENT，source_no 全部为 XSCKD-202609xx-xxx
--   （销售出库单），source_id 为 19 位雪花 ID，customer_id 为 varchar。
--
-- 回填口径（按可信度从高到低，且均已验证 join 命中率）：
--   ① source_type = 'SALE_SHIPMENT' → erp_sale_outbound.id（id 为 PK）
--      命中 3015/3015（100%），且 outbound.tenant_id 与
--      biz_party(customer_id).tenant_id 交叉核对 3015/3015 一致，
--      不存在跨 id 域误关联。
--   ② 兜底：customer_id → biz_party.id（PK）。customer_id 是 varchar，
--      用 id::text 精确比对（已验证 3015/3015 命中，且无前导零），
--      不做 bigint 强转，避免非法字符串/数值溢出导致迁移报错。
--      仅在 ① 未命中的剩余行上生效。
--   ③ 仍无法判定的行保持 tenant_id = NULL，不硬塞系统租户 1；
--      由末尾 DO 块输出数量，交由人工判定后再单独处理。
--
-- 幂等：只更新 tenant_id IS NULL 的行，重复执行是 no-op。
-- 不修改任何金额/状态/单据号字段；不加 NOT NULL 约束。
-- ============================================================

-- ① 销售出库单 → 出库单主表继承租户
UPDATE finance_receivable r
   SET tenant_id = o.tenant_id
  FROM erp_sale_outbound o
 WHERE r.tenant_id IS NULL
   AND r.source_type = 'SALE_SHIPMENT'
   AND o.id = r.source_id
   AND o.tenant_id IS NOT NULL;

-- ② 兜底：客户主数据继承租户（id::text 精确比对，不做数值强转）
UPDATE finance_receivable r
   SET tenant_id = p.tenant_id
  FROM biz_party p
 WHERE r.tenant_id IS NULL
   AND p.id::text = r.customer_id
   AND p.tenant_id IS NOT NULL;

-- ③ 收口核对：输出回填结果，剩余无法判定的行保留 NULL
DO $$
DECLARE
    remaining BIGINT;
    unresolved BIGINT;
BEGIN
    SELECT count(*) INTO remaining
      FROM finance_receivable
     WHERE tenant_id IS NULL;

    -- 既无出库单、也无匹配客户主数据的行：迁移不做任何猜测
    SELECT count(*) INTO unresolved
      FROM finance_receivable r
     WHERE r.tenant_id IS NULL
       AND NOT EXISTS (
           SELECT 1 FROM biz_party p
            WHERE p.id::text = r.customer_id
              AND p.tenant_id IS NOT NULL);

    RAISE NOTICE 'V11.697.0: finance_receivable 回填完成，仍有 % 行 tenant_id 为 NULL（其中 % 行无任何可证明来源，需人工判定，未硬塞租户 1）',
        remaining, unresolved;
END $$;
