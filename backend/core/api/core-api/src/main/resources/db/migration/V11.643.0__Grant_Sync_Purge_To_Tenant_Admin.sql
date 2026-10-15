-- ══════════════════════════════════════════════════════════════════════════════
-- 「清空同步数据」改为租户可达：新码 system:dataimport:purge + 授权 + 模板
--
-- ── 问题（2026-10-15 用户实报）──────────────────────────────────────────
--   租户在「外链同步」页点「清空同步数据」→ **403**。链路是：
--     · 菜单 80626 外链同步（module_code=sync、client_type=tenant-admin）与平台页
--       「数据导入」共用同一个视图 views/system/data-import/index.vue → 按钮对租户可见；
--     · 但端点 POST /api/v1/sync-config/purge 当时挂的是 `datasource:cleanup:execute`
--       —— 那是**数据源清理规则**那个功能的码，归 `system` 模块、**只授给平台超管**（实测
--       全库仅 SUPER_ADMIN@tenant1 持有）⇒ 租户必 403，且模块门那一层也过不去
--       （租户 2104228493089542145 只开通了 settings/sync，没有 system）。
--   即本仓反复出现的那类缺陷：**入口对租户可见、码却不可得**。
--
-- ── 口径（用户 2026-10-15 裁定）────────────────────────────────────────
--   「租户在外链同步页面同步的数据如果出错，租户可以自己点击清空同步数据」
--   ⇒ 清空对本租户开放；**跨租户隔离不靠权限码，靠服务端收敛**
--     （SyncConfigServiceImpl#purgeSyncData：非平台超管只能用会话租户，
--       传别人的租户号直接 403；引擎侧 tenant_ids 必填，不传即拒）。
--
--   新码归 `sync` 模块（与同页的 list/create/update/delete/sync/test 同族、同一批授权对象），
--   所以租户开通 sync 后模块门放行、权限门也放行。
--
-- ── 授予范围：与「能触发同步」完全一致 ────────────────────────────────────
--   判据不用写死角色码，而是「**谁已经能触发同步（system:dataimport:sync），谁就能清同步数据**」
--   —— 这是自洽的：能跑同步的人必然需要"跑砸了重来"的能力。实测覆盖
--   SUPER_ADMIN@1 / PLATFORM_OPS@1 / TENANT_ADMIN@1 / TENANT_ADMIN@<各业务租户>。
--   额外再补一条「全库 TENANT_ADMIN」是安全网（幂等，NOT EXISTS 判重）。
--
--   岗位模板**不动**：实测没有任何模板包含 `system:dataimport:` 族（连"触发同步"都不在），
--   单独给模板塞一个"清库"码会造出「能清库、却打不开列表」的怪角色。
--
-- ── 幂等 ────────────────────────────────────────────────────────────────
--   权限码按 permission_code 判重；授权按 (role_id, permission_id) 判重；
--   主键一律「MAX(id) + ROW_NUMBER()」动态生成（本仓已多次踩硬编码 id 撞主键）。
--   sys_permission / sys_role_permission 都没有序列，无需 setval。
--
-- ── 回滚 ────────────────────────────────────────────────────────────────
--   DELETE FROM sys_role_permission WHERE permission_id IN
--     (SELECT id FROM sys_permission WHERE permission_code = 'system:dataimport:purge');
--   DELETE FROM sys_permission WHERE permission_code = 'system:dataimport:purge';
--   （端点注解需同步改回旧码，否则该端点又没人有权使用）
--
-- ── 自检 ────────────────────────────────────────────────────────────────
--   只断言不变量：新码在库且 module_code='sync'；每个"能触发同步"的角色也持有它。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 新权限码 ────────────────────────────────────────────────────────────
INSERT INTO sys_permission
    (id, tenant_id, parent_id, deleted, create_time, update_time,
     permission_name, permission_code, permission_type, api_path, method, sort, visible, status,
     module_code, remark)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_permission) + 1,
       0, 0, 0, now(), now(),
       '外链同步清空数据', 'system:dataimport:purge', 3, '/api/v1/sync-config/purge', 'POST', 136, 1, 0,
       'sync', '清空本租户外链同步导入的数据（租户可清自己的；平台可指定租户）'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_permission WHERE permission_code = 'system:dataimport:purge' AND deleted = 0
);

-- ── ② 授予「已能触发同步」的全部角色（含租户管理员；平台超管也在其中）──────
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission)
           + ROW_NUMBER() OVER (ORDER BY r.id),
       r.id, p.id, r.tenant_id, now()
FROM sys_role r
CROSS JOIN sys_permission p
WHERE p.permission_code = 'system:dataimport:purge'
  AND p.deleted = 0
  AND r.deleted = 0
  AND EXISTS (
      SELECT 1 FROM sys_role_permission rp2
      JOIN sys_permission p2 ON p2.id = rp2.permission_id
      WHERE rp2.role_id = r.id
        AND p2.permission_code = 'system:dataimport:sync'
        AND p2.deleted = 0
  )
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_permission rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- ── ③ 安全网：全部 TENANT_ADMIN（幂等；漏了就会退化成"租户还得找平台"）──────
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_role_permission)
           + ROW_NUMBER() OVER (ORDER BY r.id),
       r.id, p.id, r.tenant_id, now()
FROM sys_role r
CROSS JOIN sys_permission p
WHERE r.role_code = 'TENANT_ADMIN'
  AND r.deleted = 0
  AND p.permission_code = 'system:dataimport:purge'
  AND p.deleted = 0
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_permission rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- ── ④ 自检（只断言不变量）────────────────────────────────────────────────
DO $$
DECLARE
    purge_id    bigint;
    purge_mod   varchar;
    bad_role    text;
BEGIN
    SELECT id, module_code INTO purge_id, purge_mod
    FROM sys_permission WHERE permission_code = 'system:dataimport:purge' AND deleted = 0;

    IF purge_id IS NULL THEN
        RAISE EXCEPTION 'system:dataimport:purge 未入库';
    END IF;
    IF purge_mod <> 'sync' THEN
        RAISE EXCEPTION 'system:dataimport:purge 的 module_code 应为 sync（否则租户过不了模块门），实为 %', purge_mod;
    END IF;

    -- 「能触发同步」的角色必须也能清 —— 否则就是"跑砸了没法重来"
    SELECT string_agg(r.tenant_id::text || '/' || r.role_code, ', ') INTO bad_role
    FROM sys_role r
    WHERE r.deleted = 0
      AND EXISTS (SELECT 1 FROM sys_role_permission rp2 JOIN sys_permission p2 ON p2.id = rp2.permission_id
                  WHERE rp2.role_id = r.id AND p2.permission_code = 'system:dataimport:sync' AND p2.deleted = 0)
      AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                      WHERE rp.role_id = r.id AND rp.permission_id = purge_id);

    IF bad_role IS NOT NULL THEN
        RAISE EXCEPTION '这些角色能触发同步却不能清空同步数据：%', bad_role;
    END IF;

    RAISE NOTICE '外链同步「清空数据」已对租户开放：新码 system:dataimport:purge（归 sync 模块）';
END $$;
