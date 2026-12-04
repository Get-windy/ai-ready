-- ══════════════════════════════════════════════════════════════════════════════
-- 开发阶段按最终口径收口：租户有效模块集必须与档位**严格一致**
--
--   基础版 basic：销售/采购/仓储/财务/资料/设置（6 个）
--   专业版 professional：除 system、ai 外的全部模块
--   企业版 enterprise：除 system 外的全部模块（含 ai）
--
-- 本迁移负责「多退」：
--   · V11.736/V11.737 只补不删，存量基础版租户仍持有手工开通过的高级模块；
--   · 这里把档位之外的模块统一软删（deleted=1），使「档位 = 有效模块集」成立。
--
-- 回收是软删，记录仍在；以后升级到更高档位时由 assignModule 复活。
-- 系统租户（tenant_id = 1）不参与收口。
-- ══════════════════════════════════════════════════════════════════════════════

WITH basic_codes(code) AS (VALUES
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
               AND m.module_code IN (SELECT code FROM basic_codes))
       )
)
UPDATE sys_tenant_module tm
SET deleted = 1, update_time = now()
WHERE tm.deleted = 0
  AND tm.tenant_id <> 1
  AND EXISTS (SELECT 1 FROM sys_tenant t WHERE t.id = tm.tenant_id AND t.deleted = 0)
  AND NOT EXISTS (
      SELECT 1 FROM targets tg
       WHERE tg.tenant_id = tm.tenant_id AND tg.module_code = tm.module_code
  );

-- ── 自检：档位内模块一个不少，档位外模块一个不多 ─────────────────────────────
DO $$
DECLARE
    missing int;
    extra   int;
BEGIN
    WITH basic_codes(code) AS (VALUES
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
                   AND m.module_code IN (SELECT code FROM basic_codes))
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
        RAISE EXCEPTION '档位内仍有 % 条模块未开通', missing;
    END IF;

    WITH basic_codes(code) AS (VALUES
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
                   AND m.module_code IN (SELECT code FROM basic_codes))
           )
    )
    SELECT count(*) INTO extra
      FROM sys_tenant_module tm
     WHERE tm.deleted = 0
       AND tm.tenant_id <> 1
       AND EXISTS (SELECT 1 FROM sys_tenant t WHERE t.id = tm.tenant_id AND t.deleted = 0)
       AND NOT EXISTS (
           SELECT 1 FROM targets tg
            WHERE tg.tenant_id = tm.tenant_id AND tg.module_code = tm.module_code
       );

    IF extra > 0 THEN
        RAISE EXCEPTION '档位外仍有 % 条模块未回收', extra;
    END IF;
END $$;
