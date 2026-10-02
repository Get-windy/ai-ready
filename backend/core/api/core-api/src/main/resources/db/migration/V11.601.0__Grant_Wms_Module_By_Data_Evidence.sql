-- ============================================================
-- 按**数据证据**回填 wms 模块的租户开通（V11.600.0 拆出模块后的第二步）
-- （2026-10-02，用户裁定：ERP 是核心、WMS 是可选层）
--
-- ## 一、判据：租户在 WMS 轨有没有**实际使用痕迹**
--
--   证据 = 该租户在 `wms_inventory`（库位账）或 `wms_inventory_log`（库位流水）里有行。
--   实测（2026-10-02，devdb）：
--     · tenant_id = 1（系统租户）：wms_inventory 3 行、wms_inventory_log 104 行 ⇒ 开通；
--     · tenant_id = 2104228493089542145：两表均 **0 行** ⇒ **刻意不开通**。
--
--   为什么不做「全量回填」：新模块应当**可售、可选、默认不给**
--   （`TenantModuleService.DEFAULT_TENANT_MODULE_CODES` 是显式白名单，且明确
--   「以后新开发的模块也不拥有」）。给没有使用痕迹的租户凭空开通，等于替业务做加法。
--
--   而且租户 `2104228493089542145` 正是本次整改的**对照样本**：
--   它持有 1860 行 erp_stock、0 行 wms_inventory —— 「只买进销存基础模块」的真实租户。
--   它的采购入库 → 销售出库 → 退货全链路跑通，就是 L0-5 的验收闸门；
--   刻意不开通 wms，才让这条闸门有意义。
--
-- ## 二、开通过程不改任何业务数据
--
--   只插 `sys_tenant_module` 一行（status = 0 有效、purchase_type = permanent）。
--   库位账与 ERP 账的对齐是另一件事（对账/校准），不在本迁移内做。
--
-- 幂等：INSERT 带 NOT EXISTS，重复执行无副作用。
-- ============================================================

-- ── ① 给「有 WMS 使用痕迹」的租户开通 wms 模块 ──────────────────────
INSERT INTO sys_tenant_module (id, tenant_id, module_code, module_name, purchase_type,
                               expire_time, status, create_time, update_time, deleted)
SELECT (SELECT COALESCE(max(id), 9000000000000000000) FROM sys_tenant_module)
           + row_number() OVER (ORDER BY t.tenant_id),
       t.tenant_id,
       'wms',
       COALESCE((SELECT m.module_name FROM sys_module m WHERE m.module_code = 'wms' AND m.deleted = 0), '仓储作业'),
       'permanent', NULL, 0, now(), now(), 0
FROM (
    SELECT DISTINCT tenant_id FROM wms_inventory     WHERE tenant_id IS NOT NULL
    UNION
    SELECT DISTINCT tenant_id FROM wms_inventory_log WHERE tenant_id IS NOT NULL
) t
WHERE NOT EXISTS (SELECT 1 FROM sys_tenant_module m
                   WHERE m.tenant_id = t.tenant_id
                     AND m.module_code = 'wms'
                     AND m.deleted = 0);

-- ── ② 自检：只断言不变量 ────────────────────────────────────────────
DO $$
DECLARE
    n            INTEGER;
    v_granted    TEXT;
    v_missing    INTEGER;
BEGIN
    -- 不变量 1：wms 模块必须在 sys_module 注册（否则开通的是个不存在的模块码）
    SELECT COUNT(*) INTO n FROM sys_module WHERE module_code = 'wms' AND deleted = 0;
    IF n <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_module 中 wms 活行 = %（期望 1，V11.600.0 未生效？）', n;
    END IF;

    -- 不变量 2：凡在 WMS 轨有数据的租户，都必须已开通 wms（正向；不反向断言，
    --            因为平台运营之后可能给别的租户开通，那不算错）
    SELECT COUNT(*) INTO v_missing
      FROM (
        SELECT DISTINCT tenant_id FROM wms_inventory     WHERE tenant_id IS NOT NULL
        UNION
        SELECT DISTINCT tenant_id FROM wms_inventory_log WHERE tenant_id IS NOT NULL
      ) t
     WHERE NOT EXISTS (SELECT 1 FROM sys_tenant_module m
                        WHERE m.tenant_id = t.tenant_id
                          AND m.module_code = 'wms'
                          AND m.deleted = 0);
    IF v_missing > 0 THEN
        RAISE EXCEPTION '自检失败：% 个有 WMS 数据的租户未开通 wms 模块', v_missing;
    END IF;

    SELECT string_agg(DISTINCT m.tenant_id::text, ', ') INTO v_granted
      FROM sys_tenant_module m
     WHERE m.module_code = 'wms' AND m.deleted = 0;

    RAISE NOTICE 'V11.601.0：按数据证据开通 wms 模块的租户 = [%]；无 WMS 数据的租户保持未开通（走 ERP 直写）',
        COALESCE(v_granted, '(无)');
END $$;
