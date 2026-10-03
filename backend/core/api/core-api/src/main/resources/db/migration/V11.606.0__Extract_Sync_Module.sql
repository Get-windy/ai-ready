-- ============================================================
-- 「外链同步」拆成独立模块 `sync`（2026-10-03，用户裁定）
--
-- ## 一、为什么要拆
--
-- 用户口径：**「同步模块要默认关闭，租户手动开启，每个租户的同步系统账号密码等都是独立的。」**
--
-- 现状与要求的三点差距（2026-10-03 实测）：
--   ① 15 个模块里**没有** `sync` —— 同步的菜单与权限码散落在 `settings` / `system` / `trade` 下：
--        菜单 80626 `set:external-sync`（外链同步）→ module_code = settings
--        权限 `system:dataimport:*` × 7（list/create/update/delete/test/sync/manage）→ settings
--      只要租户有 settings（**默认开通**），同步功能就可见可用 ⇒ 等于"默认开启"。
--   ② 没有任何"租户自助开启"的入口：`SetAppCenterController` 只有 overview/modules/capabilities
--      三个**只读**接口；平台侧的 `/tenant-module/assign` 被 `system:tenant-module:assign`
--      （平台级码）把住 ⇒ 租户自己开不了。
--   ③ `SyncConfigServiceImpl` 把 `source_password` **明文回吐给前端**（本次一并修）。
--      （凭据本身是"每租户一行"的：`sync_data_source` 带 tenant_id + 各自 username/password，
--        引擎按 `WHERE status = 1 AND deleted = 0` 逐租户读 —— 这条本来就独立，不用改。）
--
-- ## 二、拆分口径
--
--   · `sync` = **外链同步（迁移引擎）**：租户配置外部系统（ql361 等）的连接与字段映射、
--     单向只读拉取。**不随租户默认开通**（`TenantModuleService.DEFAULT_TENANT_MODULE_CODES`
--     里刻意不加它），由租户在「应用中心」自助开启。
--   · 平台侧的同步/数据源/导入模板（`system:datasource:*`、`datasource:*`、
--     `system:import*`、`system:import-template:*`）**留在 `system`** —— 那些是平台控制台
--     功能，不是租户能力，属平台级。
--   · 菜单 62304（`admin/data/sync`，平台侧同步任务）留 `system`；
--     90106（`trade/inventory-sync`）留 `trade` —— 那是交易域的库存同步，另一件事。
--
-- ## 三、已有租户不受影响（数据证据法）
--
--   已经**启用中**（`sync_data_source.status = 1`）的同步配置所属租户，本次显式补一行 `sync`
--   开通记录 —— 否则拆分瞬间他们的同步页会因模块门而消失（那是"改配置把人功能关了"，不是拆分）。
--   新租户与没开过同步的租户：**默认不开通**，符合用户口径。
--
-- 幂等：INSERT 全部 WHERE NOT EXISTS，UPDATE 全部带 module_code <> 'sync' 条件，重复执行无副作用。
-- 回滚：① 把 sys_permission/sys_menu 的 module_code 改回 settings；
--       ② 删掉 sys_module_permission 的 ('sync','system:dataimport:')；
--       ③ 删掉 sys_module 的 sync 行；④ 删掉本迁移补的 sys_tenant_module 开通行。
-- ============================================================

-- ── ① 体检：只报告，不中断 ─────────────────────────────────────────
DO $$
DECLARE
    v_mod      INTEGER;
    v_codes    INTEGER;
    v_menu     INTEGER;
    v_tenants  TEXT;
BEGIN
    SELECT COUNT(*) INTO v_mod FROM sys_module WHERE module_code = 'sync' AND deleted = 0;
    SELECT COUNT(*) INTO v_codes FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'system:dataimport:%';
    SELECT COUNT(*) INTO v_menu FROM sys_menu
     WHERE deleted = 0 AND menu_code = 'set:external-sync';
    SELECT COALESCE(string_agg(DISTINCT tenant_id::text, ', '), '(无)') INTO v_tenants
      FROM sync_data_source WHERE status = 1 AND deleted = 0;

    RAISE NOTICE 'V11.606.0 体检：sync 模块已存在=%（0=待建）；dataimport 权限码=% 个；外链同步菜单=% 个；'
                 '已启用同步配置的租户=[%]', v_mod, v_codes, v_menu, v_tenants;
END $$;

-- ── ② 注册 sync 模块（id 取 max+1；**不**写入任何租户的开通记录，除了下面的数据证据补授）──
INSERT INTO sys_module (id, module_name, module_code, version, description, status, icon, sort_order,
                        tenant_id, create_time, update_time, deleted)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_module),
       '外链同步', 'sync', '1.0.0',
       '外链同步（迁移引擎）：按租户配置外部系统的连接与字段映射，单向只读拉取。'
       '默认不随租户开通，由租户在应用中心自助开启。',
       0, 'sync-outlined', 91, 1, NOW(), NOW(), 0
WHERE NOT EXISTS (SELECT 1 FROM sys_module WHERE module_code = 'sync' AND deleted = 0);

-- ── ③ 前缀兜底映射（ModuleEntitlementResolver 是「列优先、前缀兜底」，两处都要有）──
INSERT INTO sys_module_permission (id, tenant_id, deleted, module_code, permission_prefix, sort, remark,
                                  create_time, update_time)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_module_permission),
       1, 0, 'sync', 'system:dataimport:', 40,
       '外链同步（V11.606.0 从 settings 拆出）', NOW(), NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_module_permission
                   WHERE module_code = 'sync' AND permission_prefix = 'system:dataimport:');

-- ── ④ 权限码归属：settings → sync（7 个码，运行时真源）─────────────
UPDATE sys_permission
   SET module_code = 'sync', update_time = NOW()
 WHERE deleted = 0
   AND permission_code LIKE 'system:dataimport:%'
   AND module_code <> 'sync';

-- ── ⑤ 菜单归属：外链同步叶子 → sync ────────────────────────────────
-- 只搬叶子，不动父级（父级「设置」分组留在 settings，空分组由菜单门的剪枝处理）
UPDATE sys_menu
   SET module_code = 'sync', update_time = NOW()
 WHERE deleted = 0
   AND menu_code = 'set:external-sync'
   AND module_code <> 'sync';

-- ── ⑥ 数据证据补授：已启用同步配置的租户，显式开通 sync ─────────────
INSERT INTO sys_tenant_module (id, tenant_id, module_code, module_name, purchase_type, expire_time,
                               status, create_time, update_time, deleted)
SELECT (SELECT COALESCE(MAX(id), 9000000000000000000) FROM sys_tenant_module)
           + row_number() OVER (ORDER BY t.tenant_id),
       t.tenant_id, 'sync', '外链同步', 'permanent', NULL, 0, NOW(), NOW(), 0
FROM (SELECT DISTINCT tenant_id FROM sync_data_source WHERE status = 1 AND deleted = 0) t
WHERE NOT EXISTS (SELECT 1 FROM sys_tenant_module m
                   WHERE m.tenant_id = t.tenant_id AND m.module_code = 'sync' AND m.deleted = 0);

-- ── ⑦ 变更清单落 biz_migration_log ─────────────────────────────────
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT '外链同步拆模块（sync）',
       '(settings/system → sync)',
       14,
       'SUCCESS',
       '新建模块 sync（不随租户默认开通）；把 7 个 system:dataimport:* 权限码与菜单 set:external-sync 的'
       'module_code 从 settings 改为 sync，并加 sys_module_permission 前缀兜底行；'
       '平台侧 datasource/import-template/system:import 等留在 system，trade:inventory-sync 留在 trade。'
       '已启用同步配置的租户由数据证据补授 sync（不关他们的功能）。'
       '判据=用户裁定「默认关闭、租户手动开启」；回滚见本文件头注释。',
       NOW()
WHERE NOT EXISTS (SELECT 1 FROM biz_migration_log
                   WHERE source_table = '外链同步拆模块（sync）'
                     AND target_table = '(settings/system → sync)');

-- ── ⑧ 自检：只断言不变量，不做行数快照 ─────────────────────────────
DO $$
DECLARE
    v_mod        INTEGER;
    v_prefix     INTEGER;
    v_leftover   INTEGER;
    v_menu       INTEGER;
    v_granted    INTEGER;
    v_evidence   INTEGER;
BEGIN
    -- 模块已注册
    SELECT COUNT(*) INTO v_mod FROM sys_module WHERE module_code = 'sync' AND deleted = 0;
    IF v_mod <> 1 THEN
        RAISE EXCEPTION 'V11.606.0 自检失败：sync 模块未注册（count=%）', v_mod;
    END IF;

    -- 前缀兜底行存在
    SELECT COUNT(*) INTO v_prefix FROM sys_module_permission
     WHERE deleted = 0 AND module_code = 'sync' AND permission_prefix = 'system:dataimport:';
    IF v_prefix < 1 THEN
        RAISE EXCEPTION 'V11.606.0 自检失败：sys_module_permission 缺 (sync, system:dataimport:)';
    END IF;

    -- 权限码没有一个还留在别的模块
    SELECT COUNT(*) INTO v_leftover FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'system:dataimport:%' AND module_code <> 'sync';
    IF v_leftover > 0 THEN
        RAISE EXCEPTION 'V11.606.0 自检失败：仍有 % 个 dataimport 权限码不在 sync 下', v_leftover;
    END IF;

    -- 菜单归属
    SELECT COUNT(*) INTO v_menu FROM sys_menu
     WHERE deleted = 0 AND menu_code = 'set:external-sync' AND module_code = 'sync';
    IF v_menu <> 1 THEN
        RAISE EXCEPTION 'V11.606.0 自检失败：菜单 set:external-sync 未归入 sync（count=%）', v_menu;
    END IF;

    -- 开通面：**不得**宽于"有启用配置的租户"（这是「默认关闭」的核心不变量）
    SELECT COUNT(*) INTO v_granted FROM sys_tenant_module
     WHERE deleted = 0 AND status = 0 AND module_code = 'sync';
    SELECT COUNT(DISTINCT tenant_id) INTO v_evidence FROM sync_data_source
     WHERE status = 1 AND deleted = 0;
    IF v_granted <> v_evidence THEN
        RAISE EXCEPTION 'V11.606.0 自检失败：sync 开通租户数=% 与"已启用同步配置的租户数"=% 不一致'
                        '（默认关闭要求两者相等）', v_granted, v_evidence;
    END IF;
END $$;
