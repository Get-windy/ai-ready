-- ============================================================
-- 指标看板 403 归因与处置（第三批整改指令 T6 / 拍板 D7）
--
-- ## 一、问题（实测，2026-10-02）
--
-- `tools/logs/run-5691.log`：`GET /api/erp/metrics/dashboard - status=403`；
-- 触发账号 `15095664266`（tenant_id=2104228493089542145，持有 `TENANT_ADMIN` 角色）
-- 是**业务租户超管**，本应在本租户内全权，却打不开指标看板。
--
-- ## 二、根因（不是"漏授权"，是权限码归属错）
--
-- 租户超管的有效权限集**不是**往 `TENANT_ADMIN` 角色里逐条授权的，而是
-- `SysPermissionMapper.selectCodesByTenantModules` 动态算：
--   `module_code = 'base' OR module_code IN (该租户已开通模块)`
-- （口径见该 Mapper 注释与 `UnifiedPermissionCacheService.resolveTenantAdminPermissions`）。
--
-- 而 `metrics:metric:view` / `metrics:metric:list` 的 `module_code = 'system'` ——
-- `system` 模块按 V11.455.0 口径**只开给系统租户**，业务租户的 `sys_tenant_module`
-- 里没有它 ⇒ 业务租户超管永远取不到这两个码 ⇒ **403 是必然，且与角色授权无关**。
--
-- 消费方恰恰是租户页（不是平台页）：
--   · `frontend/.../api/sales-analysis.ts` → `/erp/metrics/dashboard`(view) / `/type/sales`(list) / `/history`(list)
--   · `frontend/.../api/sales-report.ts`   → `/erp/metrics/dashboard`(view) / `/history`(list) / `/type/sales`(list)
-- 对应菜单 `ana:sales-analysis`(80413)、`analytics:sales-report`(81011)，都是 tenant-admin 客户端页面。
--
-- ## 三、处置：把"租户页真正消费的两个读码"归到 analytics
--
--   · `metrics:metric:view` / `metrics:metric:list` → `module_code = 'analytics'`
--     ⇒ 开通 analytics 的租户，其超管自动获得（新增码自动生效，无需逐条补授权）；
--       未开通 analytics 的租户仍被模块门挡下（权益层先于角色层）。
--   · `metrics:metric:detail` / `metrics:metric:execute` **保持 system**：
--     前端零调用，`/refresh`(execute) 属平台侧运维动作，不应下放给业务租户。
--   · `sys_module_permission` 的 `metrics:` 前缀兜底行同步改指 `analytics`
--     （保持"逐码归属"与"前缀兜底"一致；逐码 module_code 仍是权威判据）。
--
-- 幂等：带条件 UPDATE，重复执行无副作用。
-- ============================================================

-- ① 体检：报告四码当前归属与调用量（NOTICE，不中断）
DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN
        SELECT permission_code, module_code, status
          FROM sys_permission
         WHERE permission_code LIKE 'metrics:%' AND deleted = 0
         ORDER BY permission_code
    LOOP
        RAISE NOTICE '体检：% 当前 module_code=% status=%', r.permission_code, r.module_code, r.status;
    END LOOP;
END $$;

-- ② 改：租户页消费的读码归入 analytics
UPDATE sys_permission
   SET module_code = 'analytics',
       update_time = NOW()
 WHERE permission_code IN ('metrics:metric:view', 'metrics:metric:list')
   AND deleted = 0
   AND module_code IS DISTINCT FROM 'analytics';

-- ③ 改：前缀兜底映射同步（逐码归属仍是权威）
UPDATE sys_module_permission
   SET module_code = 'analytics',
       update_time = NOW()
 WHERE module_code = 'system'
   AND permission_prefix = 'metrics:'
   AND deleted = 0;

-- ④ 变更留痕
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT 'sys_permission（指标读码归属）',
       '(metrics:metric:view/list → analytics)',
       2,
       'SUCCESS',
       '修 T6/D7 的 403 根因：metrics:metric:view/list 原 module_code=system（只开给系统租户），'
       '业务租户超管按"已开通模块"动态取全集时永远取不到 ⇒ /erp/metrics/dashboard 必 403。'
       '改归 analytics（消费方是 ana:sales-analysis / analytics:sales-report 两个租户页）；'
       'detail/execute 保持 system（前端零调用，属平台侧运维）',
       NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM biz_migration_log
     WHERE source_table = 'sys_permission（指标读码归属）'
       AND target_table = '(metrics:metric:view/list → analytics)'
);

-- ⑤ 自检：断言归属不变量
DO $$
DECLARE
    v_bad       INTEGER;
    v_leaked    INTEGER;
    v_prefix    TEXT;
    v_tenant    BIGINT;
BEGIN
    -- 不变量 1：两个租户读码已归 analytics
    SELECT COUNT(*) INTO v_bad
      FROM sys_permission
     WHERE permission_code IN ('metrics:metric:view', 'metrics:metric:list')
       AND deleted = 0 AND module_code IS DISTINCT FROM 'analytics';
    IF v_bad > 0 THEN
        RAISE EXCEPTION 'T6 处置失败：仍有 % 个租户读码未归入 analytics', v_bad;
    END IF;

    -- 不变量 2：平台运维码仍留在 system（不许顺手下放）
    SELECT COUNT(*) INTO v_leaked
      FROM sys_permission
     WHERE permission_code IN ('metrics:metric:detail', 'metrics:metric:execute')
       AND deleted = 0 AND module_code IS DISTINCT FROM 'system';
    IF v_leaked > 0 THEN
        RAISE EXCEPTION 'T6 处置越界：平台运维码 detail/execute 被改出了 system（% 个）', v_leaked;
    END IF;

    -- 不变量 3：前缀兜底已同步
    SELECT module_code INTO v_prefix
      FROM sys_module_permission
     WHERE permission_prefix = 'metrics:' AND deleted = 0
     LIMIT 1;
    IF v_prefix IS DISTINCT FROM 'analytics' THEN
        RAISE EXCEPTION 'T6 处置失败：sys_module_permission 的 metrics: 前缀仍指向 %', COALESCE(v_prefix, '<无>');
    END IF;

    -- 不变量 4：任一开通 analytics 的租户，其超管全集必须包含 metrics:metric:view
    FOR v_tenant IN
        SELECT DISTINCT tm.tenant_id
          FROM sys_tenant_module tm
         WHERE tm.module_code = 'analytics' AND tm.status = 0 AND tm.deleted = 0
    LOOP
        IF NOT EXISTS (
            SELECT 1 FROM sys_permission p
             WHERE p.permission_code = 'metrics:metric:view'
               AND p.deleted = 0 AND p.status = 0
               AND (p.module_code = 'base'
                    OR p.module_code IN (SELECT tm2.module_code FROM sys_tenant_module tm2
                                          WHERE tm2.tenant_id = v_tenant
                                            AND tm2.status = 0 AND tm2.deleted = 0))
        ) THEN
            RAISE EXCEPTION 'T6 处置失败：租户 % 已开通 analytics，但其超管全集仍取不到 metrics:metric:view', v_tenant;
        END IF;
    END LOOP;

    RAISE NOTICE 'V11.595.0 自检通过：metrics 读码归 analytics，业务租户超管可见指标看板';
END $$;
