-- ============================================================
-- B7-3 法人间内部交易（第二步）：内部结算价策略
--
-- 设计书：《P0-六项架构改造设计-B7C1C5D1D2E5-20261010.md》〇.5
--         （所有者已拍：内部结算价**默认 = 成本价**，**可改、可配置**）。
--
-- ## 为什么可配（而不是写死成本价）
--   内部结算价直接影响**两边的税负**（A 的销项、B 的进项），是**会计与税务口径**，
--   不是实现细节 ⇒ 必须留给业务配置，不能由代码替客户定死。
--
-- ## 策略落在「调出法人」上（销方定价）
--   法人 A 调货给法人 B ⇒ A 是销方、按 A 的策略定价。故策略列加在 `sys_org`，
--   只对 `org_type = COMPANY`（法人）节点有意义（普通组织节点忽略这两列）。
--
-- ## 四种取值（服务层校验，本迁移不做 CHECK 约束）
--   · `COST`      成本价（**默认**）= 调出方的成本单价
--   · `COST_PLUS` 成本加成 = 成本 × (1 + internal_markup_rate)
--   · `MARKET`    市场价     = 商品对外的市场单价
--   · `MANUAL`    手工指定   = 不自动算，由单据上人工填写
--
-- ## 回滚
--   ALTER TABLE sys_org DROP COLUMN IF EXISTS internal_price_mode, DROP COLUMN IF EXISTS internal_markup_rate;
-- ============================================================

ALTER TABLE sys_org ADD COLUMN IF NOT EXISTS internal_price_mode VARCHAR(20) DEFAULT 'COST';
ALTER TABLE sys_org ADD COLUMN IF NOT EXISTS internal_markup_rate DECIMAL(9,4) DEFAULT 0;

COMMENT ON COLUMN sys_org.internal_price_mode IS '法人间内部交易结算价策略（B7-3，仅 COMPANY 有意义）：COST 成本价(默认)/COST_PLUS 成本加成/MARKET 市场价/MANUAL 手工指定';
COMMENT ON COLUMN sys_org.internal_markup_rate IS '成本加成率（internal_price_mode=COST_PLUS 时生效，0.1 表示加价 10%）';

-- 自检：两列都在
DO $$
DECLARE
    v_col INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_col FROM information_schema.columns
     WHERE table_name = 'sys_org' AND column_name IN ('internal_price_mode','internal_markup_rate');
    IF v_col <> 2 THEN
        RAISE EXCEPTION '自检失败：sys_org 只加了 % 列（期望 2）', v_col;
    END IF;

    RAISE NOTICE 'V11.627.0 自检通过：sys_org 加 internal_price_mode/internal_markup_rate';
END $$;
