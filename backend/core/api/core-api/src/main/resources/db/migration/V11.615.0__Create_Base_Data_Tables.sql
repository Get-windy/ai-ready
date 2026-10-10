-- ============================================================
-- E5 基础档案（设计书批 1）：5 张全局参考数据表
--
--   · bas_currency       币种（ISO 4217，如 CNY）
--   · bas_exchange_rate  汇率（源币种 × 目标币种 × 类型 × 生效日期）
--   · bas_tax_code       税码（增值税/消费税，进项/销项）
--   · bas_cost_center    成本中心（树形，parent_id 自关联）
--   · bas_reason_code    原因码（调整/盘盈亏/退货/差异…）
--
-- ## 租户口径（与同模块既有主数据一致，勿改）
--   5 张表**都带 tenant_id** 且**不**登记进
--   `MyBatisPlusConfig.isTenantIgnoredTable` —— 由租户拦截器按会话租户自动过滤。
--   判据：「既有主数据（biz_supplier_grade 等）带 tenant_id ⇒ 新表也带」；
--   反之若无租户维度才进忽略清单。本迁移末尾自检会反查 tenant_id 列存在。
--
-- ## 编码唯一性
--   逻辑删除语义下用**部分唯一索引**（WHERE deleted = 0），范式见 V11.584.0。
--   汇率无单一 code，唯一键落在自然键（from_code,to_code,rate_type,effective_date）。
--
-- ## 权限码
--   20 个 `md:*:*` 码（5 档案 × list/create/update/delete），归属模块 master-data。
--   除插 sys_permission 外**必须绑定超管角色**（sys_role_permission, role_id=1），
--   否则平台管理员自己点不了（口径见 V11.466.0）。
--
-- 【回滚】
--   DELETE FROM sys_role_permission WHERE permission_id BETWEEN 132000 AND 132019;
--   DELETE FROM sys_permission     WHERE id BETWEEN 132000 AND 132019;
--   DROP TABLE IF EXISTS bas_reason_code, bas_cost_center, bas_tax_code,
--                        bas_exchange_rate, bas_currency;
-- ============================================================

-- ══════════════════════════════════════════════════════════════
-- 一、建表
-- ══════════════════════════════════════════════════════════════

-- 1) 币种
CREATE TABLE IF NOT EXISTS bas_currency (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT       DEFAULT 1,
    code            VARCHAR(16)  NOT NULL,
    name            VARCHAR(100) NOT NULL,
    symbol          VARCHAR(16),
    decimal_places  INTEGER      DEFAULT 2,
    sort_order      INTEGER      DEFAULT 0,
    status          INTEGER      DEFAULT 1,
    remark          VARCHAR(500),
    deleted         INTEGER      DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  bas_currency                IS '币种档案（全局参考数据；编码用 ISO 4217 三字母码）';
COMMENT ON COLUMN bas_currency.tenant_id      IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN bas_currency.code           IS 'ISO 4217 币种编码（如 CNY）';
COMMENT ON COLUMN bas_currency.name           IS '币种名称（如 人民币）';
COMMENT ON COLUMN bas_currency.symbol         IS '货币符号（如 ¥）';
COMMENT ON COLUMN bas_currency.decimal_places IS '金额小数位数，默认 2';
COMMENT ON COLUMN bas_currency.sort_order     IS '展示排序号，越小越前';
COMMENT ON COLUMN bas_currency.status         IS '状态：1 启用 / 0 停用';
COMMENT ON COLUMN bas_currency.remark         IS '备注';
COMMENT ON COLUMN bas_currency.deleted        IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN bas_currency.create_by      IS '创建人';
COMMENT ON COLUMN bas_currency.create_time    IS '创建时间';
COMMENT ON COLUMN bas_currency.update_by      IS '更新人';
COMMENT ON COLUMN bas_currency.update_time    IS '更新时间';

-- 2) 汇率
CREATE TABLE IF NOT EXISTS bas_exchange_rate (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT        DEFAULT 1,
    from_code       VARCHAR(16)   NOT NULL,
    to_code         VARCHAR(16)   NOT NULL,
    rate_type       VARCHAR(16)   NOT NULL DEFAULT 'SPOT',
    effective_date  DATE          NOT NULL,
    rate            NUMERIC(18,8) NOT NULL,
    remark          VARCHAR(500),
    deleted         INTEGER       DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP     DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  bas_exchange_rate                IS '汇率档案（同一币种组合/类型/生效日期唯一；取数按 effective_date <= 指定日期的最近一条）';
COMMENT ON COLUMN bas_exchange_rate.tenant_id      IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN bas_exchange_rate.from_code      IS '源币种编码，引用 bas_currency.code';
COMMENT ON COLUMN bas_exchange_rate.to_code        IS '目标币种编码，引用 bas_currency.code';
COMMENT ON COLUMN bas_exchange_rate.rate_type      IS '汇率类型：SPOT 即期 / BUY 买入 / SELL 卖出';
COMMENT ON COLUMN bas_exchange_rate.effective_date IS '生效日期';
COMMENT ON COLUMN bas_exchange_rate.rate           IS '汇率值：1 单位源币种 = rate 单位目标币种';
COMMENT ON COLUMN bas_exchange_rate.remark         IS '备注';
COMMENT ON COLUMN bas_exchange_rate.deleted        IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN bas_exchange_rate.create_by      IS '创建人';
COMMENT ON COLUMN bas_exchange_rate.create_time    IS '创建时间';
COMMENT ON COLUMN bas_exchange_rate.update_by      IS '更新人';
COMMENT ON COLUMN bas_exchange_rate.update_time    IS '更新时间';

-- 3) 税码
CREATE TABLE IF NOT EXISTS bas_tax_code (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT       DEFAULT 1,
    code        VARCHAR(64)  NOT NULL,
    name        VARCHAR(100) NOT NULL,
    rate        NUMERIC(6,2) DEFAULT 0,
    tax_type    VARCHAR(20)  NOT NULL DEFAULT 'VAT',
    direction   VARCHAR(16)  NOT NULL DEFAULT 'OUTPUT',
    sort_order  INTEGER      DEFAULT 0,
    status      INTEGER      DEFAULT 1,
    remark      VARCHAR(500),
    deleted     INTEGER      DEFAULT 0,
    create_by   BIGINT,
    create_time TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_by   BIGINT,
    update_time TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  bas_tax_code             IS '税码档案（全局参考数据；当前无业务表引用，删除不做引用保护）';
COMMENT ON COLUMN bas_tax_code.tenant_id   IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN bas_tax_code.code        IS '税码编码';
COMMENT ON COLUMN bas_tax_code.name        IS '税码名称';
COMMENT ON COLUMN bas_tax_code.rate        IS '税率（百分数 0~100，13 表示 13%）';
COMMENT ON COLUMN bas_tax_code.tax_type    IS '税种：VAT 增值税 / CONSUMPTION 消费税';
COMMENT ON COLUMN bas_tax_code.direction   IS '方向：INPUT 进项 / OUTPUT 销项';
COMMENT ON COLUMN bas_tax_code.sort_order  IS '展示排序号，越小越前';
COMMENT ON COLUMN bas_tax_code.status      IS '状态：1 启用 / 0 停用';
COMMENT ON COLUMN bas_tax_code.remark      IS '备注';
COMMENT ON COLUMN bas_tax_code.deleted     IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN bas_tax_code.create_by   IS '创建人';
COMMENT ON COLUMN bas_tax_code.create_time IS '创建时间';
COMMENT ON COLUMN bas_tax_code.update_by   IS '更新人';
COMMENT ON COLUMN bas_tax_code.update_time IS '更新时间';

-- 4) 成本中心
CREATE TABLE IF NOT EXISTS bas_cost_center (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT       DEFAULT 1,
    code        VARCHAR(64)  NOT NULL,
    name        VARCHAR(100) NOT NULL,
    parent_id   BIGINT       DEFAULT 0,
    center_type VARCHAR(50),
    manager     VARCHAR(64),
    sort_order  INTEGER      DEFAULT 0,
    status      INTEGER      DEFAULT 1,
    remark      VARCHAR(500),
    deleted     INTEGER      DEFAULT 0,
    create_by   BIGINT,
    create_time TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_by   BIGINT,
    update_time TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  bas_cost_center             IS '成本中心档案（树形；parent_id=0 为顶层，有子节点时禁止删除）';
COMMENT ON COLUMN bas_cost_center.tenant_id   IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN bas_cost_center.code        IS '成本中心编码';
COMMENT ON COLUMN bas_cost_center.name        IS '成本中心名称';
COMMENT ON COLUMN bas_cost_center.parent_id   IS '父节点 id，顶层为 0';
COMMENT ON COLUMN bas_cost_center.center_type IS '成本中心类型（PRODUCTION 生产 / SALES 销售 / ADMIN 管理…）';
COMMENT ON COLUMN bas_cost_center.manager     IS '负责人';
COMMENT ON COLUMN bas_cost_center.sort_order  IS '同层展示排序号，越小越前';
COMMENT ON COLUMN bas_cost_center.status      IS '状态：1 启用 / 0 停用';
COMMENT ON COLUMN bas_cost_center.remark      IS '备注';
COMMENT ON COLUMN bas_cost_center.deleted     IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN bas_cost_center.create_by   IS '创建人';
COMMENT ON COLUMN bas_cost_center.create_time IS '创建时间';
COMMENT ON COLUMN bas_cost_center.update_by   IS '更新人';
COMMENT ON COLUMN bas_cost_center.update_time IS '更新时间';

-- 5) 原因码
CREATE TABLE IF NOT EXISTS bas_reason_code (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT       DEFAULT 1,
    code        VARCHAR(64)  NOT NULL,
    name        VARCHAR(100) NOT NULL,
    category    VARCHAR(32)  NOT NULL DEFAULT 'ADJUST',
    need_remark INTEGER      DEFAULT 0,
    sort_order  INTEGER      DEFAULT 0,
    status      INTEGER      DEFAULT 1,
    remark      VARCHAR(500),
    deleted     INTEGER      DEFAULT 0,
    create_by   BIGINT,
    create_time TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_by   BIGINT,
    update_time TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  bas_reason_code             IS '原因码档案（调整/盘盈亏/退货/差异等场景统一原因；当前无业务表引用，删除不做引用保护）';
COMMENT ON COLUMN bas_reason_code.tenant_id   IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN bas_reason_code.code        IS '原因码编码';
COMMENT ON COLUMN bas_reason_code.name        IS '原因码名称';
COMMENT ON COLUMN bas_reason_code.category    IS '分类：ADJUST 调整 / TAKEOVER 盘盈亏 / RETURN 退货 / VARIANCE 差异';
COMMENT ON COLUMN bas_reason_code.need_remark IS '是否必填说明：1 是 / 0 否';
COMMENT ON COLUMN bas_reason_code.sort_order  IS '展示排序号，越小越前';
COMMENT ON COLUMN bas_reason_code.status      IS '状态：1 启用 / 0 停用';
COMMENT ON COLUMN bas_reason_code.remark      IS '备注';
COMMENT ON COLUMN bas_reason_code.deleted     IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN bas_reason_code.create_by   IS '创建人';
COMMENT ON COLUMN bas_reason_code.create_time IS '创建时间';
COMMENT ON COLUMN bas_reason_code.update_by   IS '更新人';
COMMENT ON COLUMN bas_reason_code.update_time IS '更新时间';

-- ══════════════════════════════════════════════════════════════
-- 二、索引：编码（自然键）同租户唯一 + 常用查询
-- ══════════════════════════════════════════════════════════════
CREATE UNIQUE INDEX IF NOT EXISTS uk_bas_currency_tenant_code
    ON bas_currency (tenant_id, code) WHERE deleted = 0;
CREATE UNIQUE INDEX IF NOT EXISTS uk_bas_exchange_rate_natural
    ON bas_exchange_rate (tenant_id, from_code, to_code, rate_type, effective_date) WHERE deleted = 0;
CREATE UNIQUE INDEX IF NOT EXISTS uk_bas_tax_code_tenant_code
    ON bas_tax_code (tenant_id, code) WHERE deleted = 0;
CREATE UNIQUE INDEX IF NOT EXISTS uk_bas_cost_center_tenant_code
    ON bas_cost_center (tenant_id, code) WHERE deleted = 0;
CREATE UNIQUE INDEX IF NOT EXISTS uk_bas_reason_code_tenant_code
    ON bas_reason_code (tenant_id, code) WHERE deleted = 0;

CREATE INDEX IF NOT EXISTS idx_bas_currency_status
    ON bas_currency (tenant_id, status, deleted);
CREATE INDEX IF NOT EXISTS idx_bas_exchange_rate_lookup
    ON bas_exchange_rate (tenant_id, from_code, to_code, rate_type, effective_date DESC);
CREATE INDEX IF NOT EXISTS idx_bas_tax_code_status
    ON bas_tax_code (tenant_id, status, deleted);
CREATE INDEX IF NOT EXISTS idx_bas_cost_center_parent
    ON bas_cost_center (tenant_id, parent_id);
CREATE INDEX IF NOT EXISTS idx_bas_reason_code_category
    ON bas_reason_code (tenant_id, category, deleted);

-- ══════════════════════════════════════════════════════════════
-- 三、权限码（20 个）+ 绑定超管角色
--   id 号段 132000~132019（实测空闲；131xxx 已被 V11.519.0 占用），
--   角色关联 9810000 起（实测空闲）。
-- ══════════════════════════════════════════════════════════════
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type,
                            api_path, method, sort, visible, status, module_code)
SELECT v.id, 0, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0, 'master-data'
FROM (VALUES
 (132000, '币种查询',       'md:currency:list',      '/api/erp/basedata/currencies',            'GET',    1320),
 (132001, '币种新增',       'md:currency:create',    '/api/erp/basedata/currencies',            'POST',   1321),
 (132002, '币种编辑',       'md:currency:update',    '/api/erp/basedata/currencies/{id}',       'PUT',    1322),
 (132003, '币种删除',       'md:currency:delete',    '/api/erp/basedata/currencies/{id}',       'DELETE', 1323),
 (132004, '汇率查询',       'md:exchange-rate:list', '/api/erp/basedata/exchange-rates/page',   'GET',    1324),
 (132005, '汇率新增',       'md:exchange-rate:create', '/api/erp/basedata/exchange-rates',      'POST',   1325),
 (132006, '汇率编辑',       'md:exchange-rate:update', '/api/erp/basedata/exchange-rates/{id}', 'PUT',    1326),
 (132007, '汇率删除',       'md:exchange-rate:delete', '/api/erp/basedata/exchange-rates/{id}', 'DELETE', 1327),
 (132008, '税码查询',       'md:tax-code:list',      '/api/erp/basedata/tax-codes/page',        'GET',    1328),
 (132009, '税码新增',       'md:tax-code:create',    '/api/erp/basedata/tax-codes',             'POST',   1329),
 (132010, '税码编辑',       'md:tax-code:update',    '/api/erp/basedata/tax-codes/{id}',        'PUT',    1330),
 (132011, '税码删除',       'md:tax-code:delete',    '/api/erp/basedata/tax-codes/{id}',        'DELETE', 1331),
 (132012, '成本中心查询',   'md:cost-center:list',   '/api/erp/basedata/cost-centers/tree',     'GET',    1332),
 (132013, '成本中心新增',   'md:cost-center:create', '/api/erp/basedata/cost-centers',          'POST',   1333),
 (132014, '成本中心编辑',   'md:cost-center:update', '/api/erp/basedata/cost-centers/{id}',     'PUT',    1334),
 (132015, '成本中心删除',   'md:cost-center:delete', '/api/erp/basedata/cost-centers/{id}',     'DELETE', 1335),
 (132016, '原因码查询',     'md:reason-code:list',   '/api/erp/basedata/reason-codes/page',     'GET',    1336),
 (132017, '原因码新增',     'md:reason-code:create', '/api/erp/basedata/reason-codes',          'POST',   1337),
 (132018, '原因码编辑',     'md:reason-code:update', '/api/erp/basedata/reason-codes/{id}',     'PUT',    1338),
 (132019, '原因码删除',     'md:reason-code:delete', '/api/erp/basedata/reason-codes/{id}',     'DELETE', 1339)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 绑定超管角色（role_id=1）：不绑则平台管理员自己也被 403（V11.466.0 口径）
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT 9810000 + row_number() OVER (ORDER BY p.id), 1, p.id, 1, now()
FROM sys_permission p
WHERE p.id BETWEEN 132000 AND 132019
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                  WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- ══════════════════════════════════════════════════════════════
-- 四、自检：只断言不变量，不断言行数快照
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_tables INTEGER;
    v_idx    INTEGER;
    v_perm   INTEGER;
    v_rp     INTEGER;
    v_tid    INTEGER;
BEGIN
    -- 1) 5 张表都存在
    SELECT COUNT(*) INTO v_tables FROM information_schema.tables
     WHERE table_name IN ('bas_currency','bas_exchange_rate','bas_tax_code','bas_cost_center','bas_reason_code');
    IF v_tables <> 5 THEN
        RAISE EXCEPTION '自检失败：基础档案表只建了 % 张（期望 5）', v_tables;
    END IF;

    -- 2) 5 张表都带 tenant_id（租户口径：带列 = 由拦截器自动过滤，不进忽略清单）
    SELECT COUNT(*) INTO v_tid FROM information_schema.columns
     WHERE column_name = 'tenant_id'
       AND table_name IN ('bas_currency','bas_exchange_rate','bas_tax_code','bas_cost_center','bas_reason_code');
    IF v_tid <> 5 THEN
        RAISE EXCEPTION '自检失败：只有 % 张表带 tenant_id（期望 5）', v_tid;
    END IF;

    -- 3) 10 个索引都在（5 部分唯一 + 5 普通）
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE indexname IN ('uk_bas_currency_tenant_code','uk_bas_exchange_rate_natural',
                         'uk_bas_tax_code_tenant_code','uk_bas_cost_center_tenant_code',
                         'uk_bas_reason_code_tenant_code','idx_bas_currency_status',
                         'idx_bas_exchange_rate_lookup','idx_bas_tax_code_status',
                         'idx_bas_cost_center_parent','idx_bas_reason_code_category');
    IF v_idx <> 10 THEN
        RAISE EXCEPTION '自检失败：基础档案索引只建了 % 个（期望 10）', v_idx;
    END IF;

    -- 4) 20 个权限码在库且归属 master-data
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE deleted = 0 AND module_code = 'master-data'
       AND permission_code IN ('md:currency:list','md:currency:create','md:currency:update','md:currency:delete',
                               'md:exchange-rate:list','md:exchange-rate:create','md:exchange-rate:update','md:exchange-rate:delete',
                               'md:tax-code:list','md:tax-code:create','md:tax-code:update','md:tax-code:delete',
                               'md:cost-center:list','md:cost-center:create','md:cost-center:update','md:cost-center:delete',
                               'md:reason-code:list','md:reason-code:create','md:reason-code:update','md:reason-code:delete');
    IF v_perm <> 20 THEN
        RAISE EXCEPTION '自检失败：基础档案权限码只入库 % 个（期望 20）', v_perm;
    END IF;

    -- 5) 权限码已绑定超管角色（否则平台管理员自己点不了）
    SELECT COUNT(*) INTO v_rp
      FROM sys_role_permission rp
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE rp.role_id = 1 AND p.id BETWEEN 132000 AND 132019;
    IF v_rp <> 20 THEN
        RAISE EXCEPTION '自检失败：仅 %/20 个基础档案权限码绑定了超管角色', v_rp;
    END IF;

    RAISE NOTICE 'V11.615.0 自检通过：基础档案 5 表（均带 tenant_id）+ 10 索引 + 20 权限码（已绑超管）';
END $$;
