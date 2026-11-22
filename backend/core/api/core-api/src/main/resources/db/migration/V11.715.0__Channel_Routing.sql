-- 双向协作管道：下行业务（区域授权 / 订单路由）与管控（串货告警）
-- 设计：docs/reports/身份与主体模型设计-20261121.md §3.10
--
-- 原则：
--   1. 路由与授权都要求双方 tenant_link 已同意，且对应能力开关为真；
--   2. 路由不改变订单归属：源订单留在厂家账本，经销商履约是另一条业务事实；
--   3. 串货只告警留证，不自动处罚。
-- =============================================================

ALTER TABLE tenant_link ADD COLUMN IF NOT EXISTS share_route     BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tenant_link ADD COLUMN IF NOT EXISTS share_diversion BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN tenant_link.share_route IS '允许下行业务：订单分发/授权目录';
COMMENT ON COLUMN tenant_link.share_diversion IS '允许串货识别与告警（只留证，不自动处罚）';

CREATE TABLE IF NOT EXISTS channel_territory (
    id           BIGINT       NOT NULL,
    tenant_id    BIGINT       NOT NULL,
    code         VARCHAR(32)  NOT NULL,
    name         VARCHAR(100) NOT NULL,
    parent_id    BIGINT,
    region_names VARCHAR(300),
    status       INTEGER      NOT NULL DEFAULT 0,
    deleted      INTEGER      NOT NULL DEFAULT 0,
    create_time  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_channel_territory PRIMARY KEY (id)
);

COMMENT ON TABLE channel_territory IS '厂家的区域定义（如华北/北京/海淀），授权与串货判定都以它为准';

CREATE UNIQUE INDEX IF NOT EXISTS uk_channel_territory_code
    ON channel_territory (tenant_id, code)
    WHERE deleted = 0;

CREATE TABLE IF NOT EXISTS channel_product_authorization (
    id                BIGINT       NOT NULL,
    tenant_id         BIGINT       NOT NULL,
    dealer_tenant_id  BIGINT       NOT NULL,
    product_id        BIGINT       NOT NULL,
    territory_id      BIGINT,
    territory_code    VARCHAR(32),
    price_policy      VARCHAR(200),
    effective_from    DATE,
    effective_to      DATE,
    status            INTEGER      NOT NULL DEFAULT 0,
    deleted           INTEGER      NOT NULL DEFAULT 0,
    create_time       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_channel_product_authorization PRIMARY KEY (id)
);

COMMENT ON TABLE channel_product_authorization IS '厂家 → 经销商 的商品/区域授权；路由与串货判定的唯一依据';

CREATE INDEX IF NOT EXISTS idx_channel_auth_lookup
    ON channel_product_authorization (tenant_id, dealer_tenant_id, product_id, deleted);

CREATE TABLE IF NOT EXISTS order_route (
    id                BIGINT       NOT NULL,
    source_tenant_id  BIGINT       NOT NULL,
    dealer_tenant_id  BIGINT       NOT NULL,
    source_order_no   VARCHAR(64),
    customer_name     VARCHAR(200),
    customer_phone    VARCHAR(32),
    product_id        BIGINT,
    quantity          NUMERIC(18,4),
    amount            NUMERIC(18,2),
    ship_to_region    VARCHAR(200),
    territory_code    VARCHAR(32),
    status            VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    reason            VARCHAR(300),
    created_by        BIGINT,
    accepted_at       TIMESTAMP,
    delivered_at      TIMESTAMP,
    deleted           INTEGER      NOT NULL DEFAULT 0,
    create_time       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_order_route PRIMARY KEY (id)
);

COMMENT ON TABLE order_route IS '厂家把订单路由给区域经销商：PENDING/ACCEPTED/REJECTED/DELIVERED';
COMMENT ON COLUMN order_route.source_order_no IS '源租户账本里的订单号；路由不复制订单所有权';

CREATE INDEX IF NOT EXISTS idx_order_route_dealer
    ON order_route (dealer_tenant_id, deleted, create_time DESC);
CREATE INDEX IF NOT EXISTS idx_order_route_source
    ON order_route (source_tenant_id, deleted, create_time DESC);

CREATE TABLE IF NOT EXISTS diversion_alert (
    id                    BIGINT       NOT NULL,
    seller_tenant_id      BIGINT       NOT NULL,
    reporter_tenant_id    BIGINT       NOT NULL,
    product_id            BIGINT,
    order_no              VARCHAR(64),
    ship_to_region        VARCHAR(200),
    expected_territory    VARCHAR(32),
    authorized_territory  VARCHAR(32),
    evidence              TEXT,
    status                VARCHAR(16)  NOT NULL DEFAULT 'OPEN',
    handled_by            BIGINT,
    handled_at            TIMESTAMP,
    deleted               INTEGER      NOT NULL DEFAULT 0,
    create_time           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_diversion_alert PRIMARY KEY (id)
);

COMMENT ON TABLE diversion_alert IS '串货告警：只留证，处罚是商业政策，不由平台自动执行';

CREATE INDEX IF NOT EXISTS idx_diversion_alert_reporter
    ON diversion_alert (reporter_tenant_id, deleted, create_time DESC);
