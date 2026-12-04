-- ══════════════════════════════════════════════════════════════════════════════
-- 清理孤儿租户模块记录（sys_tenant_module.tenant_id 已无对应租户）
--
-- 背景（2026-12-04 远端实测）：远端 `sys_tenant_module` 仍有 tenant_id=2 的 13 行，
-- 但 `sys_tenant` 里根本没有 id=2 的租户 —— 属于历史删除租户后未清理的孤儿数据。
-- V11.738.0 的收口按「存在的租户」计算，孤儿行不在其覆盖范围，故单列本迁移清理。
--
-- 处理：软删（deleted=1）。租户已不存在或已删除时，这些模块记录没有业务含义，
-- 留在库里只会在「模块授权」等平台页面形成幽灵租户。
-- 幂等：只处理 deleted=0 且找不到有效租户的行。
-- ══════════════════════════════════════════════════════════════════════════════

UPDATE sys_tenant_module tm
SET deleted = 1, update_time = now()
WHERE tm.deleted = 0
  AND NOT EXISTS (
      SELECT 1 FROM sys_tenant t
       WHERE t.id = tm.tenant_id AND t.deleted = 0
  );

-- 自检：不得再有指向不存在/已删除租户的有效模块行
DO $$
DECLARE
    orphan int;
BEGIN
    SELECT count(*) INTO orphan
      FROM sys_tenant_module tm
     WHERE tm.deleted = 0
       AND NOT EXISTS (
           SELECT 1 FROM sys_tenant t
            WHERE t.id = tm.tenant_id AND t.deleted = 0
       );

    IF orphan > 0 THEN
        RAISE EXCEPTION '仍有 % 条孤儿租户模块记录', orphan;
    END IF;
END $$;
