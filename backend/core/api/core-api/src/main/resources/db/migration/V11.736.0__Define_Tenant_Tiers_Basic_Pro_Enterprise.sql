-- ══════════════════════════════════════════════════════════════════════════════
-- 租户档位 → 模块权限定稿（2026-12-04 用户口径）
--
--   基础版 basic：
--     没有 配送(dms) / 客户服务(crm) / 库内库位管理(wms) / 外链同步(sync) / AI(ai)；
--     其余标准业务模块（含营销 marketing）可用。
--   专业版 professional：
--     基础版 + 配送 + 客户服务 + WMS + 外链同步；**不能**使用 AI。
--   企业版 enterprise：
--     专业版 + AI（即除平台级 system 外的全部模块）。
--
-- 本次要补的三件事：
--   ① 新建 `ai` 模块（此前 AI 能力挂在 `system` 下，业务租户永远拿不到，
--      企业版也就无法"拥有 AI"）；
--   ② 把 `system:agent:*` / `system:assistant:*` 的归属从 system 改到 ai，
--      并补 sys_module_permission 前缀映射（后续新增 AI 码自动归 ai）；
--   ③ 把 AI 权限授予各租户的 TENANT_ADMIN 角色（权限与模块两道门：
--      基础/专业版即使有权限码，缺 ai 模块仍会被 ModuleEntitlementInterceptor 拦下）。
--
-- 存量租户按 level 补齐上述模块；`marketing` 是各档位共有项，顺带把注册表状态
-- 从 0（下线）改回 1，避免"菜单能用、应用中心显示已下线"的口径冲突。
-- 幂等：全部按「存在则复用/复活，不存在才插入」处理，可重复执行。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① AI 模块登记（module_code 有唯一约束，用 upsert 兼容已软删的行）─────────
-- ⚠️ 历史迁移大量显式插 id、没有推进序列，故这里不能依赖 nextval（会撞已有 id）；
--    改用 MAX(id)+1，并在末尾把序列对齐到新的 MAX(id)。
INSERT INTO sys_module (id, module_name, module_code, version, description, status, icon,
                        sort_order, tenant_id, deleted)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_module),
       'AI能力', 'ai', '1.0.0',
       'AI 员工与智能能力：Agent 注册/调用、智能助手（企业版专属）', 1, 'robot', 16, 0, 0
ON CONFLICT (module_code) DO UPDATE
SET module_name = EXCLUDED.module_name,
    description = EXCLUDED.description,
    status      = 1,
    deleted     = 0,
    update_time = now();

-- 对齐 sys_module 自增序列，避免后续经默认值插入时再次撞主键
SELECT setval('sys_module_id_seq', (SELECT MAX(id) FROM sys_module), true);

-- 营销是各档位共有项：注册表恢复为可用（此前被标成 status=0「已下线」）
UPDATE sys_module
SET status = 1, update_time = now()
WHERE module_code = 'marketing' AND deleted = 0 AND status <> 1;

-- ── ② AI 权限码归属：system → ai ─────────────────────────────────────────────
UPDATE sys_permission
SET module_code = 'ai', update_time = now()
WHERE deleted = 0
  AND (permission_code LIKE 'system:agent:%' OR permission_code LIKE 'system:assistant:%')
  AND (module_code IS DISTINCT FROM 'ai');

-- 前缀兜底：以后新增的 system:agent:* / system:assistant:* 也归 ai（最长前缀优先）
-- 同样不能依赖 nextval（历史显式 id 未推进序列），用 MAX(id)+row_number 派生。
INSERT INTO sys_module_permission (id, tenant_id, module_code, permission_prefix, sort, remark,
                                   create_time, update_time)
SELECT base.max_id + row_number() OVER (ORDER BY v.prefix),
       0, v.module_code, v.prefix, v.sort, v.remark, now(), now()
FROM (VALUES
    ('ai', 'system:agent:',      140, 'AI 员工（Agent）'),
    ('ai', 'system:assistant:',  141, 'AI 助手')
) AS v(module_code, prefix, sort, remark)
CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_module_permission) AS base
WHERE NOT EXISTS (
    SELECT 1 FROM sys_module_permission p
    WHERE p.module_code = v.module_code AND p.permission_prefix = v.prefix AND p.deleted = 0
);

SELECT setval('sys_module_permission_id_seq', (SELECT MAX(id) FROM sys_module_permission), true);

-- ── ③ 各档位的模块集（与 TenantModuleService 的常量逐项一致）────────────────
-- 公共底座：11 个（含 marketing）
-- 专业版增量：crm / dms / wms / sync
-- 企业版增量：ai
WITH base_codes(code) AS (VALUES
    ('agreement'), ('analytics'), ('finance'), ('hr'), ('marketing'),
    ('master-data'), ('purchase'), ('sale'), ('settings'), ('trade'), ('warehouse')
), pro_codes(code) AS (VALUES
    ('crm'), ('dms'), ('wms'), ('sync')
), ent_codes(code) AS (VALUES
    ('ai')
), level_modules(lvl, code) AS (
    SELECT 'basic', code FROM base_codes
    UNION ALL SELECT 'professional', code FROM base_codes
    UNION ALL SELECT 'professional', code FROM pro_codes
    UNION ALL SELECT 'enterprise', code FROM base_codes
    UNION ALL SELECT 'enterprise', code FROM pro_codes
    UNION ALL SELECT 'enterprise', code FROM ent_codes
), targets AS (
    SELECT t.id AS tenant_id, lm.code AS module_code, m.module_name
      FROM sys_tenant t
      JOIN level_modules lm
        ON lm.lvl = COALESCE(NULLIF(t.level, ''), 'basic')
      JOIN sys_module m
        ON m.module_code = lm.code AND m.deleted = 0
     WHERE t.deleted = 0
       AND t.id <> 1
)
-- ③.1 复活被软删的档位模块行（仅当该租户当前没有同码有效行）
UPDATE sys_tenant_module tm
SET deleted = 0, status = 0, update_time = now()
FROM targets tg
WHERE tm.tenant_id = tg.tenant_id
  AND tm.module_code = tg.module_code
  AND tm.deleted = 1
  AND NOT EXISTS (
      SELECT 1 FROM sys_tenant_module a
      WHERE a.tenant_id = tm.tenant_id AND a.module_code = tm.module_code AND a.deleted = 0
  );

-- ③.2 插入完全缺失的档位模块行（id 用 MAX(id)+row_number 派生，不会撞主键）
WITH base_codes(code) AS (VALUES
    ('agreement'), ('analytics'), ('finance'), ('hr'), ('marketing'),
    ('master-data'), ('purchase'), ('sale'), ('settings'), ('trade'), ('warehouse')
), pro_codes(code) AS (VALUES
    ('crm'), ('dms'), ('wms'), ('sync')
), ent_codes(code) AS (VALUES
    ('ai')
), level_modules(lvl, code) AS (
    SELECT 'basic', code FROM base_codes
    UNION ALL SELECT 'professional', code FROM base_codes
    UNION ALL SELECT 'professional', code FROM pro_codes
    UNION ALL SELECT 'enterprise', code FROM base_codes
    UNION ALL SELECT 'enterprise', code FROM pro_codes
    UNION ALL SELECT 'enterprise', code FROM ent_codes
), targets AS (
    SELECT t.id AS tenant_id, lm.code AS module_code, m.module_name
      FROM sys_tenant t
      JOIN level_modules lm
        ON lm.lvl = COALESCE(NULLIF(t.level, ''), 'basic')
      JOIN sys_module m
        ON m.module_code = lm.code AND m.deleted = 0
     WHERE t.deleted = 0
       AND t.id <> 1
)
INSERT INTO sys_tenant_module
    (id, tenant_id, deleted, create_time, update_time,
     module_code, module_name, purchase_type, status)
SELECT base.max_id + row_number() OVER (ORDER BY tg.tenant_id, tg.module_code),
       tg.tenant_id, 0, now(), now(), tg.module_code, tg.module_name, 'permanent', 0
  FROM targets tg
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_tenant_module) AS base
 WHERE NOT EXISTS (
     SELECT 1 FROM sys_tenant_module tm
     WHERE tm.tenant_id = tg.tenant_id AND tm.module_code = tg.module_code
 );

-- ── ④ 系统租户保留 ai（平台自己的 AI 管理能力）───────────────────────────────
UPDATE sys_tenant_module
SET deleted = 0, status = 0, update_time = now()
WHERE tenant_id = 1 AND module_code = 'ai' AND deleted = 1
  AND NOT EXISTS (
      SELECT 1 FROM sys_tenant_module a
      WHERE a.tenant_id = 1 AND a.module_code = 'ai' AND a.deleted = 0
  );

INSERT INTO sys_tenant_module
    (id, tenant_id, deleted, create_time, update_time,
     module_code, module_name, purchase_type, status)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_tenant_module),
       1, 0, now(), now(), 'ai', 'AI能力', 'permanent', 0
WHERE NOT EXISTS (
    SELECT 1 FROM sys_tenant_module tm WHERE tm.tenant_id = 1 AND tm.module_code = 'ai'
);

-- ── ⑤ AI 权限授予各租户 TENANT_ADMIN 角色（含系统租户模板角色）────────────────
-- 基础/专业版即使拿到权限码，缺 ai 模块仍会被模块门拦下；企业版两道门都通过。
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + row_number() OVER (ORDER BY r.id, p.id),
       r.id, p.id, r.tenant_id, now()
  FROM sys_role r
  CROSS JOIN sys_permission p
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission) AS base
 WHERE r.deleted = 0
   AND r.role_code = 'TENANT_ADMIN'
   AND p.deleted = 0
   AND p.module_code = 'ai'
   AND NOT EXISTS (
       SELECT 1 FROM sys_role_permission rp
       WHERE rp.role_id = r.id AND rp.permission_id = p.id
   );

-- ── ⑥ 自检 ───────────────────────────────────────────────────────────────────
DO $$
DECLARE
    n int;
BEGIN
    -- 6.1 ai 模块必须存在且启用
    IF NOT EXISTS (SELECT 1 FROM sys_module WHERE module_code = 'ai' AND deleted = 0 AND status = 1) THEN
        RAISE EXCEPTION 'AI 模块未登记或未启用';
    END IF;

    -- 6.2 AI 权限码必须全部归到 ai
    SELECT count(*) INTO n FROM sys_permission
     WHERE deleted = 0
       AND (permission_code LIKE 'system:agent:%' OR permission_code LIKE 'system:assistant:%')
       AND module_code IS DISTINCT FROM 'ai';
    IF n > 0 THEN
        RAISE EXCEPTION '仍有 % 条 AI 权限码未归到 ai 模块', n;
    END IF;

    -- 6.3 系统租户必须有 ai
    IF NOT EXISTS (
        SELECT 1 FROM sys_tenant_module
         WHERE tenant_id = 1 AND module_code = 'ai' AND deleted = 0 AND status = 0
    ) THEN
        RAISE EXCEPTION '系统租户缺少 ai 模块';
    END IF;

    -- 6.4 每个非系统租户必须至少拥有本档位的模块集
    WITH base_codes(code) AS (VALUES
        ('agreement'), ('analytics'), ('finance'), ('hr'), ('marketing'),
        ('master-data'), ('purchase'), ('sale'), ('settings'), ('trade'), ('warehouse')
    ), pro_codes(code) AS (VALUES ('crm'), ('dms'), ('wms'), ('sync')
    ), ent_codes(code) AS (VALUES ('ai')
    ), level_modules(lvl, code) AS (
        SELECT 'basic', code FROM base_codes
        UNION ALL SELECT 'professional', code FROM base_codes
        UNION ALL SELECT 'professional', code FROM pro_codes
        UNION ALL SELECT 'enterprise', code FROM base_codes
        UNION ALL SELECT 'enterprise', code FROM pro_codes
        UNION ALL SELECT 'enterprise', code FROM ent_codes
    )
    SELECT count(*) INTO n
      FROM sys_tenant t
      JOIN level_modules lm ON lm.lvl = COALESCE(NULLIF(t.level, ''), 'basic')
     WHERE t.deleted = 0 AND t.id <> 1
       AND NOT EXISTS (
           SELECT 1 FROM sys_tenant_module tm
            WHERE tm.tenant_id = t.id AND tm.module_code = lm.code
              AND tm.deleted = 0 AND tm.status = 0
       );
    IF n > 0 THEN
        RAISE EXCEPTION '仍有 % 条「租户 × 档位模块」未开通', n;
    END IF;
END $$;
