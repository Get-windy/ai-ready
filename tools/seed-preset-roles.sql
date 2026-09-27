-- 预置（系统内置）角色种子 —— 平台级 + 租户级
--
-- ── 设计依据（2026-09-27 调研业界成熟系统）─────────────────────────────────
--   · 金蝶：预置「系统角色」（超级管理员/总经理/部门经理/员工/出纳）+
--           「业务角色」（账套管理员/记账员/查看者/报税员）；超级管理员权限不可修改
--   · 用友 U8：预置 账套主管/预算主管/普通员工；T6：账套主管/CEO/财务总监/财务主管/销售主管/仓库主管；
--           T+：老板/销售/采购/库管（「老板」权限不允许修改）
--   · Oracle：ORACLE_MAINTAINED = Y 的系统对象不得修改
--   · SAP：交付 SAP_BR_* 标准业务角色作为模板
--
-- ── 本仓的落法 ────────────────────────────────────────────────────────────
--   scope = 'PLATFORM' → 平台级角色（平台自己的员工用）
--   scope = 'TENANT'   → 租户级角色（每个租户的超管分给自家员工）
--   is_system = 1      → 预置角色，**除系统级超级管理员外任何人不得修改/删除**
--                        （保护逻辑在 RoleServiceImpl.assertPresetRoleEditable）
--
--   注：本脚本只建「租户 1（系统租户）」的一套；多租户若要各自预置，
--       需在租户初始化流程里复制同一套（属产品设计，另行决定）。
--
-- 幂等：角色按 role_code 判重；授权按 (role_id, permission_id) 判重。可重复执行。
-- 用法：psql -h localhost -p 5432 -U devuser -d devdb -f tools/seed-preset-roles.sql

BEGIN;

-- ── ① 平台级预置角色 ─────────────────────────────────────────────────────
INSERT INTO sys_role (id, tenant_id, role_code, role_name, role_type, scope, data_scope,
                      status, deleted, is_system, create_time, update_time, sort, remark)
SELECT v.id, 1, v.code, v.name, NULL, 'PLATFORM', 0, 0, 0, 1, now(), now(), v.sort, v.remark
FROM (VALUES
  (2200000000000000001::bigint, 'PLATFORM_OPS',     '平台运维',   10, '平台级：系统监控、调度任务、日志、模块与租户技术配置'),
  (2200000000000000002::bigint, 'PLATFORM_SUPPORT', '平台客服',   20, '平台级：只读查看租户与业务数据，用于支持排障'),
  (2200000000000000003::bigint, 'TENANT_MANAGER',   '租户管理员', 30, '平台级：租户生命周期、模块授权、租户配额管理')
) AS v(id, code, name, sort, remark)
WHERE NOT EXISTS (SELECT 1 FROM sys_role r WHERE r.role_code = v.code AND r.deleted = 0);

-- ── ② 租户级预置角色 ─────────────────────────────────────────────────────
INSERT INTO sys_role (id, tenant_id, role_code, role_name, role_type, scope, data_scope,
                      status, deleted, is_system, create_time, update_time, sort, remark)
SELECT v.id, 1, v.code, v.name, NULL, 'TENANT', 0, 0, 0, 1, now(), now(), v.sort, v.remark
FROM (VALUES
  (2300000000000000001::bigint, 'TENANT_ADMIN',      '租户管理员', 10, '租户内最高：可管理本租户全部业务与员工角色'),
  (2300000000000000002::bigint, 'SALES_MANAGER',     '销售主管',   20, '销售与客户域：含审批'),
  (2300000000000000003::bigint, 'SALES_REP',         '销售员',     30, '销售域：制单与查看，不含审批'),
  (2300000000000000004::bigint, 'PURCHASE_MANAGER',  '采购主管',   40, '采购与供应商域：含审批'),
  (2300000000000000005::bigint, 'PURCHASE_BUYER',    '采购员',     50, '采购域：制单与查看，不含审批'),
  (2300000000000000006::bigint, 'WAREHOUSE_KEEPER',  '仓管员',     60, '仓储与库存域：收发货、盘点、调拨'),
  (2300000000000000007::bigint, 'HR_MANAGER',        '人事主管',   70, '人力资源域全部'),
  (2300000000000000008::bigint, 'CRM_AGENT',         '客服专员',   80, '客户域：建档、跟进、查看，不含审批'),
  (2300000000000000009::bigint, 'DATA_VIEWER',       '只读查看者', 90, '全模块只读：可查不可改')
) AS v(id, code, name, sort, remark)
WHERE NOT EXISTS (SELECT 1 FROM sys_role r WHERE r.role_code = v.code AND r.deleted = 0);

-- ── ③ 把此前已建的 4 个财务岗责角色也纳入「预置」保护 ─────────────────────
UPDATE sys_role SET is_system = 1
WHERE deleted = 0
  AND role_code IN ('FINANCE_MANAGER', 'FINANCE_ACCOUNTANT', 'FINANCE_CASHIER', 'BUDGET_ADMIN');

-- ── ④ 授权：平台侧角色 ───────────────────────────────────────────────────
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time, create_by)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission) + ROW_NUMBER() OVER (ORDER BY r.id, p.id),
       r.id, p.id, 1, now(), 1
FROM sys_role r CROSS JOIN sys_permission p
WHERE r.deleted = 0 AND p.deleted = 0
  AND r.role_code IN ('PLATFORM_OPS', 'PLATFORM_SUPPORT', 'TENANT_MANAGER')
  AND (
        -- (a) 平台运维：system 域全部动作
        (r.role_code = 'PLATFORM_OPS' AND p.permission_code LIKE 'system:%')
        -- (b) 平台客服：全模块只读
        OR (r.role_code = 'PLATFORM_SUPPORT'
            AND p.permission_code ~ ':(view|list|detail|export)$')
        -- (c) 租户管理员（平台侧）：租户与模块管理相关
        OR (r.role_code = 'TENANT_MANAGER'
            AND (p.permission_code LIKE 'tenant-admin:%' OR p.permission_code LIKE 'system:tenant%'
                 OR p.permission_code LIKE 'system:module%'))
      )
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission x WHERE x.role_id = r.id AND x.permission_id = p.id);

-- ── ⑤ 授权：租户侧角色 ───────────────────────────────────────────────────
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time, create_by)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission) + ROW_NUMBER() OVER (ORDER BY r.id, p.id),
       r.id, p.id, 1, now(), 1
FROM sys_role r CROSS JOIN sys_permission p
WHERE r.deleted = 0 AND p.deleted = 0
  AND r.role_code IN ('TENANT_ADMIN', 'SALES_MANAGER', 'SALES_REP', 'PURCHASE_MANAGER',
                      'PURCHASE_BUYER', 'WAREHOUSE_KEEPER', 'HR_MANAGER', 'CRM_AGENT', 'DATA_VIEWER')
  AND (
        -- (a) 租户管理员：除 system 域（平台专属）以外的全部租户级权限
        (r.role_code = 'TENANT_ADMIN' AND p.permission_code NOT LIKE 'system:%'
         AND p.permission_code NOT LIKE 'tenant-admin:%')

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
      )
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission x WHERE x.role_id = r.id AND x.permission_id = p.id);

COMMIT;

-- ── 自检：预置角色清单与码数 ──────────────────────────────────────────────
SELECT r.scope, r.role_code, r.role_name, r.is_system, COUNT(rp.id) AS codes
FROM sys_role r
LEFT JOIN sys_role_permission rp ON rp.role_id = r.id
WHERE r.deleted = 0 AND r.is_system = 1
GROUP BY r.scope, r.role_code, r.role_name, r.is_system
ORDER BY r.scope, r.role_code;
