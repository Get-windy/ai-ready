-- AI-Ready × we-x 协作契约：链路 B2（委托队列）与链路 C（回信投递）
-- 契约：i:\we-x\docs\ai-ready-collaboration-contract.md（2026-11-20 草案）
--
-- 【归属】全部按 tenant_id 隔离；委托状态由 AI-Ready 唯一维护
--   （PENDING 待处理 / PROCESSING 处理中 / REPLIED 已回复 / CLOSED 已关闭）。
--   拉取方只持有租约，不回写第二套状态机。
--
-- 【幂等】
--   · 委托：同一 message_id 只入一条（uk_ai_handoff_message）
--   · 回信：同一 wex_reply_id 只发一次（uk_ai_reply_delivery），重复提交返回原发送结果
--
-- 【租约】ack 后 lease_expires_at 之前只属于领取者；超时自动可被重新领取。
-- =============================================================

CREATE TABLE IF NOT EXISTS ai_handoff (
    id                BIGINT       NOT NULL,
    tenant_id         BIGINT       NOT NULL,
    handoff_no        VARCHAR(64)  NOT NULL,
    conversation_id   VARCHAR(64)  NOT NULL,
    message_id        VARCHAR(128) NOT NULL,
    buyer_id          BIGINT       NOT NULL,
    customer_id       BIGINT,
    customer_name     VARCHAR(200),
    content           TEXT         NOT NULL,
    priority          VARCHAR(16)  NOT NULL DEFAULT 'normal',
    related_order_no  VARCHAR(64),
    deadline_at       TIMESTAMP,
    status            VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    lease_owner       BIGINT,
    lease_expires_at  TIMESTAMP,
    result_note       TEXT,
    created_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_ai_handoff PRIMARY KEY (id)
);

COMMENT ON TABLE ai_handoff IS '客户询问委托队列（AI-Ready → we-x，B2 拉取）；状态唯一权威在 AI-Ready';
COMMENT ON COLUMN ai_handoff.handoff_no IS '委托单号，回信时原样带回';
COMMENT ON COLUMN ai_handoff.conversation_id IS 'AI-Ready 侧会话 ID；回信必须匹配';
COMMENT ON COLUMN ai_handoff.message_id IS '客户消息幂等键：同一消息不得重复投递';
COMMENT ON COLUMN ai_handoff.buyer_id IS '商城买家 = shop_user.id（回信投递对象）';
COMMENT ON COLUMN ai_handoff.customer_id IS 'ERP 客户 = biz_party.id（shop_user.party_id）';
COMMENT ON COLUMN ai_handoff.lease_owner IS '当前租约持有者 = sys_user.id；超时后可被他人领取';
COMMENT ON COLUMN ai_handoff.status IS 'PENDING / PROCESSING / REPLIED / CLOSED';

CREATE UNIQUE INDEX IF NOT EXISTS uk_ai_handoff_no
    ON ai_handoff (tenant_id, handoff_no);
CREATE UNIQUE INDEX IF NOT EXISTS uk_ai_handoff_message
    ON ai_handoff (tenant_id, message_id);
-- 拉取热路径：只扫可领取的行（待处理 + 租约已过期的处理中）
CREATE INDEX IF NOT EXISTS idx_ai_handoff_claimable
    ON ai_handoff (tenant_id, created_at)
    WHERE status IN ('PENDING', 'PROCESSING');

CREATE TABLE IF NOT EXISTS ai_reply_delivery (
    id               BIGINT       NOT NULL,
    tenant_id        BIGINT       NOT NULL,
    wex_reply_id     VARCHAR(128) NOT NULL,
    handoff_no       VARCHAR(64),
    conversation_id  VARCHAR(64)  NOT NULL,
    customer_id      BIGINT,
    buyer_id         BIGINT       NOT NULL,
    content          TEXT         NOT NULL,
    decided_by       VARCHAR(128),
    message_id       VARCHAR(64),
    status           VARCHAR(16)  NOT NULL DEFAULT 'SENT',
    created_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    sent_at          TIMESTAMP,
    CONSTRAINT pk_ai_reply_delivery PRIMARY KEY (id)
);

COMMENT ON TABLE ai_reply_delivery IS 'we-x 回信投递记录（链路 C）；wex_reply_id 为幂等键';
COMMENT ON COLUMN ai_reply_delivery.message_id IS '投递后的商城消息 ID（mall_buyer_message.id）';
COMMENT ON COLUMN ai_reply_delivery.decided_by IS '人工确认人，用于审计追溯';

CREATE UNIQUE INDEX IF NOT EXISTS uk_ai_reply_delivery
    ON ai_reply_delivery (tenant_id, wex_reply_id);

-- 回信落在买家「消息」Tab，新增类型；原注释只列了 ORDER / SYSTEM
COMMENT ON COLUMN mall_buyer_message.type IS '消息类型：ORDER / SYSTEM / CONSULT_REPLY（客服回复）';

-- =============================================================
-- 权限码（新增码标准流程：先种子 → 再关联角色 → 最后才加注解）
-- id 段实测空闲：91584~91586（91583 为 V11.671.0 已用最大值）
-- =============================================================

INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status)
VALUES
 (91584, 1, 0, 0, now(), now(), '委托队列查询', 'integration:handoff:list', 3, NULL, NULL, 1054, 1, 0),
 (91585, 1, 0, 0, now(), now(), '委托领取',     'integration:handoff:ack',  3, NULL, NULL, 1055, 1, 0),
 (91586, 1, 0, 0, now(), now(), '对客回复发送', 'integration:reply:send',   3, NULL, NULL, 1056, 1, 0)
ON CONFLICT (id) DO NOTHING;

UPDATE sys_permission SET module_code = 'settings'
WHERE permission_code IN ('integration:handoff:list', 'integration:handoff:ack', 'integration:reply:send')
  AND (module_code IS NULL OR module_code = '');

-- 关联管理类角色：委托与对客发送属于敏感写操作，只给管理角色；
-- 业务员角色不自动授权（需要由租户管理员按需分配）。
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
      ON p.permission_code IN ('integration:handoff:list', 'integration:handoff:ack', 'integration:reply:send')
     AND p.deleted = 0
     AND p.status = 0
    WHERE r.deleted = 0
      AND r.role_code IN ('SUPER_ADMIN', 'TENANT_ADMIN', 'TENANT_MANAGER', 'SYSTEM_ADMIN')
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;
