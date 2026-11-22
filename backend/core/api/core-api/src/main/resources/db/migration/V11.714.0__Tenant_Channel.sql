-- 上下游协同管道（通用沟通管道）
-- 设计：docs/reports/身份与主体模型设计-20261121.md §3.9
--
-- 客诉只是消息类型的一种；平台只提供「管道 + 业务关联 + 追溯」，
-- 不预定义上下游的处理流程。
-- 独立成 714：713 已被另一并发会话追加了 service_case 系列表，不覆盖对方内容。
-- =============================================================

CREATE TABLE IF NOT EXISTS tenant_channel (
    id                   BIGINT       NOT NULL,
    tenant_link_id       BIGINT       NOT NULL,
    low_tenant_id        BIGINT       NOT NULL,
    high_tenant_id       BIGINT       NOT NULL,
    status               VARCHAR(16)  NOT NULL DEFAULT 'OPEN',
    last_message_at      TIMESTAMP,
    last_message_preview VARCHAR(300),
    deleted              INTEGER      NOT NULL DEFAULT 0,
    create_time          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_tenant_channel PRIMARY KEY (id)
);

COMMENT ON TABLE tenant_channel IS '上下游协同管道：协议生效后一对租户一条线程';

CREATE UNIQUE INDEX IF NOT EXISTS uk_tenant_channel_link
    ON tenant_channel (tenant_link_id)
    WHERE deleted = 0;

CREATE TABLE IF NOT EXISTS tenant_channel_message (
    id               BIGINT       NOT NULL,
    channel_id       BIGINT       NOT NULL,
    sender_tenant_id BIGINT       NOT NULL,
    sender_user_id   BIGINT,
    sender_name      VARCHAR(100),
    msg_type         VARCHAR(24)  NOT NULL DEFAULT 'TEXT',
    ref_product_id   BIGINT,
    ref_order_no     VARCHAR(64),
    ref_batch_no     VARCHAR(64),
    content          TEXT,
    attachment_url   VARCHAR(500),
    deleted          INTEGER      NOT NULL DEFAULT 0,
    create_time      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_tenant_channel_message PRIMARY KEY (id)
);

COMMENT ON TABLE tenant_channel_message IS '协同管道消息：TEXT / ORDER_ISSUE / QUALITY_ISSUE / CERTIFICATE / SYSTEM';
COMMENT ON COLUMN tenant_channel_message.msg_type IS '消息类型；平台不据此驱动流程，只用于展示与筛选';

CREATE INDEX IF NOT EXISTS idx_tenant_channel_message_thread
    ON tenant_channel_message (channel_id, deleted, id);
