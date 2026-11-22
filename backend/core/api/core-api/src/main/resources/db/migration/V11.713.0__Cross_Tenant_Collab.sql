-- 精细化跨租户共享 + 供应链协同
-- 设计：docs/reports/身份与主体模型设计-20261121.md §3.9
--
-- 新增共享开关：商品信息 / 检测报告 / 协同管道
-- 订单范围：起始日期 + 状态白名单（"只能同步哪些订单"）
-- 检测报告随货通行：按商品（可选批次）登记，合作伙伴在共享范围内可读
--
-- 【协同管道】客诉只是一个例子。上下游之间需要一条**通用沟通管道**：
--   消息可以带业务关联（商品/订单/批次/报告），但平台不预定义业务流程 ——
--   管道只负责「双方同意后可对话、可带附件、可追溯」，具体怎么处理由双方自己决定。
-- =============================================================

ALTER TABLE tenant_link ADD COLUMN IF NOT EXISTS share_products     BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tenant_link ADD COLUMN IF NOT EXISTS share_certificates BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tenant_link ADD COLUMN IF NOT EXISTS share_channel      BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tenant_link ADD COLUMN IF NOT EXISTS order_since        DATE;
ALTER TABLE tenant_link ADD COLUMN IF NOT EXISTS order_statuses     VARCHAR(100);

COMMENT ON COLUMN tenant_link.order_since IS '只共享该日期（含）之后的订单；为空表示不限';
COMMENT ON COLUMN tenant_link.order_statuses IS '只共享这些状态（逗号分隔的数字状态码）；为空表示不限';

CREATE TABLE IF NOT EXISTS product_certificate (
    id            BIGINT       NOT NULL,
    tenant_id     BIGINT       NOT NULL,
    product_id    BIGINT       NOT NULL,
    batch_no      VARCHAR(64),
    cert_type     VARCHAR(32)  NOT NULL DEFAULT 'INSPECTION',
    title         VARCHAR(200) NOT NULL,
    issuer        VARCHAR(200),
    file_url      VARCHAR(500) NOT NULL,
    issue_date    DATE,
    expiry_date   DATE,
    share_to_partners BOOLEAN  NOT NULL DEFAULT TRUE,
    deleted       INTEGER      NOT NULL DEFAULT 0,
    create_time   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_product_certificate PRIMARY KEY (id)
);

COMMENT ON TABLE product_certificate IS '商品检测报告/资质（随货通行）；拥有方可共享给合作伙伴';
COMMENT ON COLUMN product_certificate.batch_no IS '批次号；为空表示该商品通用';

CREATE INDEX IF NOT EXISTS idx_product_certificate_product
    ON product_certificate (tenant_id, product_id, deleted);

-- 客户服务协同案件：把一个客户问题沿供应链聚合到同一条线程。
--
-- 场景：客户 F → 经销商 A → 分销 B → 厂家 C。
-- F 的问题在 A 这里发起为一条 case；A 可邀请 B，B 可邀请 C（每一跳都要求双方已有
-- tenant_link.share_channel 同意）。参与者看到的是**同一个案件线程**，
-- 而不是各段各开一张工单 —— 让上游能据此改进产品、下游能拿到生产端支持。
--
-- 平台只提供「聚合 + 管道 + 追溯」，不预定义处理流程（客诉只是 msg_type 的一种）。
CREATE TABLE IF NOT EXISTS service_case (
    id                 BIGINT       NOT NULL,
    title              VARCHAR(200) NOT NULL,
    status             VARCHAR(16)  NOT NULL DEFAULT 'OPEN',
    product_id         BIGINT,
    order_no           VARCHAR(64),
    batch_no           VARCHAR(64),
    customer_name      VARCHAR(200),
    customer_phone     VARCHAR(32),
    created_by_tenant  BIGINT       NOT NULL,
    created_by_user    BIGINT,
    deleted            INTEGER      NOT NULL DEFAULT 0,
    create_time        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_service_case PRIMARY KEY (id)
);

COMMENT ON TABLE service_case IS '客户服务协同案件：跨租户聚合同一客户问题';
COMMENT ON COLUMN service_case.status IS 'OPEN / PROCESSING / CLOSED';
COMMENT ON COLUMN service_case.customer_phone IS '客户联系方式（展示用，建议脱敏后再给非发起方）';

CREATE INDEX IF NOT EXISTS idx_service_case_creator
    ON service_case (created_by_tenant, deleted, create_time DESC);

CREATE TABLE IF NOT EXISTS service_case_participant (
    id                 BIGINT      NOT NULL,
    case_id            BIGINT      NOT NULL,
    tenant_id          BIGINT      NOT NULL,
    role               VARCHAR(24) NOT NULL DEFAULT 'PARTNER',
    invited_by_tenant  BIGINT,
    joined_at          TIMESTAMP,
    deleted            INTEGER     NOT NULL DEFAULT 0,
    CONSTRAINT pk_service_case_participant PRIMARY KEY (id)
);

COMMENT ON TABLE service_case_participant IS '案件参与方：OWNER / DEALER / DISTRIBUTOR / MANUFACTURER / SUPPLIER';
COMMENT ON COLUMN service_case_participant.invited_by_tenant IS '谁把这一方拉进案件的（用于追溯链路）';

CREATE UNIQUE INDEX IF NOT EXISTS uk_service_case_participant
    ON service_case_participant (case_id, tenant_id)
    WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_service_case_participant_tenant
    ON service_case_participant (tenant_id, deleted);

CREATE TABLE IF NOT EXISTS service_case_message (
    id                BIGINT       NOT NULL,
    case_id           BIGINT       NOT NULL,
    sender_tenant_id  BIGINT       NOT NULL,
    sender_user_id    BIGINT,
    sender_name       VARCHAR(100),
    msg_type          VARCHAR(24)  NOT NULL DEFAULT 'TEXT',
    content           TEXT,
    attachment_url    VARCHAR(500),
    deleted           INTEGER      NOT NULL DEFAULT 0,
    create_time       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_service_case_message PRIMARY KEY (id)
);

COMMENT ON TABLE service_case_message IS '案件线程消息：TEXT / ORDER_ISSUE / QUALITY_ISSUE / CERTIFICATE / SYSTEM';
COMMENT ON COLUMN service_case_message.msg_type IS '消息类型；平台不据此驱动流程，只用于展示与筛选';

CREATE INDEX IF NOT EXISTS idx_service_case_message_thread
    ON service_case_message (case_id, deleted, id);
