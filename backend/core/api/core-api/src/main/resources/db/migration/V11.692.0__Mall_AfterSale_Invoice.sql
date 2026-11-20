-- 商城买家「售后申请」与「发票申请」最小闭环。
--
-- 范围（刻意收窄，不伪造能力）：
--   · 只保存买家提交的申请本身，状态默认 PENDING；
--   · 不生成退货物流单/取件单，不对接承运商；
--   · 不调用税控系统、不生成/下载发票文件，只登记开票申请要素；
--   · 状态推进由后续后台处理流程负责（本批不提供状态更新接口），
--     因此 status 列存在但只有提交时的初始值。
--
-- 归属：tenant_id 为会话租户；buyer_id 为提交申请的商城买家（shop_user.id）；
--      order_id/order_no 指向 erp_sale_order 中的商城订单。

CREATE TABLE IF NOT EXISTS mall_after_sale (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT        NOT NULL,
    order_id    BIGINT        NOT NULL,
    order_no    VARCHAR(64),
    buyer_id    BIGINT        NOT NULL,
    type        VARCHAR(20)   NOT NULL,
    reason      VARCHAR(200)  NOT NULL,
    description VARCHAR(1000),
    status      VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    created_at  TIMESTAMP     NOT NULL DEFAULT now(),
    updated_at  TIMESTAMP     NOT NULL DEFAULT now(),
    deleted     INTEGER       NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_mall_after_sale_buyer
    ON mall_after_sale (tenant_id, buyer_id, deleted, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_mall_after_sale_order
    ON mall_after_sale (order_id);

COMMENT ON TABLE mall_after_sale IS '商城售后申请（退货/换货；不含物流取件）';
COMMENT ON COLUMN mall_after_sale.type IS '售后类型：RETURN=退货，EXCHANGE=换货';
COMMENT ON COLUMN mall_after_sale.status IS '处理状态：PENDING=待处理，PROCESSING=处理中，COMPLETED=已完成，REJECTED=已驳回';
COMMENT ON COLUMN mall_after_sale.buyer_id IS '提交申请的商城买家（shop_user.id）';

CREATE TABLE IF NOT EXISTS mall_invoice_request (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT        NOT NULL,
    order_id      BIGINT        NOT NULL,
    order_no      VARCHAR(64),
    buyer_id      BIGINT        NOT NULL,
    invoice_type  VARCHAR(20)   NOT NULL,
    title         VARCHAR(200)  NOT NULL,
    tax_no        VARCHAR(50),
    bank_account  VARCHAR(100),
    address_phone VARCHAR(200),
    email         VARCHAR(100)  NOT NULL,
    amount        NUMERIC(14,2) NOT NULL DEFAULT 0,
    status        VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    created_at    TIMESTAMP     NOT NULL DEFAULT now(),
    updated_at    TIMESTAMP     NOT NULL DEFAULT now(),
    deleted       INTEGER       NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_mall_invoice_request_buyer
    ON mall_invoice_request (tenant_id, buyer_id, deleted, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_mall_invoice_request_order
    ON mall_invoice_request (order_id);

COMMENT ON TABLE mall_invoice_request IS '商城发票开具申请（仅登记要素，不税控开票）';
COMMENT ON COLUMN mall_invoice_request.invoice_type IS '发票类型：NORMAL=普通发票，SPECIAL=专用发票';
COMMENT ON COLUMN mall_invoice_request.amount IS '开票金额，取提交时订单总额（服务端写入，前端不可指定）';
COMMENT ON COLUMN mall_invoice_request.status IS '开票状态：PENDING=待开票，ISSUED=已开票，REJECTED=已驳回';
