-- ============================================================
-- 退款单支持「业务来源」关联（让商城订单退款真的落退款单）
--
-- 背景（docs/audit-20260930 总览 §3.1 P0-11）：
--   商城订单的「退款」原先只把 erp_sale_order.payment_status 置为 4（已退款），
--   并把退款金额/原因塞进单头 remark 文本 —— 既不落退款单、也不调渠道退款。
--   后果：退款在《退款管理》页与对账里查不到，资金账实脱节。
--
--   为什么不能直接落 refund_request：该表只有 payment_id（NOT NULL），而
--   商城订单**没有支付请求记录**（core-payment 的 createPayment 与各渠道实现
--   至今全是桩，见 core-base/PaymentCallbackVerifier 类注释；MallTradeAnalysisMapper
--   也自己标注「refund_request/refund_record 属支付中心，与商城订单无关联字段」）。
--   故本次为 refund_request 补上业务来源三列，并放开 payment_id 的 NOT NULL。
--
-- 语义：
--   biz_type / biz_id / biz_no 为空  → 支付中心自己发起的退款（走 payment_id），行为不变
--   biz_type='MALL_ORDER' 且 biz_id=商城订单ID
--                                   → 业务侧发起的「线下退款登记」：渠道为桩时由审批直接置「已退款」
--
-- 幂等：IF NOT EXISTS / DROP NOT NULL 可重复执行；唯一索引为部分索引，只约束
--   「同一业务单据 + 同一 tenant 下最多一条未拒绝的退款申请」，防止重复退款。
-- ============================================================

ALTER TABLE refund_request ALTER COLUMN payment_id DROP NOT NULL;

ALTER TABLE refund_request ADD COLUMN IF NOT EXISTS biz_type VARCHAR(32);
ALTER TABLE refund_request ADD COLUMN IF NOT EXISTS biz_id BIGINT;
ALTER TABLE refund_request ADD COLUMN IF NOT EXISTS biz_no VARCHAR(64);

COMMENT ON COLUMN refund_request.payment_id IS '支付请求ID；业务侧发起的线下退款登记为空';
COMMENT ON COLUMN refund_request.biz_type IS '业务来源类型：MALL_ORDER=商城订单；支付中心自建退款为空';
COMMENT ON COLUMN refund_request.biz_id IS '业务来源单据ID（与 biz_type 配套）';
COMMENT ON COLUMN refund_request.biz_no IS '业务来源单号快照（便于退款管理页直接展示）';

COMMENT ON COLUMN refund_request.status IS '状态: 0待处理, 1处理中, 2已退款, 3已拒绝';

-- 同一业务单据只允许存在一条「未拒绝」的退款申请（含待处理/处理中/已退款）
CREATE UNIQUE INDEX IF NOT EXISTS uk_refund_request_biz
    ON refund_request (tenant_id, biz_type, biz_id)
    WHERE deleted = 0 AND biz_type IS NOT NULL AND status <> 3;

CREATE INDEX IF NOT EXISTS idx_refund_request_biz_no ON refund_request (biz_no);
