-- ══════════════════════════════════════════════════════════════════════════════
-- 记账科目映射表：把「写死在代码里的科目码」放出来按租户配置
--
-- ── 问题（docs/财务总账与工作台口径-问题清单-20261015.md §三）──────────────
--   本仓不存在「单据类型 → 科目」的规则表（全仓无 VoucherRule / AccountingRule），
--   科目是**硬编码字符串**散在五个业财集成服务里：
--     · SalesAccountingService     1122 应收 / 6001 收入 / 6401 成本 / 1405 库存商品
--     · PurchaseAccountingService  1403 存货 / 2202 应付
--     · PaymentAccountingService   1002 银行 / 1122 / 2202 / 2203 预收 / 1123 预付
--     · ExpenseAccountingService   6602 管理费用(兜底) / 2241 其他应付款
--     · FixedAssetAccountingService 6604 折旧费 / 1602 累计折旧
--   换一套会计科目表（不同行业、不同租户的科目体系本就不同）就得改代码发版。
--
-- ── 口径 ─────────────────────────────────────────────────────────────────
--   · `role_key` 是**稳定的英文标识**（见 AccountingSubjectRole），中文名只用于显示，
--     改名不影响已有配置。
--   · `tenant_id = 0` 是**全局默认行**（与 sys_config 同一口径：平台级定义，不属任何租户），
--     本迁移按改造前代码里的字面量播种；租户行覆盖全局行。
--   · 解析优先级 = 租户行 → 全局行(0) → **代码默认值**。最后一层回落是刻意留的：
--     配置表被清空/迁移没跑/租户恢复过默认，都不该让单据记不了账 —— 回落值就是改造前
--     写死的那个，结果与改造前完全一致。
--   · ⚠️ 读路径**必须绕过多租户插件**：本表有 tenant_id，插件会给查询注入
--     `tenant_id = <会话租户>`，于是 tenant_id = 0 的全局行永远读不到（sys_config 的 P0 同型）。
--     故 AccountingSubjectMapMapper 每条 SQL 都 @InterceptorIgnore + 自己写 tenant_id IN (0, ?)。
--
-- ── 权限码 ───────────────────────────────────────────────────────────────
--   新增 2 个码（finance:subject-map:list / :update）并同时补齐**四处**授予，
--   否则就是本仓反复出现六次的同一形态缺陷「码只授超管 ⇒ 非超管打开该页 403」：
--     ① 平台超管（role_id = 1）
--     ② 全部 TENANT_ADMIN 角色（含系统租户模板 + 各已开通租户）
--     ③ 全部 FINANCE_MANAGER 角色（财务主管 = 这套配置的归属岗）
--     ④ 岗位模板 PRESET_MANAGER / PRESET_FINANCE 的 permission_config
--        （模板存的是**权限 id 数组**，是迁移执行时按谓词 json_agg 出来的**快照** ——
--          不补这一处，以后「套用财务岗模板」建出来的角色照样没有这个码）
--
-- ── 幂等 ─────────────────────────────────────────────────────────────────
--   建库表用 IF NOT EXISTS；播种按 (tenant_id, role_key) 判重；权限码按 permission_code 判重；
--   授权按 (role_id, permission_id) 判重；主键一律「当前 MAX(id) + ROW_NUMBER()」动态生成，
--   **不硬编码 id**（本仓已多次踩硬编码 id 撞主键，见 V11.528.0 / V11.534.0 的说明）。
--   本表与 sys_permission / sys_role_permission **都没有序列**，无需 setval。
--
-- ── 回滚 ─────────────────────────────────────────────────────────────────
--   DELETE FROM sys_role_permission WHERE permission_id IN
--     (SELECT id FROM sys_permission WHERE permission_code LIKE 'finance:subject-map:%');
--   DELETE FROM sys_permission WHERE permission_code LIKE 'finance:subject-map:%';
--   DROP TABLE IF EXISTS finance_accounting_subject_map;
--   （模板 permission_config 的回滚需手工去掉这两个 id）
--
-- ── 自检口径 ─────────────────────────────────────────────────────────────
--   只断言**不变量**（13 个记账角色各有且仅有一条全局默认行 / 2 个权限码在库 /
--   每个 TENANT_ADMIN 与 FINANCE_MANAGER 都持有这两个码），不断言"条数=某个数字"
--   这类快照（血泪教训 flyway-selfcheck-no-snapshot-assert）。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── 一、建表 ──────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS finance_accounting_subject_map (
    id            BIGINT       NOT NULL,
    tenant_id     BIGINT       NOT NULL DEFAULT 0,
    role_key      VARCHAR(64)  NOT NULL,
    subject_code  VARCHAR(32)  NOT NULL,
    remark        VARCHAR(255),
    enabled       INTEGER      NOT NULL DEFAULT 1,
    deleted       INTEGER      NOT NULL DEFAULT 0,
    create_time   TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    create_by     BIGINT,
    update_by     BIGINT,
    PRIMARY KEY (id)
);

COMMENT ON TABLE  finance_accounting_subject_map IS '记账科目映射：业财集成的记账角色 → 会计科目码（tenant_id=0 为全局默认行）';
COMMENT ON COLUMN finance_accounting_subject_map.role_key IS '记账角色标识，见 AccountingSubjectRole.getKey()';
COMMENT ON COLUMN finance_accounting_subject_map.subject_code IS '会计科目编码，指向 finance_account_subject.subject_code';
COMMENT ON COLUMN finance_accounting_subject_map.tenant_id IS '0=平台全局默认；≥2=租户覆盖行';
COMMENT ON COLUMN finance_accounting_subject_map.enabled IS '1 启用 0 停用；停用等同未配置，回落默认';

-- 一个租户一个角色只能有一行有效配置（软删行不参与）
CREATE UNIQUE INDEX IF NOT EXISTS uk_finance_accounting_subject_map
    ON finance_accounting_subject_map (tenant_id, role_key)
    WHERE deleted = 0;

-- ── 二、播种全局默认行（值 = 改造前代码里的字面量，逐个取自 setSubjectCode 调用点）──
INSERT INTO finance_accounting_subject_map
    (id, tenant_id, role_key, subject_code, remark, enabled, deleted, create_time, update_time)
SELECT (SELECT COALESCE(MAX(id), 0) FROM finance_accounting_subject_map)
           + ROW_NUMBER() OVER (ORDER BY v.role_key),
       0, v.role_key, v.subject_code, v.remark, 1, 0, now(), now()
FROM (VALUES
    ('accounts_receivable',     '1122', '销售出库、销售退货：往来科目行（挂客户辅助核算）'),
    ('main_revenue',            '6001', '销售出库：确认收入'),
    ('cost_of_sales',           '6401', '销售出库：结转销售成本；退货时反向转回'),
    ('inventory_sales',         '1405', '销售出库成本段的贷方；退货时反向转回'),
    ('inventory_purchase',      '1403', '采购入库：借记存货；采购退货时反向冲减'),
    ('accounts_payable',        '2202', '采购入库：贷记应付；付款、采购退货冲减'),
    ('bank_deposit',            '1002', '收付款单的资金侧（默认银行存款，票据/现金账户可另配）'),
    ('advance_receipt',         '2203', '预收款单：贷记预收（负债，不是应收账款）'),
    ('prepayment',              '1123', '预付款单：借记预付（资产）'),
    ('default_expense',         '6602', '费用单明细未指定费用项时的借方兜底'),
    ('other_payable',           '2241', '费用单：贷记其他应付款'),
    ('depreciation_expense',    '6604', '固定资产计提折旧：借记折旧费'),
    ('accumulated_depreciation','1602', '固定资产计提折旧：贷记累计折旧（备抵科目）')
) AS v(role_key, subject_code, remark)
WHERE NOT EXISTS (
    SELECT 1 FROM finance_accounting_subject_map m
    WHERE m.tenant_id = 0 AND m.role_key = v.role_key AND m.deleted = 0
);

-- ── 三、权限码（module_code 归 finance；sys_module_permission 里 'finance:' 前缀已登记）──
INSERT INTO sys_permission
    (id, tenant_id, parent_id, deleted, create_time, update_time,
     permission_name, permission_code, permission_type, api_path, method, sort, visible, status,
     module_code, remark)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_permission)
           + ROW_NUMBER() OVER (ORDER BY v.permission_code),
       0, 0, 0, now(), now(),
       v.permission_name, v.permission_code, 3, v.api_path, v.method, v.sort, 1, 0,
       'finance', v.remark
FROM (VALUES
    ('记账科目设置查询', 'finance:subject-map:list',
     '/api/erp/finance/accounting-subject-map/list', 'GET', 1216,
     '业财集成的业务角色 → 会计科目映射：查询当前生效科目'),
    ('记账科目设置保存', 'finance:subject-map:update',
     '/api/erp/finance/accounting-subject-map', 'PUT', 1217,
     '业财集成的业务角色 → 会计科目映射：保存/恢复默认')
) AS v(permission_name, permission_code, api_path, method, sort, remark)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_permission p
    WHERE p.permission_code = v.permission_code AND p.deleted = 0
);

-- ── 四、授予（四处，缺一处就是「非超管 403」那类缺陷）──────────────────────

-- ① 平台超管（与 V11.463.0 同写法）
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission)
           + ROW_NUMBER() OVER (ORDER BY p.id),
       1, p.id, 1, now()
FROM sys_permission p
WHERE p.permission_code LIKE 'finance:subject-map:%'
  AND p.deleted = 0
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_permission rp
      WHERE rp.role_id = 1 AND rp.permission_id = p.id
  );

-- ② 全部 TENANT_ADMIN（系统租户的模板角色 + 各已开通租户自己的）
-- ③ 全部 FINANCE_MANAGER（财务主管 = 这套配置的归属岗）
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission)
           + ROW_NUMBER() OVER (ORDER BY r.id, p.id),
       r.id, p.id, r.tenant_id, now()
FROM sys_role r
CROSS JOIN sys_permission p
WHERE r.role_code IN ('TENANT_ADMIN', 'FINANCE_MANAGER')
  AND r.deleted = 0
  AND p.deleted = 0
  AND p.permission_code LIKE 'finance:subject-map:%'
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_permission rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- ④ 岗位模板：permission_config 是**权限 id 数组的快照**（V11.456.0 记过这一点），
--    不补这一处则「以后套用模板建的角色」拿不到新码。判据与 V11.630.0 的构成口径一致：
--    店长 = 全部租户级；财务 = FINANCE_ACCOUNTANT 口径（含 finance: 域）。
UPDATE sys_permission_template t
SET permission_config = sub.codes,
    update_time = now()
FROM (
    SELECT tpl.id AS tpl_id,
           to_jsonb(array_agg(DISTINCT x ORDER BY x))::text AS codes
    FROM sys_permission_template tpl
    CROSS JOIN LATERAL (
        SELECT jsonb_array_elements_text(tpl.permission_config::jsonb)::bigint AS x
        UNION
        SELECT p.id FROM sys_permission p
        WHERE p.permission_code LIKE 'finance:subject-map:%' AND p.deleted = 0
    ) merged
    WHERE tpl.template_code IN ('PRESET_MANAGER', 'PRESET_FINANCE')
      AND tpl.deleted = 0
      AND tpl.permission_config IS NOT NULL
    GROUP BY tpl.id
) sub
WHERE t.id = sub.tpl_id
  AND t.permission_config <> sub.codes;

-- ── 五、自检（只断言不变量）────────────────────────────────────────────────
DO $$
DECLARE
    missing_role text;
    perm_count   integer;
    bad_role     text;
    tpl_missing  text;
BEGIN
    -- 1) 13 个记账角色都必须有且仅有一条全局默认行
    SELECT string_agg(r.role_key, ', ') INTO missing_role
    FROM (VALUES
        ('accounts_receivable'), ('main_revenue'), ('cost_of_sales'), ('inventory_sales'),
        ('inventory_purchase'), ('accounts_payable'), ('bank_deposit'), ('advance_receipt'),
        ('prepayment'), ('default_expense'), ('other_payable'),
        ('depreciation_expense'), ('accumulated_depreciation')
    ) AS r(role_key)
    WHERE (SELECT count(*) FROM finance_accounting_subject_map m
           WHERE m.tenant_id = 0 AND m.role_key = r.role_key AND m.deleted = 0) <> 1;

    IF missing_role IS NOT NULL THEN
        RAISE EXCEPTION '记账科目映射全局默认行缺失或重复：%', missing_role;
    END IF;

    -- 2) 两个权限码都在库
    SELECT count(*) INTO perm_count
    FROM sys_permission WHERE permission_code LIKE 'finance:subject-map:%' AND deleted = 0;
    IF perm_count <> 2 THEN
        RAISE EXCEPTION 'finance:subject-map 权限码数量不对：期望 2，实得 %', perm_count;
    END IF;

    -- 3) 每个 TENANT_ADMIN / FINANCE_MANAGER 都持有这两个码（否则又是「只授超管」那类缺陷）
    SELECT string_agg(r.tenant_id::text || '/' || r.role_code, ', ') INTO bad_role
    FROM sys_role r
    WHERE r.role_code IN ('TENANT_ADMIN', 'FINANCE_MANAGER') AND r.deleted = 0
      AND (SELECT count(*) FROM sys_role_permission rp
           JOIN sys_permission p ON p.id = rp.permission_id
           WHERE rp.role_id = r.id AND p.permission_code LIKE 'finance:subject-map:%'
             AND p.deleted = 0) < 2;

    IF bad_role IS NOT NULL THEN
        RAISE EXCEPTION '记账科目设置授权不完整（应各持 2 个码）：%', bad_role;
    END IF;

    -- 4) 岗位模板若存在，必须已包含新码（模板不存在则跳过 —— 老库还没跑 V11.630.0）
    SELECT string_agg(tpl.template_code, ', ') INTO tpl_missing
    FROM sys_permission_template tpl
    WHERE tpl.template_code IN ('PRESET_MANAGER', 'PRESET_FINANCE')
      AND tpl.deleted = 0
      AND tpl.permission_config IS NOT NULL
      AND NOT (tpl.permission_config::jsonb @> (
            SELECT jsonb_agg(p.id) FROM sys_permission p
            WHERE p.permission_code LIKE 'finance:subject-map:%' AND p.deleted = 0));

    IF tpl_missing IS NOT NULL THEN
        RAISE EXCEPTION '岗位模板未补全新权限码：%', tpl_missing;
    END IF;

    RAISE NOTICE '记账科目映射落地：13 个角色默认行 + % 个权限码（已授平台超管/租户管理员/财务主管/岗位模板）', perm_count;
END $$;
