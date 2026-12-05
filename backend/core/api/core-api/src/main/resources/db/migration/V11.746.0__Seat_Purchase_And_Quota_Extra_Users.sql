-- ══════════════════════════════════════════════════════════════════════════════
-- 操作员席位：独立追加购买 + 配额记录额外席位
--
--   年中追加席位按「剩余天数 / 365」折算价格；
--   席位有效期跟随当前套餐到期日，续费时按整年重新购买。
-- ══════════════════════════════════════════════════════════════════════════════

ALTER TABLE sys_tenant_quota ADD COLUMN IF NOT EXISTS extra_users INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tenant_plan_order ADD COLUMN IF NOT EXISTS order_type VARCHAR(16) NOT NULL DEFAULT 'PLAN';

-- 存量配额：max_users 超出套餐包含数的部分视为已购额外席位
UPDATE sys_tenant_quota q
SET extra_users = GREATEST(0, q.max_users - p.max_users)
  FROM sys_tenant t
  JOIN sys_tenant_package p
    ON p.package_code = COALESCE(NULLIF(t.level, ''), 'basic')
   AND p.deleted = 0
 WHERE q.tenant_id = t.id AND t.deleted = 0 AND t.id <> 1;

DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n
      FROM information_schema.columns
     WHERE table_name = 'tenant_plan_order' AND column_name = 'order_type';
    IF n = 0 THEN
        RAISE EXCEPTION 'tenant_plan_order.order_type 未创建';
    END IF;
END $$;
