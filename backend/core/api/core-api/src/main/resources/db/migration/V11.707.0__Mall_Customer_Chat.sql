-- 商城客户会话（买家和店铺之间的一条对话线程）。
--
-- 【为什么不是再开一张消息表】：`mall_buyer_message` 是**单向通知**（店铺/系统 → 买家），
-- 没有方向、没有会话、没有发送者。客户咨询需要双向同窗，故新建会话 + 消息两张表；
-- 原通知表保持不动（订单状态/系统通知仍走它）。
--
-- 【AI 与人是同一种参与者】：`sender_type` 只用于审计展示（BUYER/STAFF/AI/SYSTEM），
-- 鉴权与投递规则完全一致 —— STAFF 走 mall:chat:reply，AI 操作员走 integration:reply:send，
-- 两者都落同一条消息流，客户看到的是同一个窗口。
--
-- 【AI 节奏】mall_chat_ai_rule 按租户配置：上班/下班延迟、人工未回复等待、下班提示语。
-- =============================================================

CREATE TABLE IF NOT EXISTS mall_chat_conversation (
    id                   BIGINT       NOT NULL,
    tenant_id            BIGINT       NOT NULL,
    buyer_id             BIGINT       NOT NULL,
    party_id             BIGINT,
    buyer_name           VARCHAR(200),
    status               VARCHAR(16)  NOT NULL DEFAULT 'OPEN',
    assigned_user_id     BIGINT,
    last_message_at      TIMESTAMP,
    last_message_preview VARCHAR(300),
    buyer_unread         INTEGER      NOT NULL DEFAULT 0,
    staff_unread         INTEGER      NOT NULL DEFAULT 0,
    created_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_mall_chat_conversation PRIMARY KEY (id)
);

COMMENT ON TABLE mall_chat_conversation IS '商城客户会话：一个买家在一家店一条会话（MVP 不做多线程）';
COMMENT ON COLUMN mall_chat_conversation.buyer_id IS '买家 = shop_user.id（登录会话 ID）';
COMMENT ON COLUMN mall_chat_conversation.party_id IS 'ERP 客户 = biz_party.id';
COMMENT ON COLUMN mall_chat_conversation.assigned_user_id IS '当前接手的人工客服 = sys_user.id；AI 不占这个字段';
COMMENT ON COLUMN mall_chat_conversation.buyer_unread IS '买家未读数（店铺/AI 发出的消息）';
COMMENT ON COLUMN mall_chat_conversation.staff_unread IS '客服未读数（买家发来的消息）';

CREATE UNIQUE INDEX IF NOT EXISTS uk_mall_chat_conversation_buyer
    ON mall_chat_conversation (tenant_id, buyer_id);
CREATE INDEX IF NOT EXISTS idx_mall_chat_conversation_recent
    ON mall_chat_conversation (tenant_id, last_message_at DESC);

CREATE TABLE IF NOT EXISTS mall_chat_message (
    id              BIGINT       NOT NULL,
    tenant_id       BIGINT       NOT NULL,
    conversation_id BIGINT       NOT NULL,
    buyer_id        BIGINT       NOT NULL,
    direction       VARCHAR(8)   NOT NULL,
    sender_type     VARCHAR(16)  NOT NULL,
    sender_id       BIGINT,
    sender_name     VARCHAR(100),
    content         TEXT         NOT NULL,
    client_msg_id   VARCHAR(64),
    read_flag       INTEGER      NOT NULL DEFAULT 0,
    created_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_mall_chat_message PRIMARY KEY (id)
);

COMMENT ON TABLE mall_chat_message IS '商城客户会话消息；IN=买家→店铺，OUT=店铺→买家';
COMMENT ON COLUMN mall_chat_message.direction IS 'IN 买家发来 / OUT 店铺发出';
COMMENT ON COLUMN mall_chat_message.sender_type IS 'BUYER / STAFF / AI / SYSTEM（仅审计与展示，权限与投递同口径）';
COMMENT ON COLUMN mall_chat_message.client_msg_id IS '买家端幂等键：同一 client_msg_id 只入一条';
COMMENT ON COLUMN mall_chat_message.read_flag IS '接收方已读：OUT 看买家、IN 看客服';

CREATE UNIQUE INDEX IF NOT EXISTS uk_mall_chat_message_client
    ON mall_chat_message (tenant_id, conversation_id, client_msg_id)
    WHERE client_msg_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_mall_chat_message_thread
    ON mall_chat_message (tenant_id, conversation_id, id);

CREATE TABLE IF NOT EXISTS mall_chat_ai_rule (
    id                   BIGINT       NOT NULL,
    tenant_id            BIGINT       NOT NULL,
    enabled              BOOLEAN      NOT NULL DEFAULT TRUE,
    work_start           VARCHAR(5)   NOT NULL DEFAULT '09:00',
    work_end             VARCHAR(5)   NOT NULL DEFAULT '18:00',
    work_delay_seconds   INTEGER      NOT NULL DEFAULT 20,
    off_delay_seconds    INTEGER      NOT NULL DEFAULT 3600,
    human_wait_seconds   INTEGER      NOT NULL DEFAULT 300,
    off_hours_notice     VARCHAR(300),
    created_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_mall_chat_ai_rule PRIMARY KEY (id)
);

COMMENT ON TABLE mall_chat_ai_rule IS 'AI 同事的应答节奏（按租户）：上班/下班延迟、人工等待、下班提示语';
COMMENT ON COLUMN mall_chat_ai_rule.work_delay_seconds IS '上班时间：买家消息后多少秒交给 AI 处理';
COMMENT ON COLUMN mall_chat_ai_rule.off_delay_seconds IS '下班时间：买家消息后多少秒交给 AI 处理';
COMMENT ON COLUMN mall_chat_ai_rule.human_wait_seconds IS '人工同事刚回复过时，AI 至少等待这么久再接手（不抢话）';
COMMENT ON COLUMN mall_chat_ai_rule.off_hours_notice IS '下班时段自动提示语（SYSTEM 消息）；为空则不发';

CREATE UNIQUE INDEX IF NOT EXISTS uk_mall_chat_ai_rule_tenant
    ON mall_chat_ai_rule (tenant_id);

-- 委托可领取时间：AI 参与者在「上班/下班/人工刚回复」三种情形下节奏不同
ALTER TABLE ai_handoff ADD COLUMN IF NOT EXISTS available_at TIMESTAMP;
COMMENT ON COLUMN ai_handoff.available_at IS '早于该时间不投递给拉取方（AI 应答节奏）；为空表示立即可领';
CREATE INDEX IF NOT EXISTS idx_ai_handoff_available
    ON ai_handoff (tenant_id, available_at)
    WHERE status IN ('PENDING', 'PROCESSING');

-- =============================================================
-- 权限码（新增码标准流程：先种子 → 再关联角色 → 最后才加注解）
-- id 段实测空闲：91587~91589
-- =============================================================

INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status)
VALUES
 (91587, 1, 0, 0, now(), now(), '客户会话查看', 'mall:chat:list',  3, NULL, NULL, 1057, 1, 0),
 (91588, 1, 0, 0, now(), now(), '客户会话回复', 'mall:chat:reply', 3, NULL, NULL, 1058, 1, 0),
 (91589, 1, 0, 0, now(), now(), 'AI 应答规则', 'mall:chat:rule',  3, NULL, NULL, 1059, 1, 0)
ON CONFLICT (id) DO NOTHING;

UPDATE sys_permission SET module_code = 'mall'
WHERE permission_code IN ('mall:chat:list', 'mall:chat:reply', 'mall:chat:rule')
  AND (module_code IS NULL OR module_code = '');

WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           p.id AS permission_id,
           row_number() OVER (ORDER BY r.id, p.id) AS rn
    FROM sys_role r
    JOIN sys_permission p
      ON p.permission_code IN ('mall:chat:list', 'mall:chat:reply', 'mall:chat:rule')
     AND p.deleted = 0
     AND p.status = 0
    WHERE r.deleted = 0
      AND r.role_code IN ('SUPER_ADMIN', 'TENANT_ADMIN', 'TENANT_MANAGER', 'SYSTEM_ADMIN', 'SALES_REP', 'ORDER_TAKER')
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;
