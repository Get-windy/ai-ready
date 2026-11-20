-- 商城买家消息（C 端「消息」Tab 的数据源）。
-- 归属：tenant_id（店铺租户）+ buyer_id（买家 = 登录会话的 shop_user.id）。
-- 查询必须同时按两者过滤，任何一条消息都只属于一个租户下的一位买家，不存在广播语义
-- （SYSTEM 系统通知也按租户+买家各存一份，避免"一条广播改不动已读状态"）。
-- 已读用 integer 0/1（与 mall_address.is_default、mall_cart.checked 同族口径）。
CREATE TABLE IF NOT EXISTS mall_buyer_message (
    id          BIGINT       NOT NULL,
    tenant_id   BIGINT       NOT NULL,
    buyer_id    BIGINT       NOT NULL,
    type        VARCHAR(32)  NOT NULL,
    title       VARCHAR(200) NOT NULL,
    content     TEXT,
    business_id BIGINT,
    business_no VARCHAR(64),
    read_flag   INTEGER      NOT NULL DEFAULT 0,
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     INTEGER      NOT NULL DEFAULT 0,
    CONSTRAINT pk_mall_buyer_message PRIMARY KEY (id)
);

COMMENT ON TABLE mall_buyer_message IS '商城买家消息（ORDER 订单状态 / SYSTEM 系统通知）';
COMMENT ON COLUMN mall_buyer_message.buyer_id IS '买家 ID = shop_user.id（登录会话 ID）';
COMMENT ON COLUMN mall_buyer_message.type IS '消息类型：ORDER / SYSTEM';
COMMENT ON COLUMN mall_buyer_message.business_id IS '关联业务 ID（如订单 ID）';
COMMENT ON COLUMN mall_buyer_message.business_no IS '关联业务单号（如订单号）';
COMMENT ON COLUMN mall_buyer_message.read_flag IS '已读标记：0 未读 / 1 已读';

-- 收件箱查询：按租户+买家取自己的消息，未读过滤与倒序都在该索引上完成
CREATE INDEX IF NOT EXISTS idx_mall_buyer_message_inbox
    ON mall_buyer_message (tenant_id, buyer_id, deleted, created_at DESC);

-- 未读数统计（read_flag = 0）
CREATE INDEX IF NOT EXISTS idx_mall_buyer_message_unread
    ON mall_buyer_message (tenant_id, buyer_id, read_flag, deleted);
