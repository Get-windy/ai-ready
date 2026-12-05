-- ══════════════════════════════════════════════════════════════════════════════
-- 推广伙伴（Partner / PRM）：独立伙伴身份 + 伙伴门户 + 佣金台账 + 结算 + 考核
--
-- 2026-12-05 用户口径：
--   · 平台引入推广公司，首年租金分 50%、续费每年分 10%；
--   · 伙伴是渠道身份，不是租户；独立门户 /partner/login，后端按 partner_id 做数据域；
--   · 佣金基数 = 含税实收（tenant_plan_order.price，单位分）；退款自动回冲；
--   · 合作终止后不再产生续费佣金（合同约定）。
--
-- 本迁移：
--   ① 新增 8 张伙伴域表（均无 tenant_id：平台级资产，按 partner_id 显式过滤）；
--   ② sys_tenant 增加 referral_code（注册时留存推广码，审批通过后正式绑定）；
--   ③ pc-admin 顶级菜单「推广伙伴」+ 4 个子页；
--   ④ 权限码 + 授予平台超管。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 推广公司主档 ────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS partner (
    id                    BIGINT PRIMARY KEY,
    partner_code          VARCHAR(32)  NOT NULL,
    partner_name          VARCHAR(100) NOT NULL,
    partner_level         VARCHAR(8)   NOT NULL DEFAULT 'B',
    cooperation_status    INTEGER      NOT NULL DEFAULT 1,   -- 1合作 0终止 2观察
    contact_person        VARCHAR(50),
    contact_phone         VARCHAR(30),
    contact_email         VARCHAR(100),
    contract_start        DATE,
    contract_end          DATE,
    settlement_cycle      VARCHAR(16)  NOT NULL DEFAULT 'MONTHLY', -- MONTHLY / QUARTERLY
    tax_rate              NUMERIC(6,4) NOT NULL DEFAULT 0.0600,
    min_settlement_amount BIGINT       NOT NULL DEFAULT 0,   -- 分
    bank_name             VARCHAR(100),
    bank_account          VARCHAR(64),
    bank_holder           VARCHAR(50),
    remark                VARCHAR(500),
    create_time           TIMESTAMP DEFAULT now(),
    update_time           TIMESTAMP DEFAULT now(),
    create_by             BIGINT,
    update_by             BIGINT,
    deleted               INTEGER   NOT NULL DEFAULT 0,
    version               INTEGER   NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_partner_code ON partner (partner_code) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_partner_status ON partner (cooperation_status) WHERE deleted = 0;
COMMENT ON TABLE partner IS '推广公司（渠道伙伴）主档；平台级资源，无 tenant_id';

-- ── ② 伙伴账号 ────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS partner_user (
    id             BIGINT PRIMARY KEY,
    partner_id     BIGINT       NOT NULL,
    username       VARCHAR(64)  NOT NULL,
    password       VARCHAR(100) NOT NULL,
    display_name   VARCHAR(50),
    phone          VARCHAR(30),
    email          VARCHAR(100),
    role_code      VARCHAR(16)  NOT NULL DEFAULT 'OWNER', -- OWNER / FINANCE / SALES
    status         INTEGER      NOT NULL DEFAULT 1,       -- 1启用 0停用
    last_login_time TIMESTAMP,
    create_time    TIMESTAMP DEFAULT now(),
    update_time    TIMESTAMP DEFAULT now(),
    create_by      BIGINT,
    update_by      BIGINT,
    deleted        INTEGER   NOT NULL DEFAULT 0,
    version        INTEGER   NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_partner_user_username ON partner_user (username) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_partner_user_partner ON partner_user (partner_id) WHERE deleted = 0;
COMMENT ON TABLE partner_user IS '伙伴门户账号；独立于 sys_user，登录身份为 partner:<id>';

-- ── ③ 佣金规则（按伙伴、按生效日期）────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS partner_rule (
    id              BIGINT PRIMARY KEY,
    partner_id      BIGINT       NOT NULL,
    first_year_rate NUMERIC(6,4) NOT NULL DEFAULT 0.5000,
    renewal_rate    NUMERIC(6,4) NOT NULL DEFAULT 0.1000,
    effective_from  DATE         NOT NULL DEFAULT CURRENT_DATE,
    effective_to    DATE,
    status          INTEGER      NOT NULL DEFAULT 1,
    remark          VARCHAR(200),
    create_time     TIMESTAMP DEFAULT now(),
    update_time     TIMESTAMP DEFAULT now(),
    create_by       BIGINT,
    update_by       BIGINT,
    deleted         INTEGER NOT NULL DEFAULT 0,
    version         INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_partner_rule_partner ON partner_rule (partner_id, effective_from DESC) WHERE deleted = 0;
COMMENT ON TABLE partner_rule IS '伙伴佣金比例：首年默认 50%，续费默认 10%';

-- ── ④ 租户 ↔ 伙伴绑定（唯一归属）──────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS partner_tenant_binding (
    id          BIGINT PRIMARY KEY,
    partner_id  BIGINT      NOT NULL,
    tenant_id   BIGINT      NOT NULL,
    source      VARCHAR(16) NOT NULL DEFAULT 'MANUAL', -- CODE / LINK / MANUAL
    bound_time  TIMESTAMP   NOT NULL DEFAULT now(),
    locked      INTEGER     NOT NULL DEFAULT 1,
    remark      VARCHAR(200),
    create_time TIMESTAMP DEFAULT now(),
    update_time TIMESTAMP DEFAULT now(),
    create_by   BIGINT,
    update_by   BIGINT,
    deleted     INTEGER NOT NULL DEFAULT 0,
    version     INTEGER NOT NULL DEFAULT 0
);
-- 一个租户同时只能归属一个伙伴
CREATE UNIQUE INDEX IF NOT EXISTS uk_partner_binding_tenant
    ON partner_tenant_binding (tenant_id) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_partner_binding_partner
    ON partner_tenant_binding (partner_id) WHERE deleted = 0;
COMMENT ON TABLE partner_tenant_binding IS '租户归属伙伴；tenant_id 是数据归属列，不是会话过滤列';

-- ── ⑤ 佣金台账 ────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS partner_commission (
    id                BIGINT PRIMARY KEY,
    partner_id        BIGINT       NOT NULL,
    tenant_id         BIGINT       NOT NULL,
    tenant_name       VARCHAR(100),
    order_id          BIGINT,
    order_no          VARCHAR(64),
    commission_type   VARCHAR(16)  NOT NULL, -- FIRST_YEAR / RENEWAL / REVERSAL
    base_amount       BIGINT       NOT NULL DEFAULT 0, -- 含税实收（分）
    rate              NUMERIC(6,4) NOT NULL DEFAULT 0,
    commission_amount BIGINT       NOT NULL DEFAULT 0, -- 可负（冲回）
    status            INTEGER      NOT NULL DEFAULT 0, -- 0待审核 1可结算 2已结算 3已冲回 4已驳回
    settlement_id     BIGINT,
    settled_time      TIMESTAMP,
    remark            VARCHAR(300),
    create_time       TIMESTAMP DEFAULT now(),
    update_time       TIMESTAMP DEFAULT now(),
    create_by         BIGINT,
    update_by         BIGINT,
    deleted           INTEGER NOT NULL DEFAULT 0,
    version           INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_partner_commission_partner
    ON partner_commission (partner_id, status, create_time) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_partner_commission_order
    ON partner_commission (order_id) WHERE deleted = 0;
-- 并发幂等兜底：同一订单同一佣金类型只能有一条（应用层先查后写，索引负责并发穿透）
CREATE UNIQUE INDEX IF NOT EXISTS uk_partner_commission_order_type
    ON partner_commission (order_id, commission_type) WHERE deleted = 0;
COMMENT ON TABLE partner_commission IS '伙伴佣金台账：按实际到账生成，退款生成负数冲回';

-- ── ⑥ 结算单 ──────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS partner_settlement (
    id            BIGINT PRIMARY KEY,
    settlement_no VARCHAR(64) NOT NULL,
    partner_id    BIGINT      NOT NULL,
    period_start  DATE        NOT NULL,
    period_end    DATE        NOT NULL,
    total_amount  BIGINT      NOT NULL DEFAULT 0,
    commission_count INTEGER  NOT NULL DEFAULT 0,
    status        INTEGER     NOT NULL DEFAULT 0, -- 0待确认 1已确认 2已付款
    invoice_status VARCHAR(16) NOT NULL DEFAULT 'NONE', -- NONE / REQUESTED / RECEIVED
    payment_time  TIMESTAMP,
    remark        VARCHAR(300),
    create_time   TIMESTAMP DEFAULT now(),
    update_time   TIMESTAMP DEFAULT now(),
    create_by     BIGINT,
    update_by     BIGINT,
    deleted       INTEGER NOT NULL DEFAULT 0,
    version       INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_partner_settlement_no
    ON partner_settlement (settlement_no) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_partner_settlement_partner
    ON partner_settlement (partner_id, status) WHERE deleted = 0;
COMMENT ON TABLE partner_settlement IS '伙伴结算单；结算后佣金状态置 2';

-- ── ⑦ 考核 ────────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS partner_assessment (
    id              BIGINT PRIMARY KEY,
    partner_id      BIGINT      NOT NULL,
    period          VARCHAR(16) NOT NULL, -- 2026Q4
    period_start    DATE        NOT NULL,
    period_end      DATE        NOT NULL,
    target_tenants  INTEGER     NOT NULL DEFAULT 0,
    actual_tenants  INTEGER     NOT NULL DEFAULT 0,
    target_revenue  BIGINT      NOT NULL DEFAULT 0, -- 分
    actual_revenue  BIGINT      NOT NULL DEFAULT 0,
    score           NUMERIC(6,2) NOT NULL DEFAULT 0,
    result          VARCHAR(16) NOT NULL DEFAULT 'PENDING', -- PASS / WATCH / TERMINATE / PENDING
    remark          VARCHAR(300),
    create_time     TIMESTAMP DEFAULT now(),
    update_time     TIMESTAMP DEFAULT now(),
    create_by       BIGINT,
    update_by       BIGINT,
    deleted         INTEGER NOT NULL DEFAULT 0,
    version         INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_partner_assessment_period
    ON partner_assessment (partner_id, period) WHERE deleted = 0;
COMMENT ON TABLE partner_assessment IS '伙伴季度考核';

-- ── ⑧ 推广码 / 专属链接 ───────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS partner_referral_code (
    id          BIGINT PRIMARY KEY,
    partner_id  BIGINT      NOT NULL,
    code        VARCHAR(64) NOT NULL,
    name        VARCHAR(100),
    status      INTEGER     NOT NULL DEFAULT 1,
    expire_time TIMESTAMP,
    remark      VARCHAR(200),
    create_time TIMESTAMP DEFAULT now(),
    update_time TIMESTAMP DEFAULT now(),
    create_by   BIGINT,
    update_by   BIGINT,
    deleted     INTEGER NOT NULL DEFAULT 0,
    version     INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_partner_referral_code
    ON partner_referral_code (code) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_partner_referral_partner
    ON partner_referral_code (partner_id) WHERE deleted = 0;
COMMENT ON TABLE partner_referral_code IS '伙伴专属推广码/链接';

-- ── ⑨ 租户注册留存推广码 ──────────────────────────────────────────────────────
ALTER TABLE sys_tenant ADD COLUMN IF NOT EXISTS referral_code VARCHAR(64);

-- ── ⑩ 菜单：推广伙伴（平台超管可见）───────────────────────────────────────────
INSERT INTO sys_menu (id, tenant_id, parent_id, deleted, create_time, update_time,
                      menu_name, menu_code, menu_type, path, component, route_name, redirect,
                      icon, sort, is_external, is_cache, visible, status, client_type,
                      remark, biz_flow_tag, display_group, display_mode, menu_level, module_code)
VALUES
    (61350, 0, 0, 0, now(), now(),
     '推广伙伴', 'mega:partner', 0, 'partner-center', '', 'PartnerCenter', '',
     'TeamOutlined', 1500, 0, 1, 1, 1, 'tenant-admin',
     '', '', 0, 0, 0, 'system'),
    (613501, 0, 61350, 0, now(), now(),
     '伙伴管理', 'partner:manage', 1, 'partner-center/partners', 'views/partner-center/partners/index.vue',
     'PartnerCenterPartners', '', 'TeamOutlined', 10, 0, 1, 1, 1, 'tenant-admin',
     '', '', 0, 0, 1, 'system'),
    (613502, 0, 61350, 0, now(), now(),
     '佣金台账', 'partner:commission', 1, 'partner-center/commissions', 'views/partner-center/commissions/index.vue',
     'PartnerCenterCommissions', '', 'AccountBookOutlined', 20, 0, 1, 1, 1, 'tenant-admin',
     '', '', 0, 0, 1, 'system'),
    (613503, 0, 61350, 0, now(), now(),
     '结算管理', 'partner:settlement', 1, 'partner-center/settlements', 'views/partner-center/settlements/index.vue',
     'PartnerCenterSettlements', '', 'TransactionOutlined', 30, 0, 1, 1, 1, 'tenant-admin',
     '', '', 0, 0, 1, 'system'),
    (613504, 0, 61350, 0, now(), now(),
     '考核管理', 'partner:assessment', 1, 'partner-center/assessments', 'views/partner-center/assessments/index.vue',
     'PartnerCenterAssessments', '', 'TrophyOutlined', 40, 0, 1, 1, 1, 'tenant-admin',
     '', '', 0, 0, 1, 'system')
ON CONFLICT (id) DO NOTHING;

-- ── ⑪ 权限码 ─────────────────────────────────────────────────────────────────
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status, module_code)
SELECT v.id, 1, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0, 'system'
FROM (VALUES
    (922001::BIGINT, '伙伴查看',       'partner:view',                '/api/partner/admin', 'GET',  1100),
    (922002::BIGINT, '伙伴新建',       'partner:create',              '/api/partner/admin/partners', 'POST', 1101),
    (922003::BIGINT, '伙伴编辑',       'partner:edit',                '/api/partner/admin/partners/{id}', 'PUT', 1102),
    (922004::BIGINT, '伙伴终止合作',   'partner:terminate',           '/api/partner/admin/partners/{id}/terminate', 'POST', 1103),
    (922005::BIGINT, '伙伴账号管理',   'partner:account',             '/api/partner/admin/partners/{id}/accounts', 'POST', 1104),
    (922006::BIGINT, '伙伴佣金规则',   'partner:rule',                '/api/partner/admin/partners/{id}/rules', 'PUT', 1105),
    (922007::BIGINT, '租户归属绑定',   'partner:bind',                '/api/partner/admin/bindings', 'POST', 1106),
    (922008::BIGINT, '佣金审核',       'partner:commission:audit',    '/api/partner/admin/commissions/{id}/audit', 'POST', 1107),
    (922009::BIGINT, '结算创建',       'partner:settlement:create',   '/api/partner/admin/settlements', 'POST', 1108),
    (922010::BIGINT, '结算确认',       'partner:settlement:confirm',  '/api/partner/admin/settlements/{id}/confirm', 'POST', 1109),
    (922011::BIGINT, '结算付款',       'partner:settlement:pay',      '/api/partner/admin/settlements/{id}/pay', 'POST', 1110),
    (922012::BIGINT, '考核管理',       'partner:assessment:manage',   '/api/partner/admin/assessments', 'POST', 1111)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 平台超管（role_id = 1）：全部伙伴权限
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + row_number() OVER (ORDER BY p.id),
       1, p.id, 1, now()
  FROM sys_permission p
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission) AS base
 WHERE p.permission_code IN (
        'partner:view', 'partner:create', 'partner:edit', 'partner:terminate',
        'partner:account', 'partner:rule', 'partner:bind', 'partner:commission:audit',
        'partner:settlement:create', 'partner:settlement:confirm', 'partner:settlement:pay',
        'partner:assessment:manage')
   AND p.deleted = 0
   AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                    WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- 平台超管菜单授权（父 + 四个子页）
INSERT INTO sys_role_menu (id, role_id, menu_id, tenant_id, create_time)
SELECT base.max_id + row_number() OVER (ORDER BY m.id),
       1, m.id, 1, now()
  FROM sys_menu m
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_menu) AS base
 WHERE m.id IN (61350, 613501, 613502, 613503, 613504)
   AND m.deleted = 0
   AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm
                    WHERE rm.role_id = 1 AND rm.menu_id = m.id);

-- ── 自检 ─────────────────────────────────────────────────────────────────────
DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n FROM information_schema.tables
     WHERE table_schema = 'public'
       AND table_name IN ('partner','partner_user','partner_rule','partner_tenant_binding',
                          'partner_commission','partner_settlement','partner_assessment',
                          'partner_referral_code');
    IF n <> 8 THEN
        RAISE EXCEPTION '伙伴域表应为 8 张，实际 %', n;
    END IF;

    SELECT count(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND permission_code IN (
        'partner:view', 'partner:create', 'partner:edit', 'partner:terminate',
        'partner:account', 'partner:rule', 'partner:bind', 'partner:commission:audit',
        'partner:settlement:create', 'partner:settlement:confirm', 'partner:settlement:pay',
        'partner:assessment:manage');
    IF n <> 12 THEN
        RAISE EXCEPTION '伙伴权限码应为 12 条，实际 %', n;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM sys_menu WHERE id = 61350 AND deleted = 0) THEN
        RAISE EXCEPTION '推广伙伴菜单 61350 未登记';
    END IF;
END $$;
