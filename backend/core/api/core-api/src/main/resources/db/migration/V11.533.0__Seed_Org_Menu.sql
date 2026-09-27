-- 组织架构管理菜单（「设置 → 系统配置 → 组织架构」）
--
-- ── 为什么现在才加 ──
-- 部门的后端接口（/api/department/**）与权限码（tenant-admin:department:*）**早就存在**，
-- 但前端一直没有页面、也没有入口菜单 —— 于是组织架构只能靠改库维护。
-- 本批预置了两棵组织树（见 V11.531.0），没有维护界面等于预置完就冻住了。
--
-- ── 挂在哪里、为什么 ──
-- 挂在 `61201 系统配置`（tenant_id=0，settings 模块）下：部门权限码是 `tenant-admin:department:*`，
-- 按 sys_module_permission 的前缀映射属于 **settings** 模块（不是 system）。
-- 菜单可见性由权限码派生（SysMenuServiceImpl 的 coveredMenuCodePrefixes）：
-- 菜单码 `tenant-admin:department` 命中 `tenant-admin:department:*` 的权限码 ⇒ 持有该权限族的角色可见。
-- 预置的 TENANT_ADMIN 角色本就持有全部 `tenant-admin:*`（见 V11.528.0），无需额外授权行。
--
-- ── module_code 必须一起写 ──
-- 归属列（V11.529.0 引入）是**数据自带的属性**，不是事后回填一次就完事的快照 ——
-- 新增菜单/权限码时**必须同时给出归属**，否则 `tools/audit-module-ownership.py --check` 会拦下来
-- （本迁移的第一版就漏了这列，门禁如实报「菜单：1/414 行没有 module_code」）。
-- 这里显式写 'settings'（按 `tenant-admin:` 前缀的映射口径）。
--
-- 【回滚】DELETE FROM sys_menu WHERE id = 80627;

INSERT INTO sys_menu
  (id, tenant_id, parent_id, deleted, create_time, update_time,
   menu_name, menu_code, menu_type, path, component, route_name, redirect, icon,
   sort, is_external, is_cache, visible, status, client_type, remark,
   display_group, menu_level, module_code)
VALUES
  (80627, 0, 61201, 0, now(), now(),
   '组织架构', 'tenant-admin:department', 1,
   'set/organization', 'views/system/department/index.vue',
   'SetOrganization', NULL, 'apartment',
   8, 0, 1, 1, 1, 'tenant-admin', '部门树维护；「本部门及以下」数据权限的判定基础',
   0, 0, 'settings')
ON CONFLICT (id) DO NOTHING;

-- 修正可能已存在的行（本迁移初版漏写了 module_code）
UPDATE sys_menu SET module_code = 'settings', update_time = now() WHERE id = 80627;

-- 自检
DO $$
DECLARE n BIGINT;
BEGIN
    SELECT COUNT(*) INTO n FROM sys_menu m
      JOIN sys_menu p ON p.id = m.parent_id AND p.deleted = 0
     WHERE m.id = 80627 AND m.deleted = 0;
    IF n <> 1 THEN
        RAISE EXCEPTION '组织架构菜单未正确挂载到父菜单 61201';
    END IF;

    -- 归属列不能空：空了就不受模块门约束，且会被 audit-module-ownership.py 判定为漂移
    SELECT COUNT(*) INTO n FROM sys_menu
     WHERE id = 80627 AND deleted = 0 AND module_code = 'settings';
    IF n <> 1 THEN
        RAISE EXCEPTION '组织架构菜单缺少 module_code=settings 的归属';
    END IF;

    -- 菜单可见性由权限码派生：没有 tenant-admin:department:* 的码，这个菜单对谁都不可见
    SELECT COUNT(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'tenant-admin:department:%';
    IF n = 0 THEN
        RAISE EXCEPTION '缺少 tenant-admin:department:* 权限码 —— 组织架构菜单对所有人不可见';
    END IF;
END $$;
