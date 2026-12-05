-- ══════════════════════════════════════════════════════════════════════════════
-- 商城订阅表补审计列
--
-- 两张表实体继承 BaseEntity（带 create_by / update_by，MetaObjectHandler 会自动填充），
-- 但 V11.742.0 建表时漏了这两列 ⇒ INSERT 会带上不存在的列而报错。
-- 本迁移补齐；幂等。
-- ══════════════════════════════════════════════════════════════════════════════

ALTER TABLE mall_subscription    ADD COLUMN IF NOT EXISTS create_by BIGINT;
ALTER TABLE mall_subscription    ADD COLUMN IF NOT EXISTS update_by BIGINT;
ALTER TABLE mall_purchase_order  ADD COLUMN IF NOT EXISTS create_by BIGINT;
ALTER TABLE mall_purchase_order  ADD COLUMN IF NOT EXISTS update_by BIGINT;

-- BaseEntity 还带 @Version 乐观锁列，实体查询会 SELECT version；建表时同样漏了
ALTER TABLE mall_subscription    ADD COLUMN IF NOT EXISTS version INTEGER NOT NULL DEFAULT 0;
ALTER TABLE mall_purchase_order  ADD COLUMN IF NOT EXISTS version INTEGER NOT NULL DEFAULT 0;
