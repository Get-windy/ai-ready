-- ============================================================
-- 修正 sync 模块注册状态（2026-10-03）
--
-- ## 一、要修什么
--
-- V11.606.0:64-71 注册 `sync` 模块时写的是 **status = 0**（按 V6.14.0:186 的定义 = 停用）
-- 与 **tenant_id = 1**。与同批次其它模块注册的写法不一致：
--
--   | 迁移 | 模块 | status | tenant_id |
--   |---|---|---|---|
--   | V11.454.0:46 | master-data/trade/dms/hr/analytics/settings/system | 1 | 0 |
--   | V11.487.0:61 | agreement | 1 | 0 |
--   | V11.600.0:66 | wms | 1 | 0 |
--   | V11.606.0:70 | **sync** | **0** | **1** |
--
-- 而 `sys_module` 是**平台资产**（`SysModuleMapper` 注释：注册表全部行 tenant_id = 0；
-- 读取时 `@InterceptorIgnore(tenantLine)`），且 `sync` 是一个**在用**的模块
-- （V11.607.0 的设计前提正是「租户在应用中心自助开启 sync」）。
-- 把在用模块注册成「停用」是自相矛盾的。
--
-- ## 二、实际危害（已核实，不是"会不会出事"的猜测）
--
--   · **不影响**自助开通本身：`SysModuleMapper.selectInstalledModules()`（WHERE deleted = 0）、
--     前端 `canSelfEnable`（只看白名单 + 未开通）、`TenantModuleService.requireCatalogModule`
--     都不过滤 status ⇒ 租户仍能开启并使用 sync。故这不是"阻断上线"级别。
--   · **会错的地方**：① 应用中心模块卡把 `sysStatus = 0` 渲染成「已禁用」标签
--     （app-center/index.vue 的 SYS_STATUS_MAP），却同时给出「开启」按钮 —— 同屏自相矛盾；
--     ② 平台侧模块统计 `ModuleServiceImpl:273-275` 的 enabledModules 只数 `status == 1`，
--     sync 被漏计。
--
-- ## 三、为什么不改 V11.606.0 本身
--
-- 已经跑过该迁移的环境改文件会 **checksum mismatch**（DEPLOYMENT_AND_ROLLBACK.md 明确警告过）。
-- 故以新迁移做数据订正。
--
-- 幂等：UPDATE 带 `<> 1` / `<> 0` 条件，重复执行无副作用。
-- 回滚：`UPDATE sys_module SET status = 0, tenant_id = 1 WHERE module_code = 'sync'`
--       （即恢复 V11.606.0 的原值；仅在确认要退回其原写法时使用）。
-- ============================================================

-- ── ① 体检：报出修正前的状态（只报告，不中断）──
DO $$
DECLARE
    v_status   INTEGER;
    v_tenant   BIGINT;
    v_exists   INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_exists FROM sys_module WHERE module_code = 'sync' AND deleted = 0;
    IF v_exists = 0 THEN
        RAISE EXCEPTION 'V11.609.0 前置失败：sys_module 里没有 sync 模块行'
                        '（应按 Flyway 顺序先跑过 V11.606.0）';
    END IF;

    SELECT status, tenant_id INTO v_status, v_tenant
      FROM sys_module WHERE module_code = 'sync' AND deleted = 0 LIMIT 1;
    RAISE NOTICE 'V11.609.0 体检：sync 模块修正前 status=%（期望修成 1）, tenant_id=%（期望修成 0）',
        v_status, v_tenant;
END $$;

-- ── ② 修正注册状态：status → 1（启用）、tenant_id → 0（平台资产）──
UPDATE sys_module
   SET status      = 1,
       tenant_id   = 0,
       update_time = NOW()
 WHERE deleted = 0
   AND module_code = 'sync'
   AND (status <> 1 OR tenant_id <> 0);

-- ── ③ 变更清单落 biz_migration_log ─────────────────────────────────
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT '修正 sync 模块注册状态',
       '(sys_module.status → 1, tenant_id → 0)',
       15,
       'SUCCESS',
       'V11.606.0 把 sync 模块注册成 status=0（停用）、tenant_id=1，与约定（在用模块 status=1、'
       '注册表 tenant_id=0）不一致：应用中心卡片会把 sync 渲染成「已禁用」却仍给「开启」按钮，'
       '平台模块统计的 enabledModules 也会漏计它。本次只订正注册表两列，不动任何租户开通记录。'
       '判据=同批次 V11.454.0/V11.487.0/V11.600.0 的写法；回滚见本文件头注释。',
       NOW()
WHERE NOT EXISTS (SELECT 1 FROM biz_migration_log
                   WHERE source_table = '修正 sync 模块注册状态'
                     AND target_table = '(sys_module.status → 1, tenant_id → 0)');

-- ── ④ 自检：断言不变量（不做行数快照）─────────────────────────────
DO $$
DECLARE
    v_bad   INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_bad FROM sys_module
     WHERE deleted = 0 AND module_code = 'sync'
       AND (status <> 1 OR tenant_id <> 0);
    IF v_bad <> 0 THEN
        RAISE EXCEPTION 'V11.609.0 自检失败：sync 模块仍有 % 行不是 (status=1, tenant_id=0)', v_bad;
    END IF;
END $$;
