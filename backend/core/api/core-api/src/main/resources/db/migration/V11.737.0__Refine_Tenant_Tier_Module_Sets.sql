-- ══════════════════════════════════════════════════════════════════════════════
-- 租户档位模块集细化（2026-12-04 用户二次口径）
--
--   企业版 enterprise：全部租户该有的模块（除平台级 system 外的全部模块，含 ai）。
--   专业版 professional：除 ai 外的全部模块 —— 「就是没有 AI 相关的能力」。
--   基础版 basic：最基本的 ERP —— 销售/采购/仓储/财务/资料/设置（6 个）。
--
-- 与 V11.736.0 的差异：
--   · V11.736 把基础版定义为 11 个（含营销/分析/HR/协议/交易）；
--   · 本迁移把**增量口径**收紧为 6 个核心 ERP；专业版由「基础版+4 项」改为
--     「除 AI 外全部」；企业版保持「全部」。
--
-- ⚠️ 只增不减：本迁移只补缺失的模块，**不回收**已有授权。
--    存量基础版租户此前被手工开通过营销/分析/WMS 等，直接回收会静默隐藏菜单与数据；
--    如需降档回收，由平台在「模块授权」页显式操作。
-- 幂等：存在（含墓碑行）则复用/复活，不存在才插入。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 复活被软删的档位模块行 ─────────────────────────────────────────────────
WITH core_codes(code) AS (VALUES
    ('sale'), ('purchase'), ('warehouse'), ('finance'), ('master-data'), ('settings')
), targets AS (
    SELECT t.id AS tenant_id, m.module_code
      FROM sys_tenant t
      JOIN sys_module m
        ON m.deleted = 0 AND m.status = 1 AND m.module_code <> 'system'
     WHERE t.deleted = 0
       AND t.id <> 1
       AND (
           t.level = 'enterprise'
           OR (t.level = 'professional' AND m.module_code <> 'ai')
           OR (COALESCE(NULLIF(t.level, ''), 'basic') = 'basic'
               AND m.module_code IN (SELECT code FROM core_codes))
       )
)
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

-- ── ② 插入缺失的档位模块行 ───────────────────────────────────────────────────
WITH core_codes(code) AS (VALUES
    ('sale'), ('purchase'), ('warehouse'), ('finance'), ('master-data'), ('settings')
), targets AS (
    SELECT t.id AS tenant_id, m.module_code, m.module_name
      FROM sys_tenant t
      JOIN sys_module m
        ON m.deleted = 0 AND m.status = 1 AND m.module_code <> 'system'
     WHERE t.deleted = 0
       AND t.id <> 1
       AND (
           t.level = 'enterprise'
           OR (t.level = 'professional' AND m.module_code <> 'ai')
           OR (COALESCE(NULLIF(t.level, ''), 'basic') = 'basic'
               AND m.module_code IN (SELECT code FROM core_codes))
       )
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

-- ── ③ 自检：各档位至少拥有本档位的模块集 ─────────────────────────────────────
DO $$
DECLARE
    missing int;
BEGIN
    WITH core_codes(code) AS (VALUES
        ('sale'), ('purchase'), ('warehouse'), ('finance'), ('master-data'), ('settings')
    ), targets AS (
        SELECT t.id AS tenant_id, m.module_code
          FROM sys_tenant t
          JOIN sys_module m
            ON m.deleted = 0 AND m.status = 1 AND m.module_code <> 'system'
         WHERE t.deleted = 0
           AND t.id <> 1
           AND (
               t.level = 'enterprise'
               OR (t.level = 'professional' AND m.module_code <> 'ai')
               OR (COALESCE(NULLIF(t.level, ''), 'basic') = 'basic'
                   AND m.module_code IN (SELECT code FROM core_codes))
           )
    )
    SELECT count(*) INTO missing
      FROM targets tg
     WHERE NOT EXISTS (
         SELECT 1 FROM sys_tenant_module tm
          WHERE tm.tenant_id = tg.tenant_id AND tm.module_code = tg.module_code
            AND tm.deleted = 0 AND tm.status = 0
     );

    IF missing > 0 THEN
        RAISE EXCEPTION '仍有 % 条「租户 × 档位模块」未开通', missing;
    END IF;
END $$;
