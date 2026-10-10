-- ============================================================
-- D1 · 采纳方案 B 的第一步 B-1：**结构化**定价规则引擎（建表）
--
-- ## 本迁移范围（只建表 + 权限码，不含任何数据）
--   新建 4 张表并**保持全部为空**：
--     · pricing_rule            规则主表（结构化规则头：动作 + 优先级 + 有效期）
--     · pricing_rule_target     适用范围（客户/客户等级/分组/商品/分类/品牌/渠道/区域）
--     · pricing_rule_condition  结构化条件行（字段 / 运算符 / 值，AND 语义）
--     · pricing_rule_log        命中审计（可采样，默认关闭落库）
--
-- ## ⚠️ 本批**不迁移**现有折扣（重要，勿被"顺手"改掉线上价）
--   设计书写了「把现有客户等级折扣 / 业务默认价迁移为规则」。**本批明确不做**：
--   迁移会**静默改写线上成交价**（同一客户等级折扣从"取价链路第 2 段"变成"规则命中"，
--   口径看似等价、实则在并行规则/取低/取高策略下结果可能不同），必须**单独评审**：
--     · 谁在跑这些折扣（客户档案 / 客户等级折扣表 / 业务默认价 各自口径）；
--     · 迁成规则后取低价策略是否会与价格记忆/客户指定价叠加出更低价；
--     · 灰度与回滚口径。
--   ⇒ 因此 `pricing_rule` 迁移后**初始为空**：规则表为空时引擎对现价零影响。
--   ⇒ 若有人后续要迁移，请另起迁移脚本并在评审中逐条核对，**不要**在本脚本追加 INSERT。
--
-- ## 结构化而非表达式（B-2 明确不做）
--   引擎只做「结构化条件 + 有限动作枚举」，**不引入任何表达式/脚本求值**：
--   条件限定 field ∈ QTY/AMOUNT/DATE/WEEKDAY，operator ∈ >=/<=/>/</=/IN/BETWEEN；
--   动作限定 FIXED_PRICE / DISCOUNT_RATE / DISCOUNT_AMOUNT / MARKUP / ROUND。
--   表达式方案（B-2）延后，届时须单独评估注入面与可维护性。
--
-- ## 租户口径
--   4 张表**都带 tenant_id** 且**不**登记进
--   `MyBatisPlusConfig.isTenantIgnoredTable` —— 由租户拦截器按会话租户自动过滤
--   （与同域 erp_price_memory / erp_pricing_rule_config 一致）。
--
-- ## 编码唯一性
--   逻辑删除语义下用**部分唯一索引**（WHERE deleted = 0），范式见 V11.584.0 / V11.615.0。
--
-- ## 权限码
--   5 个 `pricing:rule:*` 码（list/create/update/delete/check），模块沿用定价域既有
--   口径（V11.466.0 未写 module_code，本批保持一致）。除插 sys_permission 外
--   **必须绑定超管角色**（sys_role_permission, role_id=1），否则平台管理员自己点不了。
--
-- 【回滚】
--   DELETE FROM sys_role_permission WHERE permission_id BETWEEN 133000 AND 133004;
--   DELETE FROM sys_permission     WHERE id BETWEEN 133000 AND 133004;
--   DROP TABLE IF EXISTS pricing_rule_log, pricing_rule_condition,
--                        pricing_rule_target, pricing_rule;
-- ============================================================

-- ══════════════════════════════════════════════════════════════
-- 一、建表
-- ══════════════════════════════════════════════════════════════

-- 1) 规则主表
CREATE TABLE IF NOT EXISTS pricing_rule (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT        DEFAULT 1,
    code            VARCHAR(64)   NOT NULL,
    name            VARCHAR(200)  NOT NULL,
    biz_type        VARCHAR(16)   NOT NULL DEFAULT 'SALE',
    priority        INTEGER       DEFAULT 0,
    effective_from  TIMESTAMP,
    effective_to    TIMESTAMP,
    stop_on_match   INTEGER       DEFAULT 0,
    action_type     VARCHAR(32)   NOT NULL,
    action_value    NUMERIC(18,4),
    status          INTEGER       DEFAULT 1,
    sort_no         INTEGER       DEFAULT 0,
    remark          VARCHAR(500),
    deleted         INTEGER       DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP     DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  pricing_rule                 IS '结构化定价规则主表（B-1；表为空时引擎对现价零影响；不迁移现有折扣）';
COMMENT ON COLUMN pricing_rule.tenant_id       IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN pricing_rule.code            IS '规则编码（租户内唯一，未删行）';
COMMENT ON COLUMN pricing_rule.name            IS '规则名称（命中来源展示文案）';
COMMENT ON COLUMN pricing_rule.biz_type        IS '业务类型：SALE 销售 / RETAIL 零售 / PURCHASE 采购';
COMMENT ON COLUMN pricing_rule.priority        IS '同级优先级，数值越大越优先';
COMMENT ON COLUMN pricing_rule.effective_from  IS '生效起始时间（含）；为空表示不设下限';
COMMENT ON COLUMN pricing_rule.effective_to    IS '生效截止时间（含）；为空表示不设上限';
COMMENT ON COLUMN pricing_rule.stop_on_match   IS '命中即短路：1 命中后不再看其它规则（最先命中）；0 参与取价策略';
COMMENT ON COLUMN pricing_rule.action_type     IS '动作类型：FIXED_PRICE 固定价 / DISCOUNT_RATE 折扣率 / DISCOUNT_AMOUNT 直减额 / MARKUP 加价率 / ROUND 取整';
COMMENT ON COLUMN pricing_rule.action_value    IS '动作参数：固定价金额 / 折扣率百分数 / 直减金额 / 加价率百分数 / 取整步长；FIXED_PRICE 外均为相对基准价';
COMMENT ON COLUMN pricing_rule.status          IS '状态：1 启用 / 0 停用';
COMMENT ON COLUMN pricing_rule.sort_no         IS '并列兜底排序号，越小越优先';
COMMENT ON COLUMN pricing_rule.remark          IS '备注';
COMMENT ON COLUMN pricing_rule.deleted         IS '逻辑删除：0 未删 / 1 已删';

CREATE UNIQUE INDEX IF NOT EXISTS uk_pricing_rule_tenant_code
    ON pricing_rule (tenant_id, code) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_pricing_rule_lookup
    ON pricing_rule (tenant_id, biz_type, status, deleted);

-- 2) 适用范围
CREATE TABLE IF NOT EXISTS pricing_rule_target (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT       DEFAULT 1,
    rule_id       BIGINT       NOT NULL,
    target_type   VARCHAR(32)  NOT NULL,
    target_value  VARCHAR(128) NOT NULL,
    deleted       INTEGER      DEFAULT 0,
    create_time   TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  pricing_rule_target              IS '定价规则适用范围（同一规则多行 OR 语义；无行=通用）';
COMMENT ON COLUMN pricing_rule_target.tenant_id    IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN pricing_rule_target.rule_id      IS '所属规则 id（pricing_rule.id）';
COMMENT ON COLUMN pricing_rule_target.target_type  IS '范围类型：CUSTOMER/CUSTOMER_GRADE/CUSTOMER_GROUP/PRODUCT/PRODUCT_CATEGORY/BRAND/CHANNEL/REGION';
COMMENT ON COLUMN pricing_rule_target.target_value IS '范围取值（客户/商品/分类 id 或等级/分组/品牌/渠道/区域名称）';
COMMENT ON COLUMN pricing_rule_target.deleted      IS '逻辑删除：0 未删 / 1 已删';

CREATE INDEX IF NOT EXISTS idx_pricing_rule_target_rule
    ON pricing_rule_target (rule_id) WHERE deleted = 0;

-- 3) 结构化条件行
CREATE TABLE IF NOT EXISTS pricing_rule_condition (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT       DEFAULT 1,
    rule_id       BIGINT       NOT NULL,
    field         VARCHAR(32)  NOT NULL,
    operator      VARCHAR(16)  NOT NULL,
    value         VARCHAR(255),
    value2        VARCHAR(255),
    deleted       INTEGER      DEFAULT 0,
    create_time   TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  pricing_rule_condition            IS '定价规则结构化条件行（同一规则多行 AND 语义；无行=无条件）';
COMMENT ON COLUMN pricing_rule_condition.tenant_id  IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN pricing_rule_condition.rule_id    IS '所属规则 id（pricing_rule.id）';
COMMENT ON COLUMN pricing_rule_condition.field      IS '条件字段：QTY 数量 / AMOUNT 金额 / DATE 业务日期 / WEEKDAY 星期(1=周一)';
COMMENT ON COLUMN pricing_rule_condition.operator   IS '运算符：>= / <= / > / < / = / IN / BETWEEN';
COMMENT ON COLUMN pricing_rule_condition.value      IS '比较值（IN 为逗号分隔列表；BETWEEN 为区间下界）';
COMMENT ON COLUMN pricing_rule_condition.value2     IS 'BETWEEN 区间上界，其它运算符为空';
COMMENT ON COLUMN pricing_rule_condition.deleted    IS '逻辑删除：0 未删 / 1 已删';

CREATE INDEX IF NOT EXISTS idx_pricing_rule_condition_rule
    ON pricing_rule_condition (rule_id) WHERE deleted = 0;

-- 4) 命中审计（可采样，默认关闭落库）
CREATE TABLE IF NOT EXISTS pricing_rule_log (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT        DEFAULT 1,
    rule_id       BIGINT,
    rule_code     VARCHAR(64),
    product_id    BIGINT,
    customer_id   BIGINT,
    biz_type      VARCHAR(16),
    quantity      NUMERIC(18,4),
    base_price    NUMERIC(18,4),
    final_price   NUMERIC(18,4),
    action_type   VARCHAR(32),
    action_value  NUMERIC(18,4),
    hit_result    VARCHAR(16),
    source_text   VARCHAR(255),
    create_time   TIMESTAMP     DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  pricing_rule_log              IS '定价规则命中审计（按 log-sample-rate 采样；默认关闭，避免热路径写放大）';
COMMENT ON COLUMN pricing_rule_log.tenant_id    IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN pricing_rule_log.rule_id      IS '命中规则 id；未命中为空';
COMMENT ON COLUMN pricing_rule_log.rule_code    IS '命中规则编码快照';
COMMENT ON COLUMN pricing_rule_log.base_price   IS '基准价快照（业务默认商品价口径）';
COMMENT ON COLUMN pricing_rule_log.final_price  IS '规则计算后的单价快照';
COMMENT ON COLUMN pricing_rule_log.action_type  IS '动作类型快照';
COMMENT ON COLUMN pricing_rule_log.action_value IS '动作参数快照';
COMMENT ON COLUMN pricing_rule_log.hit_result   IS '结果：HIT 命中 / MISS 未命中（采样开启时也记录未命中）';
COMMENT ON COLUMN pricing_rule_log.source_text  IS '说明文案（规则名 / 未命中原因）';

CREATE INDEX IF NOT EXISTS idx_pricing_rule_log_rule
    ON pricing_rule_log (rule_id);
CREATE INDEX IF NOT EXISTS idx_pricing_rule_log_time
    ON pricing_rule_log (create_time DESC);

-- ══════════════════════════════════════════════════════════════
-- 二、权限码（5 个）+ 绑定超管角色
--   id 号段 133000~133004（实测 133xxx 空闲；132xxx 已被 V11.615.0 占用），
--   角色关联 9820000 起（实测空闲）。
-- ══════════════════════════════════════════════════════════════
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type,
                            api_path, method, sort, visible, status)
SELECT v.id, 0, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0
FROM (VALUES
 (133000, '定价规则查询', 'pricing:rule:list',   '/api/erp/pricing/rules/page',          'GET',    1400),
 (133001, '定价规则新增', 'pricing:rule:create', '/api/erp/pricing/rules',               'POST',   1401),
 (133002, '定价规则编辑', 'pricing:rule:update', '/api/erp/pricing/rules/{id}',          'PUT',    1402),
 (133003, '定价规则删除', 'pricing:rule:delete', '/api/erp/pricing/rules/{id}',          'DELETE', 1403),
 (133004, '定价规则冲突预检', 'pricing:rule:check', '/api/erp/pricing/rules/conflict-check', 'POST', 1404)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 绑定超管角色（role_id=1）：不绑则平台管理员自己也被 403（V11.466.0 口径）
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT 9820000 + row_number() OVER (ORDER BY p.id), 1, p.id, 1, now()
FROM sys_permission p
WHERE p.id BETWEEN 133000 AND 133004
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                  WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- ══════════════════════════════════════════════════════════════
-- 三、自检：只断言不变量，不断言行数快照
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_tables INTEGER;
    v_tid    INTEGER;
    v_idx    INTEGER;
    v_perm   INTEGER;
    v_rp     INTEGER;
    v_rows   BIGINT;
BEGIN
    -- 1) 4 张表都存在
    SELECT COUNT(*) INTO v_tables FROM information_schema.tables
     WHERE table_name IN ('pricing_rule','pricing_rule_target',
                          'pricing_rule_condition','pricing_rule_log');
    IF v_tables <> 4 THEN
        RAISE EXCEPTION '自检失败：定价规则表只建了 % 张（期望 4）', v_tables;
    END IF;

    -- 2) 4 张表都带 tenant_id（带列 = 由拦截器自动过滤，不进忽略清单）
    SELECT COUNT(*) INTO v_tid FROM information_schema.columns
     WHERE column_name = 'tenant_id'
       AND table_name IN ('pricing_rule','pricing_rule_target',
                          'pricing_rule_condition','pricing_rule_log');
    IF v_tid <> 4 THEN
        RAISE EXCEPTION '自检失败：只有 % 张定价规则表带 tenant_id（期望 4）', v_tid;
    END IF;

    -- 3) 6 个索引都在（1 部分唯一 + 4 普通 + 1 时间）
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE indexname IN ('uk_pricing_rule_tenant_code','idx_pricing_rule_lookup',
                         'idx_pricing_rule_target_rule','idx_pricing_rule_condition_rule',
                         'idx_pricing_rule_log_rule','idx_pricing_rule_log_time');
    IF v_idx <> 6 THEN
        RAISE EXCEPTION '自检失败：定价规则索引只建了 % 个（期望 6）', v_idx;
    END IF;

    -- 4) 5 个权限码在库
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE deleted = 0
       AND permission_code IN ('pricing:rule:list','pricing:rule:create','pricing:rule:update',
                               'pricing:rule:delete','pricing:rule:check');
    IF v_perm <> 5 THEN
        RAISE EXCEPTION '自检失败：定价规则权限码只入库 % 个（期望 5）', v_perm;
    END IF;

    -- 5) 权限码已绑定超管角色
    SELECT COUNT(*) INTO v_rp
      FROM sys_role_permission rp
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE rp.role_id = 1 AND p.id BETWEEN 133000 AND 133004;
    IF v_rp <> 5 THEN
        RAISE EXCEPTION '自检失败：仅 %/5 个定价规则权限码绑定了超管角色', v_rp;
    END IF;

    -- 6) 规则表必须为空：迁移不得顺手把现有折扣搬进来（见文件头说明）
    SELECT COUNT(*) INTO v_rows FROM pricing_rule;
    IF v_rows <> 0 THEN
        RAISE EXCEPTION '自检失败：pricing_rule 应初始为空，实有 % 行（不得在本批迁移现有折扣）', v_rows;
    END IF;

    RAISE NOTICE 'V11.618.0 自检通过：定价规则 4 表（均带 tenant_id，规则表为空）+ 6 索引 + 5 权限码（已绑超管）';
END $$;
