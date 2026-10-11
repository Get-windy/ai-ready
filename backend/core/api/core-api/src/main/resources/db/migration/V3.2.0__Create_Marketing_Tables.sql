-- =====================================================
-- V3.2.0: 营销管理模块 - 全部11种子类型 + 结算控制
-- =====================================================

-- ════════════════════════════════════════════════════
-- 一、营销规则主表(所有营销活动的基础)
-- ════════════════════════════════════════════════════
CREATE TABLE IF NOT EXISTS erp_marketing_rule (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL DEFAULT 0,
    rule_code           VARCHAR(50) NOT NULL,
    rule_name           VARCHAR(200) NOT NULL,
    rule_type           VARCHAR(30) NOT NULL,
    rule_subtype        VARCHAR(30),
    priority            INTEGER DEFAULT 0,
    is_stackable        INTEGER NOT NULL DEFAULT 0,
    start_time          TIMESTAMP,
    end_time            TIMESTAMP,
    time_limit_type     VARCHAR(20) DEFAULT 'NONE',
    weekly_bits         INTEGER DEFAULT 0,
    daily_start         TIME,
    daily_end           TIME,

    -- 适用条件
    min_order_amount    DECIMAL(20,2) DEFAULT 0,
    max_order_amount    DECIMAL(20,2) DEFAULT 0,
    min_quantity        INTEGER DEFAULT 0,
    max_quantity        INTEGER DEFAULT 0,
    applicable_partner_types VARCHAR(100) DEFAULT 'ALL',
    applicable_partner_grade_ids VARCHAR(500),
    applicable_region_ids VARCHAR(500),

    -- 使用限制
    usage_limit_total   INTEGER DEFAULT 0,
    usage_limit_per_customer INTEGER DEFAULT 0,
    use_count           INTEGER DEFAULT 0,
    max_discount_amount DECIMAL(20,2) DEFAULT 0,

    -- 状态
    status              VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    remark              VARCHAR(500),
    deleted             INTEGER NOT NULL DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_marketing_rule.rule_code IS '规则编码';
COMMENT ON COLUMN erp_marketing_rule.rule_name IS '规则名称';
COMMENT ON COLUMN erp_marketing_rule.rule_type IS '规则类型 DISCOUNT折扣/THRESHOLD满减/FREIGHT免邮/GIFT赠品/TIERED阶梯价/GROUP_BUY团购/CUSTOM_PRICE客户定价/COMMISSION佣金/SHARE分享佣金/PROMOTION推广佣金';
COMMENT ON COLUMN erp_marketing_rule.rule_subtype IS '子类型(如满减的满X元减Y元)';
COMMENT ON COLUMN erp_marketing_rule.priority IS '优先级(数字越小优先级越高)';
COMMENT ON COLUMN erp_marketing_rule.is_stackable IS '是否可叠加其他规则';
COMMENT ON COLUMN erp_marketing_rule.start_time IS '生效开始时间';
COMMENT ON COLUMN erp_marketing_rule.end_time IS '生效结束时间';
COMMENT ON COLUMN erp_marketing_rule.time_limit_type IS '时间限制 NONE/RANGE/WEEKLY/DAILY';
COMMENT ON COLUMN erp_marketing_rule.weekly_bits IS '星期位图(1=周日,2=周一...64=周六)';
COMMENT ON COLUMN erp_marketing_rule.daily_start IS '每日开始时间';
COMMENT ON COLUMN erp_marketing_rule.daily_end IS '每日结束时间';
COMMENT ON COLUMN erp_marketing_rule.min_order_amount IS '最小订单金额';
COMMENT ON COLUMN erp_marketing_rule.max_order_amount IS '最大订单金额';
COMMENT ON COLUMN erp_marketing_rule.min_quantity IS '最少数量';
COMMENT ON COLUMN erp_marketing_rule.max_quantity IS '最多数量';
COMMENT ON COLUMN erp_marketing_rule.applicable_partner_types IS '适用客户类型(ALL/CUSTOMER/SUPPLIER)';
COMMENT ON COLUMN erp_marketing_rule.applicable_partner_grade_ids IS '适用客户等级ID列表(逗号分隔)';
COMMENT ON COLUMN erp_marketing_rule.applicable_region_ids IS '适用地区ID列表';
COMMENT ON COLUMN erp_marketing_rule.usage_limit_total IS '总使用次数限制(0不限)';
COMMENT ON COLUMN erp_marketing_rule.usage_limit_per_customer IS '每客户使用次数限制';
COMMENT ON COLUMN erp_marketing_rule.use_count IS '已使用次数';
COMMENT ON COLUMN erp_marketing_rule.max_discount_amount IS '最大优惠金额(0不限)';
COMMENT ON COLUMN erp_marketing_rule.status IS '状态 DRAFT/PUBLISHED/PAUSED/ENDED';
COMMENT ON TABLE erp_marketing_rule IS '营销规则主表';
CREATE INDEX IF NOT EXISTS idx_mr_tenant ON erp_marketing_rule(tenant_id);
CREATE INDEX IF NOT EXISTS idx_mr_type ON erp_marketing_rule(rule_type);
CREATE INDEX IF NOT EXISTS idx_mr_status ON erp_marketing_rule(status);
CREATE INDEX IF NOT EXISTS idx_mr_time ON erp_marketing_rule(start_time, end_time);
CREATE UNIQUE INDEX IF NOT EXISTS idx_mr_code ON erp_marketing_rule(tenant_id, rule_code);

-- 2. 营销规则适用产品范围
CREATE TABLE IF NOT EXISTS erp_marketing_rule_product (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT NOT NULL REFERENCES erp_marketing_rule(id),
    scope_type      VARCHAR(20) NOT NULL DEFAULT 'INCLUDE',
    product_id      BIGINT REFERENCES erp_product(id),
    category_id     BIGINT REFERENCES erp_product_category(id),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_marketing_rule_product.scope_type IS '范围类型 INCLUDE包含/EXCLUDE排除';
COMMENT ON COLUMN erp_marketing_rule_product.product_id IS '产品ID(NULL表示全部)';
COMMENT ON COLUMN erp_marketing_rule_product.category_id IS '分类ID(NULL表示全部)';
COMMENT ON TABLE erp_marketing_rule_product IS '营销规则适用产品范围';
CREATE INDEX IF NOT EXISTS idx_mrp_rule ON erp_marketing_rule_product(rule_id);
CREATE INDEX IF NOT EXISTS idx_mrp_product ON erp_marketing_rule_product(product_id);

-- 3. 营销规则适用客户范围
CREATE TABLE IF NOT EXISTS erp_marketing_rule_partner (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT NOT NULL REFERENCES erp_marketing_rule(id),
    scope_type      VARCHAR(20) NOT NULL DEFAULT 'INCLUDE',
    partner_id      BIGINT REFERENCES erp_partner(id),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_marketing_rule_partner.scope_type IS '范围类型 INCLUDE包含/EXCLUDE排除';
COMMENT ON COLUMN erp_marketing_rule_partner.partner_id IS '客户ID(NULL表示全部)';
COMMENT ON TABLE erp_marketing_rule_partner IS '营销规则适用客户范围';
CREATE INDEX IF NOT EXISTS idx_mrpart_rule ON erp_marketing_rule_partner(rule_id);

-- ════════════════════════════════════════════════════
-- 二、各规则类型的特定配置
-- ════════════════════════════════════════════════════

-- 2.1 折扣规则(DISCOUNT)
CREATE TABLE IF NOT EXISTS erp_marketing_discount (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT NOT NULL UNIQUE REFERENCES erp_marketing_rule(id),
    discount_type   VARCHAR(20) NOT NULL,
    discount_value  DECIMAL(20,6) NOT NULL,
    is_product_level INTEGER NOT NULL DEFAULT 0,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_marketing_discount.discount_type IS '折扣类型 PERCENT百分比/AMOUNT固定金额';
COMMENT ON COLUMN erp_marketing_discount.discount_value IS '折扣值(百分比为0-100的数字,金额为具体值)';
COMMENT ON COLUMN erp_marketing_discount.is_product_level IS '是否按单品折扣(否则按订单)';
COMMENT ON TABLE erp_marketing_discount IS '折扣规则配置';
CREATE INDEX IF NOT EXISTS idx_md_rule ON erp_marketing_discount(rule_id);

-- 2.2 满减规则(THRESHOLD)
CREATE TABLE IF NOT EXISTS erp_marketing_threshold (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT NOT NULL REFERENCES erp_marketing_rule(id),
    threshold_type  VARCHAR(20) NOT NULL,
    threshold_value DECIMAL(20,2) NOT NULL,
    benefit_type    VARCHAR(20) NOT NULL,
    benefit_value   DECIMAL(20,6) NOT NULL,
    is_multi_grade  INTEGER NOT NULL DEFAULT 0,
    next_rule_id    BIGINT REFERENCES erp_marketing_threshold(id),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_marketing_threshold.threshold_type IS '门槛类型 AMOUNT金额/QUANTITY数量';
COMMENT ON COLUMN erp_marketing_threshold.threshold_value IS '门槛值';
COMMENT ON COLUMN erp_marketing_threshold.benefit_type IS '优惠类型 REDUCE减金额/PERCENT打折/FIXED固定价';
COMMENT ON COLUMN erp_marketing_threshold.benefit_value IS '优惠值';
COMMENT ON COLUMN erp_marketing_threshold.is_multi_grade IS '是否支持多级满减';
COMMENT ON COLUMN erp_marketing_threshold.next_rule_id IS '下一级规则ID(多级阶梯)';
COMMENT ON TABLE erp_marketing_threshold IS '满减阶梯规则配置';
CREATE INDEX IF NOT EXISTS idx_mth_rule ON erp_marketing_threshold(rule_id);

-- 2.3 免邮规则(FREIGHT_DISCOUNT)
CREATE TABLE IF NOT EXISTS erp_marketing_freight (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT NOT NULL UNIQUE REFERENCES erp_marketing_rule(id),
    freight_type    VARCHAR(20) NOT NULL DEFAULT 'FREE',
    freight_value   DECIMAL(20,6) DEFAULT 0,
    min_order_amount DECIMAL(20,2) DEFAULT 0,
    max_reduce_amount DECIMAL(20,2) DEFAULT 0,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_marketing_freight.freight_type IS '运费类型 FREE全免/REDUCE减固定/DISCOUNT打折';
COMMENT ON COLUMN erp_marketing_freight.freight_value IS '减免值(减金额/打折比例)';
COMMENT ON COLUMN erp_marketing_freight.min_order_amount IS '最低订单金额(0不限)';
COMMENT ON COLUMN erp_marketing_freight.max_reduce_amount IS '最高减免金额(0不限)';
COMMENT ON TABLE erp_marketing_freight IS '免邮规则配置';
CREATE INDEX IF NOT EXISTS idx_mf_rule ON erp_marketing_freight(rule_id);

-- 2.4 赠品规则(GIFT)
CREATE TABLE IF NOT EXISTS erp_marketing_gift (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT NOT NULL REFERENCES erp_marketing_rule(id),
    gift_type       VARCHAR(20) NOT NULL,
    gift_product_id BIGINT NOT NULL REFERENCES erp_product(id),
    gift_quantity   INTEGER NOT NULL DEFAULT 1,
    max_gifts       INTEGER DEFAULT 1,
    min_order_amount DECIMAL(20,2) DEFAULT 0,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_marketing_gift.gift_type IS '赠品类型 FIXED固定赠品/CHOICE可选赠品/MULTI多件赠品';
COMMENT ON COLUMN erp_marketing_gift.gift_quantity IS '赠送数量';
COMMENT ON COLUMN erp_marketing_gift.max_gifts IS '最多可选赠品数(CHOICE类型)';
COMMENT ON COLUMN erp_marketing_gift.min_order_amount IS '最低订单金额';
COMMENT ON TABLE erp_marketing_gift IS '赠品规则配置';
CREATE INDEX IF NOT EXISTS idx_mg_rule ON erp_marketing_gift(rule_id);

-- 2.5 阶梯价规则(TIERED)
CREATE TABLE IF NOT EXISTS erp_marketing_tiered (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT NOT NULL REFERENCES erp_marketing_rule(id),
    tier_type       VARCHAR(20) NOT NULL,
    tier_min        DECIMAL(20,6) NOT NULL,
    tier_max        DECIMAL(20,6) DEFAULT 0,
    price_type      VARCHAR(20) NOT NULL,
    price_value     DECIMAL(20,6) NOT NULL,
    sort_order      INTEGER DEFAULT 0,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_marketing_tiered.tier_type IS '阶梯类型 QUANTITY数量/AMOUNT金额';
COMMENT ON COLUMN erp_marketing_tiered.tier_min IS '阶梯下限';
COMMENT ON COLUMN erp_marketing_tiered.tier_max IS '阶梯上限(0不设上限)';
COMMENT ON COLUMN erp_marketing_tiered.price_type IS '定价类型 PERCENT打折/FIXED固定价/AMOUNT减金额';
COMMENT ON COLUMN erp_marketing_tiered.price_value IS '定价值';
COMMENT ON TABLE erp_marketing_tiered IS '阶梯价规则配置';
CREATE INDEX IF NOT EXISTS idx_mti_rule ON erp_marketing_tiered(rule_id);

-- ════════════════════════════════════════════════════
-- 三、团购模块
-- ════════════════════════════════════════════════════

-- 3.1 团购活动
CREATE TABLE IF NOT EXISTS erp_group_buy_activity (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL DEFAULT 0,
    activity_code       VARCHAR(50) NOT NULL,
    activity_name       VARCHAR(200) NOT NULL,
    product_id          BIGINT NOT NULL REFERENCES erp_product(id),
    original_price      DECIMAL(20,2) NOT NULL,
    group_price         DECIMAL(20,2) NOT NULL,
    min_group_size      INTEGER NOT NULL DEFAULT 2,
    max_group_size      INTEGER DEFAULT 0,
    time_limit_minutes  INTEGER DEFAULT 0,
    quantity_limit      INTEGER DEFAULT 0,
    total_quantity      INTEGER DEFAULT 0,
    sold_quantity       INTEGER DEFAULT 0,

    -- 时间
    start_time          TIMESTAMP NOT NULL,
    end_time            TIMESTAMP NOT NULL,

    status              VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    remark              VARCHAR(500),
    deleted             INTEGER NOT NULL DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_group_buy_activity.activity_code IS '活动编码';
COMMENT ON COLUMN erp_group_buy_activity.activity_name IS '活动名称';
COMMENT ON COLUMN erp_group_buy_activity.product_id IS '团购产品';
COMMENT ON COLUMN erp_group_buy_activity.original_price IS '原价';
COMMENT ON COLUMN erp_group_buy_activity.group_price IS '团购价';
COMMENT ON COLUMN erp_group_buy_activity.min_group_size IS '最少成团人数';
COMMENT ON COLUMN erp_group_buy_activity.max_group_size IS '最多参团人数(0不限)';
COMMENT ON COLUMN erp_group_buy_activity.time_limit_minutes IS '限时分钟(0不限时)';
COMMENT ON COLUMN erp_group_buy_activity.quantity_limit IS '每人限购数量(0不限)';
COMMENT ON COLUMN erp_group_buy_activity.total_quantity IS '总库存(0不限)';
COMMENT ON COLUMN erp_group_buy_activity.sold_quantity IS '已售数量';
COMMENT ON COLUMN erp_group_buy_activity.start_time IS '开始时间';
COMMENT ON COLUMN erp_group_buy_activity.end_time IS '结束时间';
COMMENT ON COLUMN erp_group_buy_activity.status IS '状态 DRAFT/PUBLISHED/ONGOING/ENDED';
COMMENT ON TABLE erp_group_buy_activity IS '团购活动表';
CREATE INDEX IF NOT EXISTS idx_gba_tenant ON erp_group_buy_activity(tenant_id);
CREATE INDEX IF NOT EXISTS idx_gba_product ON erp_group_buy_activity(product_id);
CREATE INDEX IF NOT EXISTS idx_gba_time ON erp_group_buy_activity(start_time, end_time);
CREATE UNIQUE INDEX IF NOT EXISTS idx_gba_code ON erp_group_buy_activity(tenant_id, activity_code);

-- 3.2 团购参与记录
CREATE TABLE IF NOT EXISTS erp_group_buy_participant (
    id              BIGSERIAL PRIMARY KEY,
    activity_id     BIGINT NOT NULL REFERENCES erp_group_buy_activity(id),
    group_id        VARCHAR(50),
    partner_id      BIGINT REFERENCES erp_partner(id),
    user_name       VARCHAR(100),
    quantity        INTEGER NOT NULL DEFAULT 1,
    order_id        BIGINT,
    order_status    VARCHAR(20),
    is_creator      INTEGER NOT NULL DEFAULT 0,
    group_status    VARCHAR(20) DEFAULT 'PENDING',
    join_time       TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_group_buy_participant.group_id IS '团编号(同一团相同编号)';
COMMENT ON COLUMN erp_group_buy_participant.partner_id IS '参与客户';
COMMENT ON COLUMN erp_group_buy_participant.user_name IS '用户名';
COMMENT ON COLUMN erp_group_buy_participant.quantity IS '购买数量';
COMMENT ON COLUMN erp_group_buy_participant.order_id IS '关联订单ID';
COMMENT ON COLUMN erp_group_buy_participant.order_status IS '订单状态';
COMMENT ON COLUMN erp_group_buy_participant.is_creator IS '是否开团人';
COMMENT ON COLUMN erp_group_buy_participant.group_status IS '参团状态 PENDING待成团/SUCCESS已成团/FAILED已失败/REFUND已退款';
COMMENT ON TABLE erp_group_buy_participant IS '团购参与记录表';
CREATE INDEX IF NOT EXISTS idx_gbp_activity ON erp_group_buy_participant(activity_id);
CREATE INDEX IF NOT EXISTS idx_gbp_group ON erp_group_buy_participant(group_id);
CREATE INDEX IF NOT EXISTS idx_gbp_partner ON erp_group_buy_participant(partner_id);

-- ════════════════════════════════════════════════════
-- 四、客户特定定价
-- ════════════════════════════════════════════════════

-- 客户特定产品价格
CREATE TABLE IF NOT EXISTS erp_customer_product_price (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    partner_id      BIGINT NOT NULL REFERENCES erp_partner(id),
    product_id      BIGINT NOT NULL REFERENCES erp_product(id),
    price_type      VARCHAR(20) NOT NULL DEFAULT 'SALE',
    price           DECIMAL(20,2) NOT NULL,
    min_order_qty   INTEGER DEFAULT 0,
    is_active       INTEGER NOT NULL DEFAULT 1,
    effective_date  TIMESTAMP,
    expire_date     TIMESTAMP,
    remark          VARCHAR(500),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_customer_product_price.partner_id IS '客户ID';
COMMENT ON COLUMN erp_customer_product_price.product_id IS '产品ID';
COMMENT ON COLUMN erp_customer_product_price.price_type IS '价格类型 SALE销售价/PURCHASE采购价';
COMMENT ON COLUMN erp_customer_product_price.price IS '特定价格';
COMMENT ON COLUMN erp_customer_product_price.min_order_qty IS '最小起订量';
COMMENT ON COLUMN erp_customer_product_price.effective_date IS '生效日期';
COMMENT ON COLUMN erp_customer_product_price.expire_date IS '失效日期';
COMMENT ON TABLE erp_customer_product_price IS '客户特定产品价格表';
CREATE INDEX IF NOT EXISTS idx_cpp_partner ON erp_customer_product_price(partner_id);
CREATE INDEX IF NOT EXISTS idx_cpp_product ON erp_customer_product_price(product_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_cpp_unique ON erp_customer_product_price(tenant_id, partner_id, product_id, price_type);

-- ════════════════════════════════════════════════════
-- 五、佣金模块
-- ════════════════════════════════════════════════════

-- 5.1 佣金规则
CREATE TABLE IF NOT EXISTS erp_commission_rule (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL DEFAULT 0,
    rule_code           VARCHAR(50) NOT NULL,
    rule_name           VARCHAR(200) NOT NULL,
    commission_type     VARCHAR(30) NOT NULL,
    calc_basis          VARCHAR(20) NOT NULL DEFAULT 'AMOUNT',
    calc_method         VARCHAR(20) NOT NULL DEFAULT 'PERCENT',
    commission_value    DECIMAL(20,6) NOT NULL,
    max_commission      DECIMAL(20,2) DEFAULT 0,
    min_order_amount    DECIMAL(20,2) DEFAULT 0,

    -- 适用范围
    applicable_products VARCHAR(500),
    applicable_partner_grades VARCHAR(500),

    status              VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    remark              VARCHAR(500),
    deleted             INTEGER NOT NULL DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_commission_rule.rule_code IS '规则编码';
COMMENT ON COLUMN erp_commission_rule.rule_name IS '规则名称';
COMMENT ON COLUMN erp_commission_rule.commission_type IS '佣金类型 SALE销售佣金/PROMOTION推广佣金/SHARE分享佣金';
COMMENT ON COLUMN erp_commission_rule.calc_basis IS '计算基础 AMOUNT按金额/QUANTITY按数量/PROFIT按利润';
COMMENT ON COLUMN erp_commission_rule.calc_method IS '计算方式 PERCENT百分比/FIXED固定金额';
COMMENT ON COLUMN erp_commission_rule.commission_value IS '佣金值';
COMMENT ON COLUMN erp_commission_rule.max_commission IS '单笔佣金上限';
COMMENT ON COLUMN erp_commission_rule.min_order_amount IS '最低订单金额';
COMMENT ON COLUMN erp_commission_rule.applicable_products IS '适用产品ID列表(ALL或逗号分隔)';
COMMENT ON COLUMN erp_commission_rule.applicable_partner_grades IS '适用客户等级ID列表';
COMMENT ON TABLE erp_commission_rule IS '佣金规则表';
CREATE INDEX IF NOT EXISTS idx_cr_tenant ON erp_commission_rule(tenant_id);
CREATE INDEX IF NOT EXISTS idx_cr_type ON erp_commission_rule(commission_type);
CREATE UNIQUE INDEX IF NOT EXISTS idx_cr_code ON erp_commission_rule(tenant_id, rule_code);

-- 5.2 佣金结算配置
CREATE TABLE IF NOT EXISTS erp_commission_settlement_config (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL DEFAULT 0,
    config_name         VARCHAR(100) NOT NULL,
    settle_cycle        VARCHAR(20) NOT NULL DEFAULT 'MONTHLY',
    settle_day          INTEGER DEFAULT 0,
    min_settle_amount   DECIMAL(20,2) DEFAULT 0,
    max_settle_amount   DECIMAL(20,2) DEFAULT 0,
    approve_required    INTEGER NOT NULL DEFAULT 1,
    status              INTEGER NOT NULL DEFAULT 1,
    remark              VARCHAR(500),
    deleted             INTEGER NOT NULL DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_commission_settlement_config.config_name IS '配置名称';
COMMENT ON COLUMN erp_commission_settlement_config.settle_cycle IS '结算周期 WEEKLY/MONTHLY/QUARTERLY/DAILY';
COMMENT ON COLUMN erp_commission_settlement_config.settle_day IS '结算日(周几/几号)';
COMMENT ON COLUMN erp_commission_settlement_config.min_settle_amount IS '最低结算金额';
COMMENT ON COLUMN erp_commission_settlement_config.max_settle_amount IS '最高结算金额(0不限)';
COMMENT ON COLUMN erp_commission_settlement_config.approve_required IS '是否需要审核';
COMMENT ON TABLE erp_commission_settlement_config IS '佣金结算配置表';

-- ════════════════════════════════════════════════════
-- 六、分享佣金模块
-- ════════════════════════════════════════════════════

-- 6.1 分享活动
CREATE TABLE IF NOT EXISTS erp_share_activity (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL DEFAULT 0,
    activity_code       VARCHAR(50) NOT NULL,
    activity_name       VARCHAR(200) NOT NULL,
    share_type          VARCHAR(20) NOT NULL DEFAULT 'PRODUCT',
    share_target_id     BIGINT,
    share_title         VARCHAR(200),
    share_description   VARCHAR(500),
    share_image_url     VARCHAR(500),

    -- 佣金规则关联
    commission_rule_id  BIGINT REFERENCES erp_commission_rule(id),
    first_visit_commission DECIMAL(20,6) DEFAULT 0,
    first_order_commission DECIMAL(20,6) DEFAULT 0,

    -- 时间
    start_time          TIMESTAMP,
    end_time            TIMESTAMP,
    daily_limit         INTEGER DEFAULT 0,
    total_limit         INTEGER DEFAULT 0,

    status              VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    remark              VARCHAR(500),
    deleted             INTEGER NOT NULL DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_share_activity.activity_code IS '活动编码';
COMMENT ON COLUMN erp_share_activity.activity_name IS '活动名称';
COMMENT ON COLUMN erp_share_activity.share_type IS '分享类型 PRODUCT产品/LINK链接/COUPON优惠券/ARTICLE文章';
COMMENT ON COLUMN erp_share_activity.share_target_id IS '分享目标ID(产品ID等)';
COMMENT ON COLUMN erp_share_activity.share_title IS '分享标题';
COMMENT ON COLUMN erp_share_activity.share_description IS '分享描述';
COMMENT ON COLUMN erp_share_activity.share_image_url IS '分享图片';
COMMENT ON COLUMN erp_share_activity.first_visit_commission IS '首次访问佣金';
COMMENT ON COLUMN erp_share_activity.first_order_commission IS '首次下单佣金';
COMMENT ON COLUMN erp_share_activity.daily_limit IS '每日分享次数上限';
COMMENT ON COLUMN erp_share_activity.total_limit IS '总次数上限';
COMMENT ON TABLE erp_share_activity IS '分享活动表';
CREATE UNIQUE INDEX IF NOT EXISTS idx_sa_code ON erp_share_activity(tenant_id, activity_code);

-- 6.2 分享关系链
CREATE TABLE IF NOT EXISTS erp_share_relation (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    activity_id     BIGINT REFERENCES erp_share_activity(id),
    sharer_id       BIGINT NOT NULL,
    visitor_id      BIGINT,
    share_code      VARCHAR(100) NOT NULL,
    visit_count     INTEGER DEFAULT 0,
    order_count     INTEGER DEFAULT 0,
    total_commission DECIMAL(20,2) DEFAULT 0,
    relation_level  INTEGER DEFAULT 1,
    first_visit_time TIMESTAMP,
    expire_time     TIMESTAMP,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_share_relation.sharer_id IS '分享人(partner_id)';
COMMENT ON COLUMN erp_share_relation.visitor_id IS '访客(partner_id)';
COMMENT ON COLUMN erp_share_relation.share_code IS '分享码(唯一)';
COMMENT ON COLUMN erp_share_relation.visit_count IS '访问次数';
COMMENT ON COLUMN erp_share_relation.order_count IS '下单次数';
COMMENT ON COLUMN erp_share_relation.total_commission IS '累计佣金';
COMMENT ON COLUMN erp_share_relation.relation_level IS '关系层级(1=直接,2=间接)';
COMMENT ON COLUMN erp_share_relation.first_visit_time IS '首次访问时间';
COMMENT ON COLUMN erp_share_relation.expire_time IS '过期时间';
COMMENT ON TABLE erp_share_relation IS '分享关系链';
CREATE INDEX IF NOT EXISTS idx_srel_sharer ON erp_share_relation(sharer_id);
CREATE INDEX IF NOT EXISTS idx_srel_visitor ON erp_share_relation(visitor_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_srel_code ON erp_share_relation(share_code);

-- 6.3 分享佣金明细
CREATE TABLE IF NOT EXISTS erp_share_commission_detail (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL DEFAULT 0,
    relation_id         BIGINT NOT NULL REFERENCES erp_share_relation(id),
    order_id            BIGINT,
    order_amount        DECIMAL(20,2) DEFAULT 0,
    commission_rate     DECIMAL(10,6) DEFAULT 0,
    commission_amount   DECIMAL(20,2) NOT NULL,
    commission_status   VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    settle_time         TIMESTAMP,
    remark              VARCHAR(500),
    deleted             INTEGER NOT NULL DEFAULT 0,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_share_commission_detail.order_id IS '订单ID';
COMMENT ON COLUMN erp_share_commission_detail.order_amount IS '订单金额';
COMMENT ON COLUMN erp_share_commission_detail.commission_rate IS '佣金比例';
COMMENT ON COLUMN erp_share_commission_detail.commission_amount IS '佣金金额';
COMMENT ON COLUMN erp_share_commission_detail.commission_status IS '状态 PENDING待结算/SETTLED已结算/CANCEL已取消';
COMMENT ON COLUMN erp_share_commission_detail.settle_time IS '结算时间';
COMMENT ON TABLE erp_share_commission_detail IS '分享佣金明细表';
CREATE INDEX IF NOT EXISTS idx_scd_relation ON erp_share_commission_detail(relation_id);
CREATE INDEX IF NOT EXISTS idx_scd_order ON erp_share_commission_detail(order_id);
CREATE INDEX IF NOT EXISTS idx_scd_status ON erp_share_commission_detail(commission_status);

-- ════════════════════════════════════════════════════
-- 七、推广渠道与推广佣金
-- ════════════════════════════════════════════════════

-- 7.1 推广渠道
CREATE TABLE IF NOT EXISTS erp_promotion_channel (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    channel_code    VARCHAR(50) NOT NULL,
    channel_name    VARCHAR(200) NOT NULL,
    channel_type    VARCHAR(30) NOT NULL DEFAULT 'SOCIAL',
    contact_person  VARCHAR(100),
    contact_phone   VARCHAR(50),
    commission_rate DECIMAL(10,6) DEFAULT 0,
    settle_cycle    VARCHAR(20) DEFAULT 'MONTHLY',
    status          VARCHAR(20) NOT NULL DEFAULT 'ENABLED',
    remark          VARCHAR(500),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_promotion_channel.channel_code IS '渠道编码';
COMMENT ON COLUMN erp_promotion_channel.channel_name IS '渠道名称';
COMMENT ON COLUMN erp_promotion_channel.channel_type IS '渠道类型 SOCIAL社交/VIDEO视频/BLOG博客/EMAIL邮件/SMS短信/OTHER其他';
COMMENT ON COLUMN erp_promotion_channel.contact_person IS '联系人';
COMMENT ON COLUMN erp_promotion_channel.contact_phone IS '联系电话';
COMMENT ON COLUMN erp_promotion_channel.commission_rate IS '默认佣金比例';
COMMENT ON COLUMN erp_promotion_channel.settle_cycle IS '结算周期';
COMMENT ON TABLE erp_promotion_channel IS '推广渠道表';
CREATE UNIQUE INDEX IF NOT EXISTS idx_pc_code ON erp_promotion_channel(tenant_id, channel_code);

-- 7.2 推广活动
CREATE TABLE IF NOT EXISTS erp_promotion_activity (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    channel_id      BIGINT NOT NULL REFERENCES erp_promotion_channel(id),
    activity_code   VARCHAR(50) NOT NULL,
    activity_name   VARCHAR(200) NOT NULL,
    activity_type   VARCHAR(30) NOT NULL,
    commission_rule_id BIGINT REFERENCES erp_commission_rule(id),

    budget_amount   DECIMAL(20,2) DEFAULT 0,
    cost_amount     DECIMAL(20,2) DEFAULT 0,
    target_amount   DECIMAL(20,2) DEFAULT 0,
    current_amount  DECIMAL(20,2) DEFAULT 0,

    start_time      TIMESTAMP,
    end_time        TIMESTAMP,
    status          VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    remark          VARCHAR(500),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_promotion_activity.activity_code IS '活动编码';
COMMENT ON COLUMN erp_promotion_activity.activity_name IS '活动名称';
COMMENT ON COLUMN erp_promotion_activity.activity_type IS '活动类型';
COMMENT ON COLUMN erp_promotion_activity.budget_amount IS '预算金额';
COMMENT ON COLUMN erp_promotion_activity.cost_amount IS '已花费金额';
COMMENT ON COLUMN erp_promotion_activity.target_amount IS '目标金额';
COMMENT ON COLUMN erp_promotion_activity.current_amount IS '当前完成金额';
COMMENT ON COLUMN erp_promotion_activity.status IS '状态 DRAFT/PUBLISHED/RUNNING/ENDED';
COMMENT ON TABLE erp_promotion_activity IS '推广活动表';
CREATE INDEX IF NOT EXISTS idx_pa_channel ON erp_promotion_activity(channel_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_pa_code ON erp_promotion_activity(tenant_id, activity_code);

-- 7.3 推广记录
CREATE TABLE IF NOT EXISTS erp_promotion_log (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    activity_id     BIGINT NOT NULL REFERENCES erp_promotion_activity(id),
    channel_id      BIGINT NOT NULL REFERENCES erp_promotion_channel(id),
    promo_code      VARCHAR(100),
    visitor_id      BIGINT,
    visitor_ip      VARCHAR(50),
    user_agent      VARCHAR(500),
    referrer_url    VARCHAR(500),
    visit_time      TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    order_id        BIGINT,
    order_amount    DECIMAL(20,2) DEFAULT 0,
    commission_amount DECIMAL(20,2) DEFAULT 0,
    status          VARCHAR(20) DEFAULT 'PENDING',
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_promotion_log.promo_code IS '推广码';
COMMENT ON COLUMN erp_promotion_log.visitor_id IS '访客(partner_id)';
COMMENT ON COLUMN erp_promotion_log.visitor_ip IS '访客IP';
COMMENT ON COLUMN erp_promotion_log.user_agent IS '用户代理';
COMMENT ON COLUMN erp_promotion_log.referrer_url IS '来源URL';
COMMENT ON COLUMN erp_promotion_log.order_id IS '关联订单';
COMMENT ON COLUMN erp_promotion_log.order_amount IS '订单金额';
COMMENT ON COLUMN erp_promotion_log.commission_amount IS '佣金金额';
COMMENT ON COLUMN erp_promotion_log.status IS '状态 CLICK点击/VISIT访问/ORDER下单/SETTLEMENT已结算';
COMMENT ON TABLE erp_promotion_log IS '推广记录表';
CREATE INDEX IF NOT EXISTS idx_pl_activity ON erp_promotion_log(activity_id);
CREATE INDEX IF NOT EXISTS idx_pl_channel ON erp_promotion_log(channel_id);
CREATE INDEX IF NOT EXISTS idx_pl_order ON erp_promotion_log(order_id);
CREATE INDEX IF NOT EXISTS idx_pl_time ON erp_promotion_log(visit_time);

-- 7.4 推广结算记录
CREATE TABLE IF NOT EXISTS erp_promotion_settlement (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL DEFAULT 0,
    channel_id          BIGINT NOT NULL REFERENCES erp_promotion_channel(id),
    activity_id         BIGINT REFERENCES erp_promotion_activity(id),
    settle_no           VARCHAR(50) NOT NULL,
    settle_cycle_start  DATE NOT NULL,
    settle_cycle_end    DATE NOT NULL,
    total_orders        INTEGER DEFAULT 0,
    total_amount        DECIMAL(20,2) DEFAULT 0,
    total_commission    DECIMAL(20,2) DEFAULT 0,
    actual_pay_amount   DECIMAL(20,2) DEFAULT 0,
    settle_status       VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    approve_by          BIGINT,
    approve_time        TIMESTAMP,
    pay_time            TIMESTAMP,
    remark              VARCHAR(500),
    deleted             INTEGER NOT NULL DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_promotion_settlement.settle_no IS '结算单号';
COMMENT ON COLUMN erp_promotion_settlement.settle_cycle_start IS '结算周期开始';
COMMENT ON COLUMN erp_promotion_settlement.settle_cycle_end IS '结算周期结束';
COMMENT ON COLUMN erp_promotion_settlement.total_orders IS '订单数';
COMMENT ON COLUMN erp_promotion_settlement.total_amount IS '总金额';
COMMENT ON COLUMN erp_promotion_settlement.total_commission IS '总佣金';
COMMENT ON COLUMN erp_promotion_settlement.actual_pay_amount IS '实付金额';
COMMENT ON COLUMN erp_promotion_settlement.settle_status IS '状态 PENDING待结算/APPROVED已审核/PAID已付款/CANCEL已取消';
COMMENT ON COLUMN erp_promotion_settlement.approve_by IS '审核人';
COMMENT ON COLUMN erp_promotion_settlement.approve_time IS '审核时间';
COMMENT ON COLUMN erp_promotion_settlement.pay_time IS '付款时间';
COMMENT ON TABLE erp_promotion_settlement IS '推广结算记录表';
CREATE INDEX IF NOT EXISTS idx_ps_channel ON erp_promotion_settlement(channel_id);
CREATE INDEX IF NOT EXISTS idx_ps_status ON erp_promotion_settlement(settle_status);
CREATE UNIQUE INDEX IF NOT EXISTS idx_ps_no ON erp_promotion_settlement(settle_no);

-- ════════════════════════════════════════════════════
-- 八、用户余额/资金管理
-- ════════════════════════════════════════════════════

-- 8.1 用户余额表
CREATE TABLE IF NOT EXISTS erp_user_balance (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    partner_id      BIGINT NOT NULL UNIQUE REFERENCES erp_partner(id),
    total_balance   DECIMAL(20,2) NOT NULL DEFAULT 0,
    available_balance DECIMAL(20,2) NOT NULL DEFAULT 0,
    frozen_balance  DECIMAL(20,2) NOT NULL DEFAULT 0,
    total_recharged DECIMAL(20,2) DEFAULT 0,
    total_withdrawn DECIMAL(20,2) DEFAULT 0,
    total_earned    DECIMAL(20,2) DEFAULT 0,
    total_spent     DECIMAL(20,2) DEFAULT 0,
    version         INTEGER NOT NULL DEFAULT 0,
    status          VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_user_balance.partner_id IS '往来单位ID';
COMMENT ON COLUMN erp_user_balance.total_balance IS '总余额';
COMMENT ON COLUMN erp_user_balance.available_balance IS '可用余额';
COMMENT ON COLUMN erp_user_balance.frozen_balance IS '冻结余额';
COMMENT ON COLUMN erp_user_balance.total_recharged IS '累计充值';
COMMENT ON COLUMN erp_user_balance.total_withdrawn IS '累计提现';
COMMENT ON COLUMN erp_user_balance.total_earned IS '累计收入(佣金等)';
COMMENT ON COLUMN erp_user_balance.total_spent IS '累计消费';
COMMENT ON COLUMN erp_user_balance.version IS '乐观锁版本号';
COMMENT ON COLUMN erp_user_balance.status IS '状态 ACTIVE/FROZEN/CLOSED';
COMMENT ON TABLE erp_user_balance IS '用户余额表';
CREATE INDEX IF NOT EXISTS idx_ub_partner ON erp_user_balance(partner_id);

-- 8.2 余额流水表
CREATE TABLE IF NOT EXISTS erp_balance_log (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    partner_id      BIGINT NOT NULL REFERENCES erp_partner(id),
    balance_id      BIGINT NOT NULL REFERENCES erp_user_balance(id),
    log_no          VARCHAR(50) NOT NULL,
    change_type     VARCHAR(30) NOT NULL,
    change_amount   DECIMAL(20,2) NOT NULL,
    before_balance  DECIMAL(20,2) NOT NULL,
    after_balance   DECIMAL(20,2) NOT NULL,
    biz_type        VARCHAR(50),
    biz_id          BIGINT,
    remark          VARCHAR(500),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_balance_log.log_no IS '流水号';
COMMENT ON COLUMN erp_balance_log.change_type IS '变动类型 RECHARGE充值/WITHDRAW提现/COMMISSION佣金收入/ORDER_PAY订单支付/ORDER_REFUND退款/ADMIN_ADJUST后台调整/FROZEN冻结/UNFROZEN解冻';
COMMENT ON COLUMN erp_balance_log.change_amount IS '变动金额(正为增加,负为减少)';
COMMENT ON COLUMN erp_balance_log.before_balance IS '变动前余额';
COMMENT ON COLUMN erp_balance_log.after_balance IS '变动后余额';
COMMENT ON COLUMN erp_balance_log.biz_type IS '业务类型';
COMMENT ON COLUMN erp_balance_log.biz_id IS '业务ID';
COMMENT ON COLUMN erp_balance_log.remark IS '备注';
COMMENT ON TABLE erp_balance_log IS '余额流水表';
CREATE INDEX IF NOT EXISTS idx_bl_partner ON erp_balance_log(partner_id);
CREATE INDEX IF NOT EXISTS idx_bl_balance ON erp_balance_log(balance_id);
CREATE INDEX IF NOT EXISTS idx_bl_type ON erp_balance_log(change_type);
CREATE INDEX IF NOT EXISTS idx_bl_time ON erp_balance_log(create_time);
CREATE UNIQUE INDEX IF NOT EXISTS idx_bl_no ON erp_balance_log(log_no);

-- 8.3 提现申请表
CREATE TABLE IF NOT EXISTS erp_withdraw_request (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    partner_id      BIGINT NOT NULL REFERENCES erp_partner(id),
    withdraw_no     VARCHAR(50) NOT NULL,
    amount          DECIMAL(20,2) NOT NULL,
    fee             DECIMAL(20,2) DEFAULT 0,
    actual_amount   DECIMAL(20,2) NOT NULL,
    bank_account_id BIGINT REFERENCES erp_partner_bank_account(id),
    account_name    VARCHAR(200),
    bank_name       VARCHAR(200),
    account_no      VARCHAR(100),
    request_reason  VARCHAR(500),
    status          VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    approve_by      BIGINT,
    approve_time    TIMESTAMP,
    approve_remark  VARCHAR(500),
    pay_time        TIMESTAMP,
    remark          VARCHAR(500),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_withdraw_request.withdraw_no IS '提现单号';
COMMENT ON COLUMN erp_withdraw_request.amount IS '提现金额';
COMMENT ON COLUMN erp_withdraw_request.fee IS '手续费';
COMMENT ON COLUMN erp_withdraw_request.actual_amount IS '到账金额';
COMMENT ON COLUMN erp_withdraw_request.bank_account_id IS '提现到账户';
COMMENT ON COLUMN erp_withdraw_request.account_name IS '开户名';
COMMENT ON COLUMN erp_withdraw_request.bank_name IS '银行';
COMMENT ON COLUMN erp_withdraw_request.account_no IS '账号';
COMMENT ON COLUMN erp_withdraw_request.request_reason IS '提现原因';
COMMENT ON COLUMN erp_withdraw_request.status IS '状态 PENDING待审核/APPROVED已通过/REJECTED已拒绝/PAID已付款';
COMMENT ON COLUMN erp_withdraw_request.approve_by IS '审核人';
COMMENT ON COLUMN erp_withdraw_request.approve_time IS '审核时间';
COMMENT ON COLUMN erp_withdraw_request.approve_remark IS '审核备注';
COMMENT ON COLUMN erp_withdraw_request.pay_time IS '付款时间';
COMMENT ON TABLE erp_withdraw_request IS '提现申请表';
CREATE INDEX IF NOT EXISTS idx_wr_partner ON erp_withdraw_request(partner_id);
CREATE INDEX IF NOT EXISTS idx_wr_status ON erp_withdraw_request(status);
CREATE UNIQUE INDEX IF NOT EXISTS idx_wr_no ON erp_withdraw_request(withdraw_no);

-- 8.4 结算周期配置
CREATE TABLE IF NOT EXISTS erp_settlement_cycle (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    cycle_name      VARCHAR(100) NOT NULL,
    cycle_type      VARCHAR(20) NOT NULL,
    cycle_day       INTEGER NOT NULL,
    auto_settle     INTEGER NOT NULL DEFAULT 0,
    min_amount      DECIMAL(20,2) DEFAULT 0,
    max_amount      DECIMAL(20,2) DEFAULT 0,
    status          INTEGER NOT NULL DEFAULT 1,
    remark          VARCHAR(500),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_settlement_cycle.cycle_name IS '周期名称';
COMMENT ON COLUMN erp_settlement_cycle.cycle_type IS '类型 WEEKLY/MONTHLY/QUARTERLY/YEARLY';
COMMENT ON COLUMN erp_settlement_cycle.cycle_day IS '结算日(周几或几号)';
COMMENT ON COLUMN erp_settlement_cycle.auto_settle IS '是否自动结算';
COMMENT ON COLUMN erp_settlement_cycle.min_amount IS '最低结算金额';
COMMENT ON COLUMN erp_settlement_cycle.max_amount IS '最高结算金额';
COMMENT ON TABLE erp_settlement_cycle IS '结算周期配置表';
