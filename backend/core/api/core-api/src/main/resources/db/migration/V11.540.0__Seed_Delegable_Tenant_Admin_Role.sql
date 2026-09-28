-- =============================================================================
-- 「租户管理（可撤）」：可撤销、可修改的"超管权限"载体
-- =============================================================================
--
-- 用户口径（2026-09-28）：
--   · 平台一个、每个租户一个，**只有超管本人能把它转让给已有超管权限的人**；
--   · **唯一的那一个是不可撤销的**；其他人拿到的只是**权限**，可撤销、可修改。
--
-- 因此超管相关角色分两类：
--   ① 预置超管（SUPER_ADMIN / TENANT_ADMIN）：唯一持有 + 不可撤销，见 AdminRoleGuard；
--      它们触发"全集短路"（base + 已开通模块的全部权限码），不依赖逐条授权。
--   ② 本迁移落地的「租户管理（可撤）」= 用户选定的 (a) 方案：承载**可撤的管理权限**。
--      is_system = 0 ⇒ 租户管理员可改它的授权、可删这个角色、可撤销成员；
--      不带短路 ⇒ 新增权限码**不会**自动进它（这正是"被配置的只是权限"的语义）。
--
-- 两处需要知悉的取舍：
--   · data_scope = 0（全部数据）：与被授予人的其它角色按 min（更宽）取（见
--     SysUserServiceImpl#resolveEffectiveDataScope），所以给一个"仅本人"的人挂本角色，
--     会把它放宽到全部数据 —— 授予前请确认这符合预期。
--   · 本角色随租户开通复制到新租户（TenantRoleInitializer 的显式白名单，
--     理由见该类的 PRESET_UNPROTECTED_CODES 注释），但不进入"预置角色保护"。
--
-- 幂等：ON CONFLICT DO NOTHING + NOT EXISTS；可重复执行。
-- 版本号：前一个已应用的是 V11.539.0。
-- =============================================================================

INSERT INTO sys_role (
    id, tenant_id, role_code, role_name, role_type, scope, parent_id, data_scope,
    sort, status, remark, is_system, deleted, create_time, update_time
) VALUES (
    2300000000000000010, 1, 'TENANT_ADMIN_DELEGABLE', '租户管理（可撤）', 1, 'TENANT', NULL, 0,
    10, 0, '可撤销、可修改的管理权限载体：含全部 tenant-admin:* 码，不触发超管全集短路；'
           || '与唯一且不可撤销的 TENANT_ADMIN 区分', 0, 0, now(), now()
)
ON CONFLICT (id) DO NOTHING;

-- 授予全部租户管理类权限码（tenant-admin:*）。
-- id 生成：本表无序列，沿用本仓既有做法「MAX(id) + row_number()」
-- （注意：本仓 Flyway 无分布式锁，同一时刻只应有一个实例在跑迁移，
--  否则两条迁移会算出同一个起始值 —— 见 V11.512.0 撞 pkey 的实测）。
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission)
           + row_number() OVER (ORDER BY p.id),
       2300000000000000010, p.id, 1, now()
FROM sys_permission p
WHERE p.deleted = 0
  AND p.status = 0
  AND p.permission_code LIKE 'tenant-admin:%'
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_permission rp
      WHERE rp.role_id = 2300000000000000010 AND rp.permission_id = p.id
  );

-- 回滚（需要时手工执行）：
--   DELETE FROM sys_role_permission WHERE role_id = 2300000000000000010;
--   DELETE FROM sys_role WHERE id = 2300000000000000010;
