-- 商城线下付款 / 账期确认闭环（B2B）
--
-- 背景：商城在线渠道（微信/支付宝）尚无商户凭据，MallPaymentController 只保留了
-- 验签回调框架。为让企业客户能真实完成付款，这里落一张「线下付款单」：
--   买家发起付款意向 → PENDING（等待财务确认）
--   财务/管理员核对到账后确认 → CONFIRMED，同时订单 payment_status=2、status=1（待审批）
--
-- 口径说明：
--   · 没有后端确认前，订单绝不能显示成已支付；本表 CONFIRMED 是唯一可信来源。
--   · channel 目前固定 OFFLINE；将来接在线渠道时新增渠道值，不要复用本表的 PENDING 语义。
--   · 金额在创建时取 erp_sale_order.total_amount 快照，确认时再次比对，防止改价/错单。

CREATE TABLE IF NOT EXISTS mall_payment_record (
    id           BIGINT PRIMARY KEY,
    tenant_id    BIGINT        NOT NULL,
    order_id     BIGINT        NOT NULL,
    order_no     VARCHAR(64),
    amount       NUMERIC(18, 2) NOT NULL,
    channel      VARCHAR(20)   NOT NULL DEFAULT 'OFFLINE',
    status       VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    remark       VARCHAR(500),
    created_by   BIGINT,
    created_at   TIMESTAMP     NOT NULL DEFAULT now(),
    confirmed_by BIGINT,
    confirmed_at TIMESTAMP,
    deleted      INTEGER       NOT NULL DEFAULT 0,
    CONSTRAINT ck_mall_payment_record_status
        CHECK (status IN ('PENDING', 'CONFIRMED', 'CANCELLED')),
    CONSTRAINT ck_mall_payment_record_amount CHECK (amount >= 0)
);

COMMENT ON TABLE mall_payment_record IS '商城线下付款单（买家发起 → 财务确认收款）';
COMMENT ON COLUMN mall_payment_record.channel IS '支付渠道；当前仅 OFFLINE（线下转账/业务员代收）';
COMMENT ON COLUMN mall_payment_record.status IS 'PENDING 待财务确认 / CONFIRMED 已确认收款 / CANCELLED 已取消';
COMMENT ON COLUMN mall_payment_record.amount IS '创建时的订单总额快照；确认时与订单金额再次比对';
COMMENT ON COLUMN mall_payment_record.confirmed_by IS '确认收款的财务/管理员用户ID';

CREATE INDEX IF NOT EXISTS idx_mall_payment_record_order
    ON mall_payment_record (tenant_id, order_id, created_at DESC);

-- 同一订单同一时刻只允许一张待确认付款单：并发重复点击「去支付」不会生成两张。
-- 已完成/已取消的旧单不占键，故不阻碍后续重新发起。
CREATE UNIQUE INDEX IF NOT EXISTS uk_mall_payment_record_pending_order
    ON mall_payment_record (tenant_id, order_id)
    WHERE status = 'PENDING' AND deleted = 0;
