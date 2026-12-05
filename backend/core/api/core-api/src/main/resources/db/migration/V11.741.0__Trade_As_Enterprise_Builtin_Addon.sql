-- ══════════════════════════════════════════════════════════════════════════════
-- 商城（trade）定位：企业版自带；基础版/专业版需单独购买
--
-- 2026-12-05 用户口径：
--   · 基础版：无配送 / CRM / WMS / 外链同步 / AI；商城需购买；
--   · 专业版：有配送 / CRM / WMS / 外链同步；无 AI；商城需购买；
--   · 企业版：全部（含 AI 与商城）。
--
-- 本迁移的落地口径：
--   ① AI 只属于企业版：非企业版租户的 ai 模块一律软删（系统租户 tenant_id=1 除外）。
--   ② 商城 trade 是**加装模块**：基础版/专业版不自动发放；已经开通的视为已购买，保留不回收。
--   ③ 按档位补齐缺失模块（企业版补全，专业版补「除 ai/trade 外全部」，基础版补 6 个核心）。
--
-- 幂等：存在（含墓碑行）则复用/复活，不存在才插入；只增不减 + 仅回收 ai。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① AI 只属于企业版 ────────────────────────────────────────────────────────
UPDATE sys_tenant_module tm
SET deleted = 1, update_time = now()
WHERE tm.deleted = 0
  AND tm.module_code = 'ai'
  AND tm.tenant_id <> 1
  AND EXISTS (
      SELECT 1 FROM sys_tenant t
       WHERE t.id = tm.tenant_id
         AND t.deleted = 0
         AND t.level IS DISTINCT FROM 'enterprise'
  );

-- ── ② 复活档位内被软删的模块行 ───────────────────────────────────────────────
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
           OR (t.level = 'professional' AND m.module_code NOT IN ('ai', 'trade'))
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

-- ── ③ 插入档位内缺失的模块行 ─────────────────────────────────────────────────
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
           OR (t.level = 'professional' AND m.module_code NOT IN ('ai', 'trade'))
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

-- ── ④ 自检 ───────────────────────────────────────────────────────────────────
DO $$
DECLARE
    n int;
BEGIN
    -- 4.1 非企业版租户不得持有 ai（系统租户除外）
    SELECT count(*) INTO n
      FROM sys_tenant_module tm
      JOIN sys_tenant t ON t.id = tm.tenant_id
     WHERE tm.deleted = 0 AND tm.module_code = 'ai'
       AND t.deleted = 0 AND t.id <> 1 AND t.level IS DISTINCT FROM 'enterprise';
    IF n > 0 THEN
        RAISE EXCEPTION '非企业版租户仍有 % 条 ai 模块开通记录', n;
    END IF;

    -- 4.2 档位内模块一个不少（trade 作为加装项不纳入专业版/基础版检查）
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
               OR (t.level = 'professional' AND m.module_code NOT IN ('ai', 'trade'))
               OR (COALESCE(NULLIF(t.level, ''), 'basic') = 'basic'
                   AND m.module_code IN (SELECT code FROM core_codes))
           )
    )
    SELECT count(*) INTO n
      FROM targets tg
     WHERE NOT EXISTS (
         SELECT 1 FROM sys_tenant_module tm
          WHERE tm.tenant_id = tg.tenant_id AND tm.module_code = tg.module_code
            AND tm.deleted = 0 AND tm.status = 0
     );
    IF n > 0 THEN
        RAISE EXCEPTION '仍有 % 条档位内模块未开通', n;
    END IF;
END $$;
