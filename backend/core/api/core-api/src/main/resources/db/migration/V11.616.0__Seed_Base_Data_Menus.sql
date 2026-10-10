-- ============================================================
-- E5 基础档案（设计书批 1）菜单种子
--
-- 结构：在「资料(60011)」下新增二级组 61108「基础档案」，
--       其下 5 个叶子页（币种 / 汇率 / 税码 / 成本中心 / 原因码）。
--
-- ## 逐列口径（对齐 V11.533.0）
--   · client_type = 'tenant-admin'：前端 pc-admin 固定请求
--     `/menu/user/mega/tenant-admin`（dynamicRoutes.ts 顶部 CLIENT_TYPE）；
--     且 V6.23.0 已把全库 pc-admin 统一改为 tenant-admin。
--   · menu_level：二级组 = 0，叶子 = 1（与 V11.533.0 的叶子写法一致）。
--   · module_code = 'master-data'：`md:` 前缀在 sys_module_permission 里映射到
--     master-data（V11.454.0），否则 tools/audit-module-ownership.py --check 会拦。
--   · menu_code = `md:<资源>`：与权限码 `md:<资源>:*` 冒号前缀对齐，
--     菜单可见性由 MenuPermissionDeriver 从 sys_permission 派生 —— 故 V11.615.0
--     必须已插入这 5 个前缀的权限码，否则菜单对谁都不显示（末尾自检会查）。
--   · component 路径统一为 `views/md/basedata/<x>/index.vue`（前端按此建文件）。
--
-- ## 幂等
--   ON CONFLICT (id) DO NOTHING；自检只断言不变量。
--
-- ## 为什么**不**写 sys_tenant_menu
--   该表是平台 → 租户的菜单授权集（系统模块「模块授权」页维护）。平台口径：
--   租户在 sys_tenant_menu 里一行都没有时按「平台尚未配置」放行
--   （SysMenuServiceImpl.getUserMegaMenus 的过渡口径），且近期新增菜单的迁移
--   （V11.533.0 / V11.417.0 / V11.419.0）均不写该表。故本迁移同样不写；
--   菜单范围的权益闸门现由模块 entitlement（sys_tenant_module + sys_module_permission）承担。
--
-- 【回滚】DELETE FROM sys_menu WHERE id IN (61108, 81300, 81301, 81302, 81303, 81304);
-- ============================================================

-- ── 1) 二级组「基础档案」 ──
INSERT INTO sys_menu
  (id, tenant_id, parent_id, deleted, create_time, update_time,
   menu_name, menu_code, menu_type, sort, visible, status,
   client_type, display_group, menu_level, module_code, remark)
VALUES
  (61108, 0, 60011, 0, now(), now(),
   '基础档案', 'mega:md:basedata', 0, 450, 1, 1,
   'tenant-admin', 0, 0, 'master-data', '全局参考数据：币种 / 汇率 / 税码 / 成本中心 / 原因码')
ON CONFLICT (id) DO NOTHING;

-- ── 2) 5 个叶子页 ──
INSERT INTO sys_menu
  (id, tenant_id, parent_id, deleted, create_time, update_time,
   menu_name, menu_code, menu_type, path, component, route_name, redirect, icon,
   sort, is_external, is_cache, visible, status, client_type, remark,
   display_group, menu_level, module_code)
VALUES
  (81300, 0, 61108, 0, now(), now(),
   '币种', 'md:currency', 1,
   'md/currency', 'views/md/basedata/currency/index.vue', 'MdCurrency', NULL, 'DollarOutlined',
   1, 0, 1, 1, 1, 'tenant-admin', 'ISO 4217 币种档案',
   0, 1, 'master-data'),
  (81301, 0, 61108, 0, now(), now(),
   '汇率', 'md:exchange-rate', 1,
   'md/exchange-rate', 'views/md/basedata/exchange-rate/index.vue', 'MdExchangeRate', NULL, 'SwapOutlined',
   2, 0, 1, 1, 1, 'tenant-admin', '汇率档案（按生效日期取最近一条）',
   0, 1, 'master-data'),
  (81302, 0, 61108, 0, now(), now(),
   '税码', 'md:tax-code', 1,
   'md/tax-code', 'views/md/basedata/tax-code/index.vue', 'MdTaxCode', NULL, 'PercentageOutlined',
   3, 0, 1, 1, 1, 'tenant-admin', '税码档案（增值税/消费税，进项/销项）',
   0, 1, 'master-data'),
  (81303, 0, 61108, 0, now(), now(),
   '成本中心', 'md:cost-center', 1,
   'md/cost-center', 'views/md/basedata/cost-center/index.vue', 'MdCostCenter', NULL, 'ApartmentOutlined',
   4, 0, 1, 1, 1, 'tenant-admin', '成本中心档案（树形）',
   0, 1, 'master-data'),
  (81304, 0, 61108, 0, now(), now(),
   '原因码', 'md:reason-code', 1,
   'md/reason-code', 'views/md/basedata/reason-code/index.vue', 'MdReasonCode', NULL, 'TagOutlined',
   5, 0, 1, 1, 1, 'tenant-admin', '原因码档案（调整/盘盈亏/退货/差异）',
   0, 1, 'master-data')
ON CONFLICT (id) DO NOTHING;

-- ── 3) 自检：只断言不变量 ──
DO $$
DECLARE
    v_group INTEGER;
    v_leaves INTEGER;
    v_module INTEGER;
    v_perm  INTEGER;
BEGIN
    -- 1) 二级组已挂到「资料(60011)」且归属正确
    SELECT COUNT(*) INTO v_group
      FROM sys_menu m
      JOIN sys_menu p ON p.id = m.parent_id AND p.deleted = 0
     WHERE m.id = 61108 AND m.deleted = 0
       AND m.client_type = 'tenant-admin' AND m.module_code = 'master-data'
       AND p.id = 60011;
    IF v_group <> 1 THEN
        RAISE EXCEPTION '自检失败：基础档案菜单组 61108 未正确挂载到 60011（或 client_type/module_code 不对）';
    END IF;

    -- 2) 5 个叶子页都在，且 client_type / module_code / component 前缀正确
    SELECT COUNT(*) INTO v_leaves
      FROM sys_menu
     WHERE parent_id = 61108 AND deleted = 0
       AND client_type = 'tenant-admin' AND module_code = 'master-data'
       AND component LIKE 'views/md/basedata/%/index.vue';
    IF v_leaves <> 5 THEN
        RAISE EXCEPTION '自检失败：基础档案叶子页只有 % 个（期望 5）', v_leaves;
    END IF;

    -- 3) module_code 必须在 sys_module 里注册（audit-module-ownership.py 同口径）
    SELECT COUNT(*) INTO v_module FROM sys_module
     WHERE module_code = 'master-data' AND deleted = 0;
    IF v_module <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_module 里没有注册 master-data 模块';
    END IF;

    -- 4) 每个 menu_code 都有对应的 `md:<资源>:*` 权限码（否则菜单对谁都不可见）
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE deleted = 0 AND (
              permission_code LIKE 'md:currency:%'      OR
              permission_code LIKE 'md:exchange-rate:%' OR
              permission_code LIKE 'md:tax-code:%'      OR
              permission_code LIKE 'md:cost-center:%'   OR
              permission_code LIKE 'md:reason-code:%');
    IF v_perm < 20 THEN
        RAISE EXCEPTION '自检失败：基础档案权限码不足（% 个，期望 ≥20）—— 菜单可见性派生会失效', v_perm;
    END IF;

    RAISE NOTICE 'V11.616.0 自检通过：菜单组 61108 与 5 个叶子页已就位，权限码前缀齐备';
END $$;
