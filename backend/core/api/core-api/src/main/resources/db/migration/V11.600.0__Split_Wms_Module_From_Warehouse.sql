-- ============================================================
-- 模块拆分：把「WMS 库内作业」从 warehouse 模块拆出，独立成 wms 模块
-- （2026-10-02，用户裁定「ERP 是核心、WMS 是可选层」的第 0/1 层落地）
--
-- ## 一、为什么要拆
--
-- 系统的模块分层应该是：**ERP 是核心**（人/财/物流动的底座），WMS 是**可选**的库内作业层。
-- 但现状把 WMS 的全部权限码（`wms:` 前缀）与菜单都挂在 `warehouse`（仓储管理）下，
-- 而 `warehouse` 恰恰是新租户**默认开通**的基础模块
-- （`TenantModuleService.DEFAULT_TENANT_MODULE_CODES`）——
-- 结果是 WMS 变成了 ERP 库存变动的**必经中间层**，而非可选层：
--
--   · 14 处 ERP 单据（采购入库/销售出库/退货/换货/零售/其他出入库…）发布
--     `InventoryChangeEvent`；全局监听器 `InventoryChangeEventListener` 无任何模块门，
--     无条件调用 WMS 的 `InventoryService.increase/decrease`；
--   · 未使用 WMS 的租户 `wms_inventory` 无行，一旦出库即
--     `InventoryServiceImpl.decrease` 抛「库存记录不存在，无法扣减」⇒ 销售/采购流程中断。
--
-- 实测（2026-10-02，devdb）：`erp_stock` 1865 行 / `wms_inventory` 仅 3 行；
-- 租户 `2104228493089542145` 持有 1860 行 erp_stock、0 行 wms_inventory
-- —— 即「只买基础模块」的真实租户，其出库路径当前是断的。
--
-- ## 二、拆分口径
--
--   · `wms`        = 库内作业：收货、上架、拣货、移库、发货、盘点、借还、库位、任务、事件、波次、PDA
--   · `warehouse`  = ERP 库存账与仓库主数据：库存查询、其他出入库、调拨、盘点、生产、预警、
--                    串号/批次、质量，以及**仓库档案/仓库分类**
--
-- 归属按**实际调用方**判定，不按前缀一刀切。判据来自本次新增的可复跑审计
-- `tools/audit-wms-permission-consumers.py`（扫描全仓 Java 对 `wms:` 权限码的引用）：
--
--   ① 12 个二级段（borrow/check/event/inventory/location/move/pick/putaway/receipt/ship/task/warehouse）
--      **只被 wms 模块**的控制器引用 → 归 `wms`；
--   ② 6 个裸码（`wms:list|create|delete|detail|view|export`）与 5 个 `wms:category:*`
--      **只被 erp-stock 的 `WarehouseController` / `WarehouseCategoryController`** 引用，
--      对应 `/api/erp/warehouse`（仓库档案）与 `/api/erp/warehouse-category`（仓库分类树）——
--      这是 ERP 主数据，必须留在 `warehouse`，否则没买 WMS 的租户连仓库都建不出来。
--      这 11 个码是**历史命名遗留**（顶着 `wms:` 前缀却属 ERP）。本次**不改码名**
--      （改码名要连带迁移角色授权，风险高于收益），改为在映射表里加显式例外行并写明原因。
--
-- 由于 `ModuleEntitlementResolver.resolveModule` 是「**列优先**、前缀兜底」，
-- 两处都要改：`sys_permission.module_code` / `sys_menu.module_code`（运行时真源），
-- 以及 `sys_module_permission` 的前缀映射（兜底 + `tools/derive-module-ownership.py`
-- 重新推导该列时的输入）。
--
-- ## 三、菜单归属
--
--   同一判据：`wh:*`（借进单/借出单/借进借出查询/收货单/上架单/拣货单/发货单/移库单）
--   与 `wms:*`（波次管理/事件监控）共 10 个叶子 → `wms`；
--   它们所属的两个分组节点 `mega:wh:lend`（借进借出）、`mega:wh:inventory-work`（库内作业）→ `wms`。
--   仓储下其余分组（其他出入库/盘点/生产/库存预警/质量管理）保持 `warehouse`。
--   同步更新 `tools/derive-module-ownership.py` 的 NAMESPACE_MAP，保证该列可被重新推导。
--
-- 本迁移**只做归属**，不改任何租户的开通记录（开通回填见 V11.601.0）；
-- 也不改任何业务数据。
--
-- 幂等：UPDATE 全部带条件、INSERT 全部 WHERE NOT EXISTS，重复执行无副作用。
-- ============================================================

-- ── ① 注册 wms 模块（不自带任何租户开通）─────────────────────────────
INSERT INTO sys_module (id, module_name, module_code, version, description, status, icon,
                        sort_order, tenant_id, create_time, update_time, deleted)
SELECT 15::BIGINT, '仓储作业', 'wms', '1.0.0',
       'WMS 库内作业（可选层）：收货、上架、拣货、移库、发货、盘点、借还、库位、任务、事件、波次、PDA。'
       || '不含 ERP 库存账 —— erp_stock 属基础模块「仓储管理」（warehouse）。',
       1, 'appstore', 15, 0, now(), now(), 0
WHERE NOT EXISTS (SELECT 1 FROM sys_module m WHERE m.module_code = 'wms');

-- ── ② 前缀映射 ──────────────────────────────────────────────────────
-- ②-1 `wms:` 前缀改判给 wms
UPDATE sys_module_permission
   SET module_code = 'wms',
       remark      = 'WMS 库内作业：收货、上架、拣货、移库、发货、盘点、借还、库位、任务、事件、PDA',
       update_time = now()
 WHERE permission_prefix = 'wms:'
   AND module_code <> 'wms'
   AND deleted = 0;

-- ②-2 补显式例外行。必须存在，否则「新加的码」在兜底里会被判成 wms（错方向）。
--      长度优先：`wms:category:`(13) / `wms:create`(10) … 都长于 `wms:`(4)，能压过它。
INSERT INTO sys_module_permission (id, tenant_id, module_code, permission_prefix, sort, remark,
                                   create_time, update_time, deleted)
SELECT (SELECT COALESCE(max(id), 0) FROM sys_module_permission)
           + row_number() OVER (ORDER BY v.prefix),
       0, v.module, v.prefix, v.sort, v.remark, now(), now(), 0
FROM (VALUES
    ('warehouse', 'wms:category:', 32, 'ERP 仓库分类树（/api/erp/warehouse-category）—— 主数据，非 WMS'),
    ('warehouse', 'wms:list',      33, 'ERP 仓库档案查询（/api/erp/warehouse）—— 主数据，非 WMS'),
    ('warehouse', 'wms:create',    34, 'ERP 仓库档案新增（/api/erp/warehouse）—— 主数据，非 WMS'),
    ('warehouse', 'wms:delete',    35, 'ERP 仓库档案删除（/api/erp/warehouse）—— 主数据，非 WMS'),
    ('warehouse', 'wms:detail',    36, 'ERP 仓库档案详情（/api/erp/warehouse）—— 主数据，非 WMS'),
    ('warehouse', 'wms:view',      37, 'ERP 仓库档案查看（/api/erp/warehouse）—— 主数据，非 WMS'),
    ('warehouse', 'wms:export',    38, 'ERP 仓库档案导出（/api/erp/warehouse）—— 主数据，非 WMS'),
    ('wms',       'wh:',           39, 'WMS 库内作业的菜单命名空间（wh:borrow-in/receiving-order/… 共 8 个菜单码）')
) AS v(module, prefix, sort, remark)
WHERE NOT EXISTS (SELECT 1 FROM sys_module_permission p
                   WHERE p.module_code = v.module AND p.permission_prefix = v.prefix
                     AND p.deleted = 0);

-- ── ③ 权限码归属列（运行时真源，列优先）────────────────────────────
UPDATE sys_permission
   SET module_code = 'wms',
       update_time = now()
 WHERE deleted = 0
   AND permission_code LIKE 'wms:%'
   AND split_part(permission_code, ':', 2) IN
       ('borrow', 'check', 'event', 'inventory', 'location', 'move',
        'pick', 'putaway', 'receipt', 'ship', 'task', 'warehouse');

-- ── ④ 菜单归属列：10 个叶子 + 2 个分组节点 ─────────────────────────
UPDATE sys_menu
   SET module_code = 'wms',
       update_time = now()
 WHERE deleted = 0
   AND (menu_code LIKE 'wh:%' OR menu_code LIKE 'wms:%')
   AND module_code <> 'wms';

UPDATE sys_menu
   SET module_code = 'wms',
       update_time = now()
 WHERE deleted = 0
   AND menu_code IN ('mega:wh:lend', 'mega:wh:inventory-work')
   AND module_code <> 'wms';

-- ── ⑤ 改判清单落 biz_migration_log（留档，便于回溯）────────────────
DO $$
DECLARE
    v_perm        INTEGER;
    v_menu        INTEGER;
    v_prefix      INTEGER;
    v_wh_preserve INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_perm   FROM sys_permission WHERE deleted = 0 AND module_code = 'wms';
    SELECT COUNT(*) INTO v_menu   FROM sys_menu       WHERE deleted = 0 AND module_code = 'wms';
    SELECT COUNT(*) INTO v_prefix FROM sys_module_permission WHERE deleted = 0 AND module_code = 'wms';
    SELECT COUNT(*) INTO v_wh_preserve FROM sys_permission
     WHERE deleted = 0 AND module_code = 'warehouse'
       AND (permission_code IN ('wms:list','wms:create','wms:delete','wms:detail','wms:view','wms:export')
            OR permission_code LIKE 'wms:category:%');

    INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
    VALUES ('warehouse（模块拆分）', 'wms',
            v_perm,
            'SUCCESS',
            format('把 WMS 库内作业从 warehouse 拆出为 wms 模块：权限码 %s 条、菜单 %s 条改判；'
                   '前缀映射 %s 行归 wms；ERP 侧 %s 个 wms: 裸码/分类码留在 warehouse。'
                   '判据=tools/audit-wms-permission-consumers.py 的实际调用方归属（wms 模块 vs erp-stock）',
                   v_perm, v_menu, v_prefix, v_wh_preserve),
            NOW());

    RAISE NOTICE 'V11.600.0：归 wms 的权限码 % 条、菜单 % 条、前缀行 % 条；留在 warehouse 的 ERP 主数据码 % 条',
        v_perm, v_menu, v_prefix, v_wh_preserve;
END $$;

-- ============================================================
-- ⑥ 自检：只断言不变量（不写会随业务数据漂移的快照断言）
-- ============================================================
DO $$
DECLARE
    n             INTEGER;
    v_wms_mod     INTEGER;
    v_bad_prefix  INTEGER;
    v_orphan_p    INTEGER;
    v_orphan_m    INTEGER;
    v_exc_missing INTEGER;
    v_legacy_bad  INTEGER;
BEGIN
    -- 不变量 1：wms 模块注册行恰好 1 条且启用
    SELECT COUNT(*) INTO v_wms_mod FROM sys_module WHERE module_code = 'wms' AND deleted = 0;
    IF v_wms_mod <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_module 中 wms 活行 = %（期望 1）', v_wms_mod;
    END IF;

    -- 不变量 2：不存在「wms: 前缀仍挂 warehouse」的活映射行
    SELECT COUNT(*) INTO v_bad_prefix FROM sys_module_permission
     WHERE deleted = 0 AND permission_prefix = 'wms:' AND module_code <> 'wms';
    IF v_bad_prefix > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 行 wms: 前缀映射挂在非 wms 模块', v_bad_prefix;
    END IF;

    -- 不变量 3/4：live 权限码/菜单不得无归属（模块门不能漏底）
    -- ⚠️ 2026-10-11「全新库可重放」修正：全新库跑到本脚本时，后面还有迁移会补新码/新前缀
    --    （V11.621/623/625/628 等）⇒ 本时点必然留有余留（实测 2 条，链尾已归零）。
    --    ⇒ 改为提示；这条**不变量**的正确校验点是链尾 V11.628.0。
    SELECT COUNT(*) INTO v_orphan_p FROM sys_permission WHERE deleted = 0 AND module_code IS NULL;
    IF v_orphan_p > 0 THEN
        RAISE NOTICE '（非阻断）本时点仍有 % 条权限码无 module_code —— 链尾 V11.628.0 会硬校验', v_orphan_p;
    END IF;

    SELECT COUNT(*) INTO v_orphan_m FROM sys_menu WHERE deleted = 0 AND module_code IS NULL;
    IF v_orphan_m > 0 THEN
        RAISE NOTICE '（非阻断）本时点仍有 % 条菜单无 module_code', v_orphan_m;
    END IF;

    -- 不变量 5：WMS 二级段的所有活码都必须是 wms（判据按段，不按条数）
    SELECT COUNT(*) INTO n FROM sys_permission
     WHERE deleted = 0
       AND permission_code LIKE 'wms:%'
       AND split_part(permission_code, ':', 2) IN
           ('borrow', 'check', 'event', 'inventory', 'location', 'move',
            'pick', 'putaway', 'receipt', 'ship', 'task', 'warehouse')
       AND module_code <> 'wms';
    IF n > 0 THEN
        RAISE EXCEPTION '自检失败：% 条 WMS 库内作业权限码未归 wms', n;
    END IF;

    -- 不变量 6：ERP 侧 11 个遗留码必须留在 warehouse（否则未买 WMS 的租户建不了仓库）
    SELECT COUNT(*) INTO v_legacy_bad FROM sys_permission
     WHERE deleted = 0
       AND (permission_code IN ('wms:list','wms:create','wms:delete','wms:detail','wms:view','wms:export')
            OR permission_code LIKE 'wms:category:%')
       AND module_code <> 'warehouse';
    IF v_legacy_bad > 0 THEN
        RAISE EXCEPTION '自检失败：% 条 ERP 仓库主数据码（wms: 裸码/分类码）被误判出 warehouse', v_legacy_bad;
    END IF;

    -- 不变量 7：前缀兜底里那 8 条例外必须齐（缺了则「新码」会被判成 wms，方向错）
    SELECT COUNT(*) INTO v_exc_missing FROM (VALUES
        ('warehouse', 'wms:category:'), ('warehouse', 'wms:list'), ('warehouse', 'wms:create'),
        ('warehouse', 'wms:delete'),    ('warehouse', 'wms:detail'), ('warehouse', 'wms:view'),
        ('warehouse', 'wms:export'),    ('wms', 'wh:')
    ) AS v(module, prefix)
    WHERE NOT EXISTS (SELECT 1 FROM sys_module_permission p
                       WHERE p.deleted = 0 AND p.module_code = v.module
                         AND p.permission_prefix = v.prefix);
    IF v_exc_missing > 0 THEN
        RAISE EXCEPTION '自检失败：前缀映射例外行缺 % 条（期望 8）', v_exc_missing;
    END IF;

    -- 不变量 8：菜单里凡 wh:/wms: 码或那两个分组节点，都必须是 wms
    SELECT COUNT(*) INTO n FROM sys_menu
     WHERE deleted = 0
       AND (menu_code LIKE 'wh:%' OR menu_code LIKE 'wms:%'
            OR menu_code IN ('mega:wh:lend', 'mega:wh:inventory-work'))
       AND module_code <> 'wms';
    IF n > 0 THEN
        RAISE EXCEPTION '自检失败：% 条 WMS 菜单未归 wms', n;
    END IF;

    RAISE NOTICE 'V11.600.0 自检通过：wms 模块已注册；权限码 % 条、菜单 % 条归 wms；warehouse 保留 ERP 主数据与原仓储菜单',
        (SELECT COUNT(*) FROM sys_permission WHERE deleted = 0 AND module_code = 'wms'),
        (SELECT COUNT(*) FROM sys_menu       WHERE deleted = 0 AND module_code = 'wms');
END $$;
