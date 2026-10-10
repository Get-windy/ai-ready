-- ============================================================
-- D2 零售/POS 优惠服务端化：零售单优惠快照表 + 手动折扣审批状态
--
-- ## 背景
--   零售收银的促销 / 券 / 手动折扣此前全部取前端传参，服务端只做合计与封顶；
--   本轮改为「服务端唯一真源」：促销活动与券委托营销促销引擎（erp_promotion_activity /
--   erp_loyalty_coupon / mkt_coupon_template，**不新增促销表**），手动折扣走权限码 + 上限 + 审批。
--
-- ## 本迁移做了什么
--   1) erp_retail_order 增加 discount_approval_status：手动折扣审批状态
--      （NULL 无手动折扣 / APPROVED 免审批直接生效 / PENDING 待审批，审批前不可结算）。
--   2) 新建 erp_retail_order_promo_detail：一条优惠 × 一个商品行 = 一行，
--      记录「本次命中了哪条规则、优惠多少、何时」的**快照**，供收银小票与对账溯源。
--      与销售域 erp_sale_order_promo_detail（V11.378.0）结构对等但**独立成表** ——
--      零售单与销售订单是两套主从表，不共用子表以免串单。
--
-- ## 租户口径
--   新表带 tenant_id、**不**登记进 MyBatisPlusConfig.isTenantIgnoredTable，
--   由租户拦截器按会话租户自动过滤（与 erp_retail_order 一致）。
--
-- 【回滚】
--   ALTER TABLE erp_retail_order DROP COLUMN IF EXISTS discount_approval_status;
--   DROP TABLE IF EXISTS erp_retail_order_promo_detail;
-- ============================================================

-- ══════════════════════════════════════════════════════════════
-- 一、零售单主表：手动折扣审批状态
-- ══════════════════════════════════════════════════════════════
ALTER TABLE erp_retail_order ADD COLUMN IF NOT EXISTS discount_approval_status VARCHAR(16);

COMMENT ON COLUMN erp_retail_order.discount_approval_status
    IS '手动折扣审批状态：NULL 无手动折扣 / APPROVED 免审批直接生效 / PENDING 待审批（审批前不可结算）';

-- ══════════════════════════════════════════════════════════════
-- 二、零售单优惠明细（服务端优惠快照）
-- ══════════════════════════════════════════════════════════════
CREATE TABLE IF NOT EXISTS erp_retail_order_promo_detail (
    id               BIGINT PRIMARY KEY,
    tenant_id        BIGINT         NOT NULL DEFAULT 0,
    order_id         BIGINT,
    order_no         VARCHAR(64),
    rule_type        VARCHAR(16),   -- PROMOTION 促销活动 / COUPON 优惠券 / MANUAL 手动折扣
    rule_id          BIGINT,        -- 活动 id 或券 id；手动折扣为空
    rule_name        VARCHAR(255),  -- 活动名 / 券码 / 手动折扣
    promo_mode       VARCHAR(64),   -- 满减/打折/特价/优惠券/让价…
    scope_type       VARCHAR(16),   -- ORDER 整单级 / ITEM 商品行级
    line_no          INTEGER,
    product_id       BIGINT,
    discount_amount  NUMERIC(18, 2),
    coupon_id        BIGINT,
    coupon_code      VARCHAR(64),
    source_text      VARCHAR(255),  -- 命中/计算说明（溯源文案，如「未达门槛」的对照说明）
    remark           VARCHAR(255),
    deleted          INTEGER        NOT NULL DEFAULT 0,
    create_time      TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_retail_order_promo_detail_order
    ON erp_retail_order_promo_detail (order_id);

COMMENT ON TABLE erp_retail_order_promo_detail IS '零售单优惠明细（服务端优惠快照，一优惠 × 一商品行 = 一行）';
COMMENT ON COLUMN erp_retail_order_promo_detail.rule_type IS '规则类别：PROMOTION 促销活动 / COUPON 优惠券 / MANUAL 手动折扣';
COMMENT ON COLUMN erp_retail_order_promo_detail.discount_amount IS '该优惠在该商品行分摊到的优惠额';
COMMENT ON COLUMN erp_retail_order_promo_detail.source_text IS '命中/计算说明（溯源文案）';

-- ══════════════════════════════════════════════════════════════
-- 三、自检
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_tbl       INTEGER;
    v_col       INTEGER;
    v_idx       INTEGER;
    v_tenant    INTEGER;
BEGIN
    -- 1) 快照表已建
    SELECT COUNT(*) INTO v_tbl FROM information_schema.tables
     WHERE table_name = 'erp_retail_order_promo_detail';
    IF v_tbl <> 1 THEN
        RAISE EXCEPTION '自检失败：erp_retail_order_promo_detail 未建成（找到 % 张）', v_tbl;
    END IF;

    -- 2) 主表审批状态列已加
    SELECT COUNT(*) INTO v_col FROM information_schema.columns
     WHERE table_name = 'erp_retail_order' AND column_name = 'discount_approval_status';
    IF v_col <> 1 THEN
        RAISE EXCEPTION '自检失败：erp_retail_order.discount_approval_status 列缺失';
    END IF;

    -- 3) 快照表带 tenant_id（租户口径：带列 = 由拦截器自动过滤）
    SELECT COUNT(*) INTO v_tenant FROM information_schema.columns
     WHERE table_name = 'erp_retail_order_promo_detail' AND column_name = 'tenant_id';
    IF v_tenant <> 1 THEN
        RAISE EXCEPTION '自检失败：erp_retail_order_promo_detail 缺 tenant_id 列';
    END IF;

    -- 4) 索引已建
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE indexname = 'idx_retail_order_promo_detail_order';
    IF v_idx <> 1 THEN
        RAISE EXCEPTION '自检失败：idx_retail_order_promo_detail_order 未建成';
    END IF;

    RAISE NOTICE 'V11.617.0 自检通过：零售优惠快照表 + 审批状态列 + 订单索引（均带 tenant_id）';
END $$;
