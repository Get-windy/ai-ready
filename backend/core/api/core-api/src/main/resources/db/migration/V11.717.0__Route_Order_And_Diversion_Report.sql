-- 路由单转订单 + 串货改为「上报/核查」（系统不判定）
-- 设计：docs/reports/身份与主体模型设计-20261121.md §3.10
--
-- 1) 经销商接受路由单后，在经销商账本生成草稿订单；路由单记录订单号。
-- 2) 串货：由发现方上报给上游/厂家，厂家自行核查并记录结论；平台不自动判定。

ALTER TABLE order_route ADD COLUMN IF NOT EXISTS result_order_no VARCHAR(64);
COMMENT ON COLUMN order_route.result_order_no IS '经销商接受后生成的草稿订单号';

ALTER TABLE diversion_alert ADD COLUMN IF NOT EXISTS target_tenant_id BIGINT;
ALTER TABLE diversion_alert ADD COLUMN IF NOT EXISTS reporter_note VARCHAR(500);
ALTER TABLE diversion_alert ADD COLUMN IF NOT EXISTS determination VARCHAR(24);
ALTER TABLE diversion_alert ADD COLUMN IF NOT EXISTS determination_note VARCHAR(500);
ALTER TABLE diversion_alert ADD COLUMN IF NOT EXISTS determined_by BIGINT;
ALTER TABLE diversion_alert ADD COLUMN IF NOT EXISTS determined_at TIMESTAMP;

COMMENT ON COLUMN diversion_alert.target_tenant_id IS '上报对象（上游/厂家），由它核查判定';
COMMENT ON COLUMN diversion_alert.reporter_note IS '上报方描述';
COMMENT ON COLUMN diversion_alert.determination IS '上报对象自行填写的处理记录：CONFIRMED / NOT_DIVERSION / INCONCLUSIVE；平台不判定合法性';
COMMENT ON COLUMN diversion_alert.status IS 'REPORTED 已上报 / HANDLED 上报对象已处理（不代表平台判定）';

CREATE INDEX IF NOT EXISTS idx_diversion_alert_target
    ON diversion_alert (target_tenant_id, deleted, create_time DESC);
