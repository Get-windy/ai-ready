-- ══════════════════════════════════════════════════════════════════════════════
-- AI Token 预付费钱包
--
--   所有租户使用 AI 能力产生的 token 费用按市场价格单独结算：
--   预存金额按当前单价折算为 token；余额不足时拒绝 AI 调用（用完停止）；
--   低于阈值时向租户管理员发站内预警。
--   单价与预警阈值在 sys_platform_setting 中，平台可随时调整。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS tenant_ai_token_wallet (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL UNIQUE,
    balance_tokens BIGINT NOT NULL DEFAULT 0,
    balance_amount BIGINT NOT NULL DEFAULT 0,
    alert_threshold_tokens BIGINT NOT NULL DEFAULT 0,
    last_recharge_tokens BIGINT NOT NULL DEFAULT 0,
    last_alert_at TIMESTAMP,
    status SMALLINT NOT NULL DEFAULT 1,
    create_time TIMESTAMP DEFAULT now(),
    update_time TIMESTAMP DEFAULT now(),
    create_by BIGINT,
    update_by BIGINT,
    deleted SMALLINT DEFAULT 0,
    version INTEGER DEFAULT 0
);

CREATE TABLE IF NOT EXISTS tenant_ai_token_transaction (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    tx_no VARCHAR(50) NOT NULL,
    tx_type VARCHAR(16) NOT NULL,
    tokens BIGINT NOT NULL DEFAULT 0,
    amount BIGINT NOT NULL DEFAULT 0,
    balance_tokens_after BIGINT NOT NULL DEFAULT 0,
    request_id VARCHAR(100),
    remark VARCHAR(500),
    create_time TIMESTAMP DEFAULT now(),
    update_time TIMESTAMP DEFAULT now(),
    create_by BIGINT,
    update_by BIGINT,
    deleted SMALLINT DEFAULT 0,
    version INTEGER DEFAULT 0,
    UNIQUE (tenant_id, request_id)
);

CREATE TABLE IF NOT EXISTS tenant_ai_token_order (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    order_no VARCHAR(50) NOT NULL,
    amount BIGINT NOT NULL DEFAULT 0,
    tokens BIGINT NOT NULL DEFAULT 0,
    price_per_1k_fen BIGINT NOT NULL DEFAULT 2,
    pay_mode VARCHAR(16),
    channel VARCHAR(32),
    payment_request_id BIGINT,
    status SMALLINT NOT NULL DEFAULT 0,
    requested_by BIGINT,
    confirmed_by BIGINT,
    confirmed_time TIMESTAMP,
    remark VARCHAR(500),
    create_time TIMESTAMP DEFAULT now(),
    update_time TIMESTAMP DEFAULT now(),
    create_by BIGINT,
    update_by BIGINT,
    deleted SMALLINT DEFAULT 0,
    version INTEGER DEFAULT 0
);

-- 现有租户先建 0 余额钱包，避免首次调用时并发插入
INSERT INTO tenant_ai_token_wallet (tenant_id)
SELECT t.id FROM sys_tenant t
 WHERE t.deleted = 0 AND t.id <> 1
   AND NOT EXISTS (SELECT 1 FROM tenant_ai_token_wallet w WHERE w.tenant_id = t.id);

DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n FROM information_schema.tables
     WHERE table_name IN ('tenant_ai_token_wallet', 'tenant_ai_token_transaction', 'tenant_ai_token_order');
    IF n <> 3 THEN
        RAISE EXCEPTION 'AI Token 钱包表未创建完整，当前 % / 3', n;
    END IF;
END $$;
