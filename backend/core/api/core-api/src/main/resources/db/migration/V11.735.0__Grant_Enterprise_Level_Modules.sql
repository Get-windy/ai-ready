-- ══════════════════════════════════════════════════════════════════════════════
-- 企业版（level = 'enterprise'）补齐标准业务模块
--
-- 背景（2026-12-04 实踩）：
--   租户自助注册固定 `level='basic'`，审批时按默认白名单开通 10 个模块；
--   平台事后把租户等级改成 `enterprise` 只更新了 sys_tenant.level，
--   没有任何代码按档位补模块 ⇒ 企业版租户仍然缺
--   `crm`（客户服务）、`dms`（配送）、`marketing`（营销管理），
--   表现为一级菜单少三项，与"最高档"的商业承诺不符。
--
-- 本迁移只修**存量**数据；增量由 TenantModuleService#assignModulesForLevel
-- （审批开通 + 平台改档位两处调用）负责。
--
-- 口径：
--   · 企业版标准业务模块 = 默认白名单 10 + crm + dms + marketing（共 13）；
--   · 不含 system（平台级，只属于系统租户 tenant_id=1）；
--   · 不含 wms / sync（可选加装：wms 开通要校准库位账，sync 由应用中心自助开通）。
--
-- 幂等：
--   · 已存在有效行 → 不动；
--   · 存在墓碑行（deleted=1）→ 复活；
--   · 完全不存在 → 插入（id 用当前 MAX(id) + row_number 派生，不会撞主键）。
--   可重复执行。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 复活被软删的企业版模块行 ───────────────────────────────────────────────
UPDATE sys_tenant_module tm
SET deleted = 0,
    status = 0,
    update_time = now()
WHERE tm.deleted = 1
  AND tm.module_code IN ('crm', 'dms', 'marketing')
  AND EXISTS (
      SELECT 1
        FROM sys_tenant t
       WHERE t.id = tm.tenant_id
         AND t.deleted = 0
         AND t.level = 'enterprise'
         AND t.id <> 1
  );

-- ── ② 插入缺失的企业版模块行 ─────────────────────────────────────────────────
INSERT INTO sys_tenant_module
    (id, tenant_id, deleted, create_time, update_time,
     module_code, module_name, purchase_type, status)
SELECT base.max_id + row_number() OVER (ORDER BY t.id, m.module_code),
       t.id,
       0,
       now(),
       now(),
       m.module_code,
       m.module_name,
       'permanent',
       0
  FROM (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_tenant_module) AS base
  CROSS JOIN sys_tenant t
  JOIN sys_module m
    ON m.module_code IN ('crm', 'dms', 'marketing')
   AND m.deleted = 0
 WHERE t.deleted = 0
   AND t.level = 'enterprise'
   AND t.id <> 1
   AND NOT EXISTS (
       SELECT 1
         FROM sys_tenant_module tm
        WHERE tm.tenant_id = t.id
          AND tm.module_code = m.module_code
   );

-- ── ③ 自检：企业版租户必须持有 crm / dms / marketing ─────────────────────────
DO $$
DECLARE
    missing int;
BEGIN
    SELECT count(*)
      INTO missing
      FROM sys_tenant t
      CROSS JOIN (VALUES ('crm'), ('dms'), ('marketing')) AS v(code)
     WHERE t.deleted = 0
       AND t.level = 'enterprise'
       AND t.id <> 1
       AND NOT EXISTS (
           SELECT 1
             FROM sys_tenant_module tm
            WHERE tm.tenant_id = t.id
              AND tm.module_code = v.code
              AND tm.deleted = 0
              AND tm.status = 0
       );

    IF missing > 0 THEN
        RAISE EXCEPTION '企业版租户仍有 % 条标准业务模块未开通', missing;
    END IF;
END $$;
