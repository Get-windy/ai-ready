-- ══════════════════════════════════════════════════════════════════════════════
-- 专业服务（上门一对一实施/顾问）：目录 + 购买订单
--
--   定价参考国内中小企业 ERP 实施市场：上门实施约 2,000~3,000 元/天，
--   含数据迁移/流程梳理/培训的打包服务 5,000~20,000 元。
--   目录价格存库，平台后台可随时调整。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS sys_professional_service (
    id BIGSERIAL PRIMARY KEY,
    service_code VARCHAR(50) NOT NULL UNIQUE,
    service_name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    price BIGINT NOT NULL DEFAULT 0,
    duration_days INTEGER,
    service_type VARCHAR(32) DEFAULT 'ON_SITE',
    status SMALLINT DEFAULT 1,
    sort_order INTEGER DEFAULT 0,
    tenant_id BIGINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT now(),
    update_time TIMESTAMP DEFAULT now(),
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    deleted SMALLINT DEFAULT 0,
    version INTEGER DEFAULT 0
);

CREATE TABLE IF NOT EXISTS tenant_service_order (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    order_no VARCHAR(50) NOT NULL,
    service_id BIGINT NOT NULL,
    service_code VARCHAR(50),
    service_name VARCHAR(100),
    price BIGINT NOT NULL DEFAULT 0,
    pay_mode VARCHAR(16),
    channel VARCHAR(32),
    payment_request_id BIGINT,
    status SMALLINT DEFAULT 0,
    contact_name VARCHAR(64),
    contact_phone VARCHAR(32),
    scheduled_date DATE,
    remark VARCHAR(500),
    requested_by BIGINT,
    confirmed_by BIGINT,
    confirmed_time TIMESTAMP,
    create_time TIMESTAMP DEFAULT now(),
    update_time TIMESTAMP DEFAULT now(),
    create_by VARCHAR(64),
    update_by VARCHAR(64),
    deleted SMALLINT DEFAULT 0,
    version INTEGER DEFAULT 0
);

INSERT INTO sys_professional_service
    (service_code, service_name, description, price, duration_days, service_type, sort_order)
VALUES
    ('impl_basic', '基础上门实施', '1 天现场：账号开通、基础资料导入、核心流程演示', 198000, 1, 'ON_SITE', 10),
    ('impl_standard', '标准上门实施', '3 天现场：主数据整理、采购/销售/库存流程落地、操作培训', 498000, 3, 'ON_SITE', 20),
    ('impl_pro', '深度上门实施', '5 天现场：业务流程梳理、单据模板/报表定制、数据迁移、全员培训', 980000, 5, 'ON_SITE', 30),
    ('impl_enterprise', '企业驻场实施', '10 天驻场：多组织/多仓方案、历史数据迁移、岗位 SOP、上线陪跑', 1980000, 10, 'ON_SITE', 40),
    ('advisor_annual', '年度信息化顾问', '12 次远程 + 2 次上门，含流程优化、报表调整、年度复盘', 1280000, 365, 'ANNUAL', 50)
ON CONFLICT (service_code) DO NOTHING;

DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n FROM sys_professional_service WHERE deleted = 0;
    IF n < 5 THEN
        RAISE EXCEPTION '专业服务目录初始化不完整，当前 % 条', n;
    END IF;
END $$;
