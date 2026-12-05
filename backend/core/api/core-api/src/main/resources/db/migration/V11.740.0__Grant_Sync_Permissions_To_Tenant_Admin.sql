-- ══════════════════════════════════════════════════════════════════════════════
-- 补齐租户管理员的「外链同步」权限（system:dataimport:*）
--
-- 背景（2026-12-05 远端实踩）：
--   `system:dataimport:*` 共 8 个码，但各租户 TENANT_ADMIN 角色只有 5 个：
--     create / delete / list / purge / update
--   缺 manage / sync / test。外链同步页的「开始同步」「测试连接」「修改通用方案」
--   恰好分别要求 system:dataimport:sync / :test / :manage ⇒ 远端企业版租户点同步被 403。
--   本地租户此前被手工补齐过 8 个，所以本地正常、远端不行。
--
-- 修法：
--   · 给所有 TENANT_ADMIN 角色补上缺的 3 个码（含系统租户里的模板角色，
--     以后新租户复制模板时会自带这 3 个）；
--   · 其它角色不动；SUPER_ADMIN 本来有 `*`。
-- 幂等：按 (role_id, permission_id) 判重。
-- ══════════════════════════════════════════════════════════════════════════════

INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + row_number() OVER (ORDER BY r.id, p.id),
       r.id, p.id, r.tenant_id, now()
  FROM sys_role r
  CROSS JOIN sys_permission p
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission) AS base
 WHERE r.deleted = 0
   AND r.role_code = 'TENANT_ADMIN'
   AND p.deleted = 0
   AND p.permission_code IN (
       'system:dataimport:manage',
       'system:dataimport:sync',
       'system:dataimport:test'
   )
   AND NOT EXISTS (
       SELECT 1 FROM sys_role_permission rp
        WHERE rp.role_id = r.id AND rp.permission_id = p.id
   );

-- 自检：每个 TENANT_ADMIN 角色都必须持有全部 8 个 system:dataimport:* 权限
DO $$
DECLARE
    missing int;
BEGIN
    SELECT count(*) INTO missing
      FROM sys_role r
      CROSS JOIN sys_permission p
     WHERE r.deleted = 0
       AND r.role_code = 'TENANT_ADMIN'
       AND p.deleted = 0
       AND p.permission_code LIKE 'system:dataimport:%'
       AND NOT EXISTS (
           SELECT 1 FROM sys_role_permission rp
            WHERE rp.role_id = r.id AND rp.permission_id = p.id
       );

    IF missing > 0 THEN
        RAISE EXCEPTION 'TENANT_ADMIN 仍缺 % 条 system:dataimport:* 权限', missing;
    END IF;
END $$;
