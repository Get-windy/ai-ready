-- V11.560.0__Seed_User_Type_Dict.sql
-- 最终版本号：V11.560.0
-- 让号原因：落笔时仓库最高迁移为 V11.549.0，另有并行会话已占用 V11.550.0；
--   为避免与并行会话撞号，直接从 V11.560.0 起跳（预留 V11.550~559 段）。
--   2026-09-28 写入前已 `ls db/migration/` 复核：无 V11.560.0，无重复。
--
-- 背景：devdb 的 sys_dict_item 长期为 0 行、sys_dict_type 只有 1 行测试垃圾数据
--   （dict_code='dict_mqd2xv8s'），导致：
--     · frontend/apps/pc-admin/src/views/system/user/index.vue:934
--       dictItemApi.getByDictCode('USER_TYPE') 取不到任何项 ⇒ getUserTypeName() 全返回「未知」；
--     · frontend/apps/pc-admin/src/views/system/role/index.vue:790 的 ROLE_TYPE 下拉/详情退化。
--   本迁移补齐「已被确证」的两个字典码。
--
-- 只种已确证的码（证据见各条注释）：
--   · USER_TYPE = 0 系统用户 / 1 企业用户 / 2 代理用户
--       依据 ① frontend/apps/pc-admin/src/utils/statusConfig.ts:117 USER_TYPE_MAP；
--       依据 ② backend/.../tenant/service/TenantRegistrationService.java:149
--               .setUserType(1) // 企业用户；
--       依据 ③ devdb sys_user.user_type 取值分布恰为 {0,1,2}，与词表吻合。
--   · ROLE_TYPE = 0 系统角色 / 1 自定义角色
--       依据 ① frontend/.../system/role/index.vue:1050 ROLE_TYPE_LABELS（注释写明对齐 SysRole.roleType）；
--       依据 ② backend/.../base/config/PermissionInitializationConfig.java:153/179/205
--               setRoleType(0) // 系统角色；
--       依据 ③ 测试代码 PermissionManagementTest.java:58 role.setRoleType(1); // 自定义角色。
--
-- 未种的码（证据不足，转「待业务确认」，不编造）：
--   · POSITION_LEVEL —— 值域三套冲突：hr_position.position_level = 1高管/2中层/3基层/4普通
--       （V8.9.0:28 列注释），而 system/position 页（sys_position.level）历史硬编码为
--       1初级/2中级/3高级/4专家/5首席，文档又写 1–20。取不出唯一口径，故不种。
--   · BILL_TYPE —— V9.25.0 内含清单（601/604/504/101/102/103/201/202…），但当前前端无消费点。
--
-- 幂等：全部用 NOT EXISTS 守卫，可重复执行；无 DO 块，兼容 tools/apply_sql_migration.py 的
--   朴素「按分号切分」预应用方式。
-- ⚠️ 关键口径：DictItemMapper.xml:41 的读取筛选是 `status = 'ENABLED'`（大写），
--   因此种子 status 必须写 'ENABLED'；实体枚举 DictItem.Status.ENABLED 的 code 却是小写
--   'enabled' —— 这是另一处既有不一致（本迁移只保证「能被读出来」，不去改它）。

-- ── 1. 字典类型：USER_TYPE ─────────────────────────────────────────
INSERT INTO sys_dict_type (id, tenant_id, dict_code, dict_name, parent_id, sort_order, status, is_built_in, deleted, create_time, update_time)
SELECT 90001, 1, 'USER_TYPE', '用户类型', 0, 1, 'ENABLED', 'Y', 0, NOW(), NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM sys_dict_type WHERE dict_code = 'USER_TYPE' AND tenant_id = 1 AND deleted = 0
);

-- ── 2. 字典项：USER_TYPE（0 系统用户 / 1 企业用户 / 2 代理用户）──────
INSERT INTO sys_dict_item (id, tenant_id, dict_type_id, item_value, item_text, parent_id, sort_order, status, is_default, deleted, create_time, update_time)
SELECT 90011, 1, dt.id, '0', '系统用户', 0, 1, 'ENABLED', 'N', 0, NOW(), NOW()
FROM sys_dict_type dt
WHERE dt.dict_code = 'USER_TYPE' AND dt.tenant_id = 1 AND dt.deleted = 0
  AND NOT EXISTS (SELECT 1 FROM sys_dict_item di WHERE di.dict_type_id = dt.id AND di.item_value = '0' AND di.deleted = 0);

INSERT INTO sys_dict_item (id, tenant_id, dict_type_id, item_value, item_text, parent_id, sort_order, status, is_default, deleted, create_time, update_time)
SELECT 90012, 1, dt.id, '1', '企业用户', 0, 2, 'ENABLED', 'N', 0, NOW(), NOW()
FROM sys_dict_type dt
WHERE dt.dict_code = 'USER_TYPE' AND dt.tenant_id = 1 AND dt.deleted = 0
  AND NOT EXISTS (SELECT 1 FROM sys_dict_item di WHERE di.dict_type_id = dt.id AND di.item_value = '1' AND di.deleted = 0);

INSERT INTO sys_dict_item (id, tenant_id, dict_type_id, item_value, item_text, parent_id, sort_order, status, is_default, deleted, create_time, update_time)
SELECT 90013, 1, dt.id, '2', '代理用户', 0, 3, 'ENABLED', 'N', 0, NOW(), NOW()
FROM sys_dict_type dt
WHERE dt.dict_code = 'USER_TYPE' AND dt.tenant_id = 1 AND dt.deleted = 0
  AND NOT EXISTS (SELECT 1 FROM sys_dict_item di WHERE di.dict_type_id = dt.id AND di.item_value = '2' AND di.deleted = 0);

-- ── 3. 字典类型：ROLE_TYPE ─────────────────────────────────────────
INSERT INTO sys_dict_type (id, tenant_id, dict_code, dict_name, parent_id, sort_order, status, is_built_in, deleted, create_time, update_time)
SELECT 90002, 1, 'ROLE_TYPE', '角色类型', 0, 2, 'ENABLED', 'Y', 0, NOW(), NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM sys_dict_type WHERE dict_code = 'ROLE_TYPE' AND tenant_id = 1 AND deleted = 0
);

-- ── 4. 字典项：ROLE_TYPE（0 系统角色 / 1 自定义角色）──────────────
INSERT INTO sys_dict_item (id, tenant_id, dict_type_id, item_value, item_text, parent_id, sort_order, status, is_default, deleted, create_time, update_time)
SELECT 90021, 1, dt.id, '0', '系统角色', 0, 1, 'ENABLED', 'N', 0, NOW(), NOW()
FROM sys_dict_type dt
WHERE dt.dict_code = 'ROLE_TYPE' AND dt.tenant_id = 1 AND dt.deleted = 0
  AND NOT EXISTS (SELECT 1 FROM sys_dict_item di WHERE di.dict_type_id = dt.id AND di.item_value = '0' AND di.deleted = 0);

INSERT INTO sys_dict_item (id, tenant_id, dict_type_id, item_value, item_text, parent_id, sort_order, status, is_default, deleted, create_time, update_time)
SELECT 90022, 1, dt.id, '1', '自定义角色', 0, 2, 'ENABLED', 'N', 0, NOW(), NOW()
FROM sys_dict_type dt
WHERE dt.dict_code = 'ROLE_TYPE' AND dt.tenant_id = 1 AND dt.deleted = 0
  AND NOT EXISTS (SELECT 1 FROM sys_dict_item di WHERE di.dict_type_id = dt.id AND di.item_value = '1' AND di.deleted = 0);
