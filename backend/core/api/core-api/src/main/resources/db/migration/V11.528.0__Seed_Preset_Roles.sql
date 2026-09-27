-- ══════════════════════════════════════════════════════════════════════════════
-- 预置（系统内置）角色：平台级 + 租户级（含 4 个财务岗责角色）
--
-- 本迁移把此前**只存在于开发库**的两份手工脚本固化为产品定义：
--   · tools/seed-preset-roles.sql         → 3 平台级 + 9 租户级预置角色
--   · tools/seed-finance-role-positions.sql → 4 个财务岗责角色（方案 B，职责分离 SoD）
-- 原脚本在本仓从未作为迁移执行过 ⇒ 换一台机器/换一个库时这些角色**根本不存在**，
-- 而「租户注册审批通过后自动落一套标准角色」（TenantRoleInitializer）又依赖它们当模板，
-- 结果就是「新租户一个角色都没有」且没有任何东西提示原因。故必须进迁移。
--
-- ── 设计依据（2026-09-27 调研业界成熟系统）─────────────────────────────────
--   · 金蝶：预置「系统角色」（超级管理员/总经理/部门经理/员工/出纳）+「业务角色」；
--           超级管理员权限不可修改
--   · 用友 U8/T6/T+：预置 账套主管 / CEO / 财务总监 / 销售主管 / 仓库主管 / 老板 …
--           （T+ 的「老板」权限不允许修改）
--   · Oracle：ORACLE_MAINTAINED = Y 的系统对象不得修改
--   · SAP：交付 SAP_BR_* 标准业务角色作为模板
--
-- ── 本仓的落法 ────────────────────────────────────────────────────────────
--   scope = 'PLATFORM' → 平台级角色（平台自己的员工用），**不复制给租户**
--   scope = 'TENANT'   → 租户级角色（每个租户开通时由 TenantRoleInitializer 复制一套）
--   is_system = 1      → 预置角色，**除系统级超级管理员外任何人不得修改/删除/停用**
--                        （保护逻辑在 SysRoleServiceImpl#assertNotPresetRole）
--
-- ── 两条硬规则（2026-09-27 修正，勿改）───────────────────────────────────
--   ① **租户级预置角色不得持有「平台专属模块」的权限码**。判据不写死前缀，而是查
--      sys_module_permission：凡是落在 module_code = 'system' 的权限前缀下的码，
--      对租户都没有意义 —— 系统模块按 V11.455.0 只开给系统租户，租户拿着这些码
--      只会被 ModuleEntitlementInterceptor 判成 403「模块未开通」，是纯噪音，
--      且一旦哪天误把 system 模块开给某租户，它们会立刻变成**真实的越权面**
--      （例：DATA_VIEWER 原本持有 system:tenant:view = 可看全部租户）。
--   ② **TENANT_ADMIN 必须持有全部 tenant-admin:* 权限族**。这是租户内员工/部门/岗位/
--      角色/权限管理的唯一入口（映射在 settings 模块，与「系统」模块无关）。
--      原脚本把 tenant-admin:% 一并排除了 ⇒ 租户管理员**连本租户的角色都建不了**
--      （实测：TENANT_ADMIN 持有 tenant-admin:* 共 0 条 / 全库 72 条），与产品口径
--      「租户管理员拥有租户内最高权限，可管理租户内员工与角色」直接冲突。
--
-- 幂等：角色按 (tenant_id, role_code) 判重；授权按 (role_id, permission_id) 判重。
--       主键用「当前 max(id) + row_number()」动态生成，**不要硬编码 id**
--       （本仓已两次踩硬编码 id 撞主键：V11.496.0 → sys_permission_pkey、
--        V11.512.0 → sys_role_permission_pkey）。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 平台级预置角色（平台自己的员工；不复制给租户）─────────────────────
INSERT INTO sys_role (id, tenant_id, role_code, role_name, role_type, scope, data_scope,
                      status, deleted, is_system, create_time, update_time, sort, remark)
SELECT v.id, 1, v.code, v.name, NULL, 'PLATFORM', 0, 0, 0, 1, now(), now(), v.sort, v.remark
FROM (VALUES
  (2200000000000000001::bigint, 'PLATFORM_OPS',     '平台运维',   10, '平台级：系统监控、调度任务、日志、模块与租户技术配置'),
  (2200000000000000002::bigint, 'PLATFORM_SUPPORT', '平台客服',   20, '平台级：只读查看租户与业务数据，用于支持排障'),
  (2200000000000000003::bigint, 'TENANT_MANAGER',   '租户管理员', 30, '平台级：租户生命周期、模块授权、租户配额管理')
) AS v(id, code, name, sort, remark)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role r WHERE r.tenant_id = 1 AND r.role_code = v.code AND r.deleted = 0
);

-- ── ② 租户级预置角色（9 个业务岗 + 4 个财务岗；租户开通时被整套复制）──────
INSERT INTO sys_role (id, tenant_id, role_code, role_name, role_type, scope, data_scope,
                      status, deleted, is_system, create_time, update_time, sort, remark)
SELECT v.id, 1, v.code, v.name, NULL, 'TENANT', 0, 0, 0, 1, now(), now(), v.sort, v.remark
FROM (VALUES
  (2300000000000000001::bigint, 'TENANT_ADMIN',     '租户管理员', 10,
   '租户内最高：可管理本租户全部业务，以及本租户的员工、部门、岗位、角色与权限'),
  (2300000000000000002::bigint, 'SALES_MANAGER',    '销售主管',   20, '销售与客户域：含审批'),
  (2300000000000000003::bigint, 'SALES_REP',        '销售员',     30, '销售域：制单与查看，不含审批'),
  (2300000000000000004::bigint, 'PURCHASE_MANAGER', '采购主管',   40, '采购与供应商域：含审批'),
  (2300000000000000005::bigint, 'PURCHASE_BUYER',   '采购员',     50, '采购域：制单与查看，不含审批'),
  (2300000000000000006::bigint, 'WAREHOUSE_KEEPER', '仓管员',     60, '仓储与库存域：收发货、盘点、调拨'),
  (2300000000000000007::bigint, 'HR_MANAGER',       '人事主管',   70, '人力资源域全部'),
  (2300000000000000008::bigint, 'CRM_AGENT',        '客服专员',   80, '客户域：建档、跟进、查看，不含审批'),
  (2300000000000000009::bigint, 'DATA_VIEWER',      '只读查看者', 90, '全模块只读：可查不可改'),
  (2100000000000000001::bigint, 'FINANCE_MANAGER',    '财务主管',   100,
   '财务域：审核/过账/对账/结账 + 只读；**不含制单**（职责分离：审批人 ≠ 制单人）'),
  (2100000000000000002::bigint, 'FINANCE_ACCOUNTANT', '会计',       110,
   '财务域：制单/修改/提交/删除 + 只读；**不含审批与过账**（职责分离：制单人 ≠ 审批人）'),
  (2100000000000000003::bigint, 'FINANCE_CASHIER',    '出纳',       120,
   '财务域：收付款、提存、资金流水的经办 + 只读；不含凭证审核（资金岗不得审凭证）'),
  (2100000000000000004::bigint, 'BUDGET_ADMIN',       '预算管理员', 130,
   '预算域：编制与执行 + 只读')
) AS v(id, code, name, sort, remark)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role r WHERE r.tenant_id = 1 AND r.role_code = v.code AND r.deleted = 0
);

-- ── ③ 固化：这 16 个角色一律标为预置（含此前手工建过、is_system 仍为 0 的行）──
UPDATE sys_role r
SET is_system = 1
WHERE r.tenant_id = 1
  AND r.deleted = 0
  AND r.role_code IN ('PLATFORM_OPS', 'PLATFORM_SUPPORT', 'TENANT_MANAGER',
                      'TENANT_ADMIN', 'SALES_MANAGER', 'SALES_REP', 'PURCHASE_MANAGER',
                      'PURCHASE_BUYER', 'WAREHOUSE_KEEPER', 'HR_MANAGER', 'CRM_AGENT',
                      'DATA_VIEWER', 'FINANCE_MANAGER', 'FINANCE_ACCOUNTANT',
                      'FINANCE_CASHIER', 'BUDGET_ADMIN')
  AND r.is_system IS DISTINCT FROM 1;

-- ── ④ 授权：平台级角色（平台自己的员工，可持有 system 域权限）────────────
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time, create_by)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission) + ROW_NUMBER() OVER (ORDER BY r.id, p.id),
       r.id, p.id, 1, now(), 1
FROM sys_role r CROSS JOIN sys_permission p
WHERE r.deleted = 0 AND p.deleted = 0
  AND r.role_code IN ('PLATFORM_OPS', 'PLATFORM_SUPPORT', 'TENANT_MANAGER')
  AND (
        (r.role_code = 'PLATFORM_OPS' AND p.permission_code LIKE 'system:%')
        OR (r.role_code = 'PLATFORM_SUPPORT' AND p.permission_code ~ ':(view|list|detail|export)$')
        OR (r.role_code = 'TENANT_MANAGER'
            AND (p.permission_code LIKE 'tenant:%' OR p.permission_code LIKE 'system:tenant%'
                 OR p.permission_code LIKE 'system:module%'))
      )
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission x WHERE x.role_id = r.id AND x.permission_id = p.id);

-- ── ⑤ 授权：租户级角色 ───────────────────────────────────────────────────
-- 「平台专属模块」判据（硬规则①）：命中 module_code = 'system' 的任一权限前缀即排除。
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time, create_by)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission) + ROW_NUMBER() OVER (ORDER BY r.id, p.id),
       r.id, p.id, 1, now(), 1
FROM sys_role r CROSS JOIN sys_permission p
WHERE r.deleted = 0
  AND p.deleted = 0
  AND r.tenant_id = 1
  AND r.role_code IN ('TENANT_ADMIN', 'SALES_MANAGER', 'SALES_REP', 'PURCHASE_MANAGER',
                      'PURCHASE_BUYER', 'WAREHOUSE_KEEPER', 'HR_MANAGER', 'CRM_AGENT',
                      'DATA_VIEWER', 'FINANCE_MANAGER', 'FINANCE_ACCOUNTANT',
                      'FINANCE_CASHIER', 'BUDGET_ADMIN')
  AND NOT EXISTS (
        SELECT 1 FROM sys_module_permission mp
        WHERE mp.module_code = 'system'
          AND p.permission_code LIKE mp.permission_prefix || '%'
      )
  AND (
        -- (a) 租户管理员：全部租户级权限（含 tenant-admin 族，硬规则②）
        r.role_code = 'TENANT_ADMIN'

        -- (b) 只读查看者：全模块只读
        OR (r.role_code = 'DATA_VIEWER' AND p.permission_code ~ ':(view|list|detail|export)$')

        -- (c) 销售主管：sale / crm 域全部（含审批）
        OR (r.role_code = 'SALES_MANAGER'
            AND (p.permission_code LIKE 'sale:%' OR p.permission_code LIKE 'crm:%'))

        -- (d) 销售员：sale 域制单+查看，不含审批类
        OR (r.role_code = 'SALES_REP' AND p.permission_code LIKE 'sale:%'
            AND p.permission_code !~ ':(approve|audit|post|reverse)$')

        -- (e) 采购主管：purchase / supplier 域全部（含审批）
        OR (r.role_code = 'PURCHASE_MANAGER'
            AND (p.permission_code LIKE 'purchase:%' OR p.permission_code LIKE 'supplier:%'))

        -- (f) 采购员：purchase 域制单+查看，不含审批类
        OR (r.role_code = 'PURCHASE_BUYER' AND p.permission_code LIKE 'purchase:%'
            AND p.permission_code !~ ':(approve|audit|post|reverse)$')

        -- (g) 仓管员：仓储/库存/WMS/商品档案
        OR (r.role_code = 'WAREHOUSE_KEEPER'
            AND (p.permission_code LIKE 'stock:%' OR p.permission_code LIKE 'wms:%'
                 OR p.permission_code LIKE 'product:%'))

        -- (h) 人事主管：hr 域全部
        OR (r.role_code = 'HR_MANAGER' AND p.permission_code LIKE 'hr:%')

        -- (i) 客服专员：crm 域制单+查看，不含审批类
        OR (r.role_code = 'CRM_AGENT' AND p.permission_code LIKE 'crm:%'
            AND p.permission_code !~ ':(approve|audit|post|reverse)$')

        -- (j)~(m) 财务四岗：限定在财务域，按岗责分离（SoD）
        OR (r.role_code IN ('FINANCE_MANAGER', 'FINANCE_ACCOUNTANT', 'FINANCE_CASHIER', 'BUDGET_ADMIN')
            AND (p.permission_code LIKE 'finance:%' OR p.permission_code LIKE 'receipt:%'
                 OR p.permission_code LIKE 'payment:%' OR p.permission_code LIKE 'budget:%')
            AND (
                  -- 通用只读类：四个岗位都给
                  p.permission_code ~ ':(view|list|detail|export)$'
                  -- 财务主管：审批 / 过账 / 对账 / 结账（不含制单）
                  OR (r.role_code = 'FINANCE_MANAGER'
                      AND p.permission_code ~ ':(approve|audit|post|reverse|reconcile|close|execute|check|handleDifference)$')
                  -- 会计：制单 / 修改 / 提交 / 删除（不含审批与过账）
                  OR (r.role_code = 'FINANCE_ACCOUNTANT'
                      AND p.permission_code ~ ':(create|update|submit|delete|edit)$')
                  -- 出纳：收付款与资金经办类（不含凭证审核）
                  OR (r.role_code = 'FINANCE_CASHIER'
                      AND p.permission_code ~ '^(finance|receipt|payment):(receipt|payment|cash-transfer|pre-receipt|pre-payment|capital-flow):'
                      AND p.permission_code ~ ':(create|update|submit|confirm|cancel)$')
                  -- 预算管理员：预算域全部动作
                  OR (r.role_code = 'BUDGET_ADMIN' AND p.permission_code LIKE 'budget:%')
            ))
      )
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission x WHERE x.role_id = r.id AND x.permission_id = p.id);

-- ── ⑥ 收回：租户级预置角色里**已经存在**的「平台专属模块」授权 ────────────
-- 这一步是给「已经按旧脚本手工执行过的库」做纠偏（例如 devdb：TENANT_ADMIN 曾按
-- 「除 system:% 外的全部权限」被授到 66 个 system 域码，DATA_VIEWER 被授到
-- system:tenant:view / system:module:view / system:tenant-module:view）。
-- 只动 scope = 'TENANT' 且 is_system = 1 的角色，不碰 SUPER_ADMIN 与平台级角色。
DELETE FROM sys_role_permission rp
USING sys_role r
WHERE rp.role_id = r.id
  AND r.deleted = 0
  AND r.is_system = 1
  AND r.scope = 'TENANT'
  AND EXISTS (
        SELECT 1 FROM sys_permission p
        JOIN sys_module_permission mp ON mp.module_code = 'system'
        WHERE p.id = rp.permission_id
          AND p.permission_code LIKE mp.permission_prefix || '%'
      );

-- ── ⑦ 自检（不通过则整个迁移回滚）────────────────────────────────────────
DO $$
DECLARE
    n_tenant_tpl   int;
    n_platform_tpl int;
    n_leak         int;
    n_ta_codes     int;
    n_ta_total     int;
    n_mgr_make     int;
    n_acc_approve  int;
BEGIN
    SELECT count(*) INTO n_tenant_tpl   FROM sys_role
     WHERE tenant_id = 1 AND deleted = 0 AND is_system = 1 AND scope = 'TENANT';
    SELECT count(*) INTO n_platform_tpl FROM sys_role
     WHERE tenant_id = 1 AND deleted = 0 AND is_system = 1 AND scope = 'PLATFORM';
    IF n_tenant_tpl <> 13 THEN
        RAISE EXCEPTION '租户级预置角色应为 13 个，实际 %', n_tenant_tpl;
    END IF;
    IF n_platform_tpl < 4 THEN   -- 3 个平台职能岗 + SUPER_ADMIN
        RAISE EXCEPTION '平台级预置角色应至少 4 个（含 SUPER_ADMIN），实际 %', n_platform_tpl;
    END IF;

    -- 7.1 硬规则①：租户级预置角色不得持有「系统」模块的权限码
    SELECT count(*) INTO n_leak
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
      JOIN sys_module_permission mp ON mp.module_code = 'system'
     WHERE r.deleted = 0 AND r.is_system = 1 AND r.scope = 'TENANT'
       AND p.permission_code LIKE mp.permission_prefix || '%';
    IF n_leak > 0 THEN
        RAISE EXCEPTION '租户级预置角色仍持有 % 条「系统」模块（平台专属）权限码', n_leak;
    END IF;

    -- 7.2 硬规则②：TENANT_ADMIN 必须覆盖全部 tenant-admin:* 权限族
    SELECT count(*) INTO n_ta_total FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'tenant-admin:%';
    SELECT count(*) INTO n_ta_codes
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.tenant_id = 1 AND r.deleted = 0 AND r.role_code = 'TENANT_ADMIN'
       AND p.permission_code LIKE 'tenant-admin:%';
    IF n_ta_codes <> n_ta_total THEN
        RAISE EXCEPTION 'TENANT_ADMIN 的 tenant-admin 族权限应为 % 条，实际 %', n_ta_total, n_ta_codes;
    END IF;

    -- 7.3 SoD：财务主管不得有制单类，会计不得有审批类
    SELECT count(*) INTO n_mgr_make
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.tenant_id = 1 AND r.deleted = 0 AND r.role_code = 'FINANCE_MANAGER'
       AND p.permission_code ~ ':(create|update|submit|delete|edit)$';
    IF n_mgr_make > 0 THEN
        RAISE EXCEPTION '职责分离被破坏：FINANCE_MANAGER（财务主管）持有 % 条制单类权限码', n_mgr_make;
    END IF;

    SELECT count(*) INTO n_acc_approve
      FROM sys_role r
      JOIN sys_role_permission rp ON rp.role_id = r.id
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE r.tenant_id = 1 AND r.deleted = 0 AND r.role_code = 'FINANCE_ACCOUNTANT'
       AND p.permission_code ~ ':(approve|audit|post|reverse)$';
    IF n_acc_approve > 0 THEN
        RAISE EXCEPTION '职责分离被破坏：FINANCE_ACCOUNTANT（会计）持有 % 条审批类权限码', n_acc_approve;
    END IF;

    RAISE NOTICE '预置角色种子就绪：租户级 % 个 / 平台级 % 个（含 SUPER_ADMIN）；TENANT_ADMIN 持有 tenant-admin 族 % 条',
        n_tenant_tpl, n_platform_tpl, n_ta_codes;
END $$;

-- ── 自检（人工查看）：预置角色清单与码数 ──────────────────────────────────
SELECT r.scope, r.role_code, r.role_name, r.is_system, COUNT(rp.id) AS codes
FROM sys_role r
LEFT JOIN sys_role_permission rp ON rp.role_id = r.id
WHERE r.tenant_id = 1 AND r.deleted = 0 AND r.is_system = 1
GROUP BY r.scope, r.role_code, r.role_name, r.is_system
ORDER BY r.scope, r.role_code;
