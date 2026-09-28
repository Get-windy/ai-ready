-- ══════════════════════════════════════════════════════════════════════════════
-- 「外链同步」权限归位：登记模块归属 + 授予租户管理员
--
-- ── 问题（2026-09-27 实测）────────────────────────────────────────────────
-- 本功能是**租户级**的：每个租户自己绑定外部平台账号（ql361/用友/金蝶…）
-- 把历史数据迁移进来。菜单 80626「外链同步」的 client_type = 'tenant-admin'
-- 也明确指向租户管理员。
--
-- 但实测：`system:dataimport:*` 七个权限码**只授给了平台侧三个角色**
-- （SUPER_ADMIN / PLATFORM_OPS / PLATFORM_SUPPORT），租户级 TENANT_ADMIN 持有 0 条
-- ⇒ 租户管理员打开该页必然 403，而菜单却对他可见（fail-open 显示）——
-- 表现为「能看到菜单、点进去满屏无权限」，是典型的双桶缺陷。
--
-- ── 为什么要同时登记模块归属 ──────────────────────────────────────────────
-- `sys_module_permission` 里没有任何 `system:dataimport` 前缀的登记行，
-- 于是模块 entitlement 门对这批码是 **fail-open**（未映射 ⇒ 放行）。
-- 这不是"能用"，而是"恰好没拦"：一旦映射表被补齐，这个功能会毫无征兆地 403。
-- 按其业务位置（菜单 path = set/external-sync，即「设置」下），登记到 settings 模块，
-- 与模块门的口径对齐 —— 未开通 settings 的租户拿不到它，这正是期望行为。
--
-- 注意：这里**不违反** V11.528.0 的硬规则①（租户级预置角色不得持有 system 模块的码）。
-- 规则①的判据是「落在 module_code = 'system' 名下」的权限前缀；本码虽以 `system:`
-- 开头，但归属 settings 模块，不属该规则约束范围。前缀名是历史包袱，未改名以
-- 免影响已上线的前后端注解与前端 v-permission 用法。
--
-- 幂等：模块映射按 (module_code, permission_prefix) 判重；授权按 (role_id, permission_id) 判重。
--       主键用「当前 max(id) + row_number()」动态生成，不要硬编码 id
--       （本仓已三次踩硬编码 id 撞主键，见 V11.528.0 的说明）。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 登记模块归属（settings）────────────────────────────────────────────
-- 先把序列对齐到表内最大值：本表的历史迁移曾**硬编码 id** 插入，序列因此落后，
-- 不修的话紧接着的 INSERT 会直接用 nextval 撞 `sys_module_permission_pkey`
-- （2026-09-27 事务预演实测，同 V11.528.0 注释里记的 sys_permission_pkey / sys_role_permission_pkey 一类）。
SELECT setval('sys_module_permission_id_seq',
              GREATEST((SELECT COALESCE(MAX(id), 0) FROM sys_module_permission), 1));

INSERT INTO sys_module_permission
    (tenant_id, deleted, module_code, permission_prefix, sort, remark, create_time, update_time)
SELECT 0, 0, 'settings', 'system:dataimport:', 900,
       '外链同步（从外部平台迁移数据）—— 租户级功能，随「设置」模块开通',
       now(), now()
WHERE NOT EXISTS (
    SELECT 1 FROM sys_module_permission
    WHERE module_code = 'settings' AND permission_prefix = 'system:dataimport:' AND deleted = 0
);

-- ── ② 授予租户管理员 ──────────────────────────────────────────────────────
-- 覆盖两类角色，一条 SQL 同时处理：
--   · 系统租户(id=1) 的 TENANT_ADMIN —— 它是「租户开通时复制」的模板（唯一真源）
--   · 各已开通租户(≥2) 自己的 TENANT_ADMIN —— 补上历史欠账，不必重新走审批
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT
    (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission)
        + ROW_NUMBER() OVER (ORDER BY r.id, p.id),
    r.id,
    p.id,
    r.tenant_id,
    now()
FROM sys_role r
CROSS JOIN sys_permission p
WHERE r.role_code = 'TENANT_ADMIN'
  AND r.deleted = 0
  AND p.deleted = 0
  AND p.permission_code LIKE 'system:dataimport:%'
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_permission rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- ── ③ 自检：每个 TENANT_ADMIN 角色都应持有全部 7 个码 ─────────────────────
DO $$
DECLARE
    total_perm integer;
    bad_role   text;
BEGIN
    SELECT count(*) INTO total_perm
    FROM sys_permission WHERE permission_code LIKE 'system:dataimport:%' AND deleted = 0;

    SELECT string_agg(r.tenant_id::text || '/' || r.role_code, ', ')
      INTO bad_role
    FROM sys_role r
    WHERE r.role_code = 'TENANT_ADMIN' AND r.deleted = 0
      AND (SELECT count(*) FROM sys_role_permission rp
           JOIN sys_permission p ON p.id = rp.permission_id
           WHERE rp.role_id = r.id AND p.permission_code LIKE 'system:dataimport:%' AND p.deleted = 0)
          < total_perm;

    IF bad_role IS NOT NULL THEN
        RAISE EXCEPTION '外链同步授权不完整（期望 % 个码）：%', total_perm, bad_role;
    END IF;

    RAISE NOTICE '外链同步权限归位完成：权限码 % 个，已授予全部 TENANT_ADMIN 角色', total_perm;
END $$;
