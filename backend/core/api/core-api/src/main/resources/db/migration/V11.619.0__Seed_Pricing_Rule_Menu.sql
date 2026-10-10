-- ============================================================
-- D1-B1 结构化定价规则引擎：前端「价格规则」菜单种子
--
-- ## 背景
--   V11.618.0 已建好 pricing_rule 系列 4 张表与 5 个权限码（133000~133004），
--   但**没有登记前端菜单** —— 后端能力齐了、用户点不到。本迁移只补菜单，不动表与权限码。
--
-- ## 逐列口径（对齐 V11.616.0 / V11.533.0）
--   · 挂载点：资料(60011) → 商品管理(61101) 下的叶子，sort=7（紧随 70506「价格审批」之后）。
--   · client_type = 'tenant-admin'：前端 pc-admin 固定请求 /menu/user/mega/tenant-admin。
--   · menu_level = 1（叶子）；display_group = 0（内页）。
--   · module_code = 'master-data'：61101 子树在 V11.529.0 已回填为 master-data，
--     且 master-data 已在 sys_module 注册（V11.454.0），满足 tools/audit-module-ownership.py。
--   · menu_code = 'pricing:rule'：与后端权限码 `pricing:rule:*` 的冒号前缀对齐。
--     菜单可见性由 MenuPermissionDeriver 从 sys_permission 派生（前缀展开
--     `pricing:rule:list` → `pricing:rule:list` / `pricing:rule` / `pricing`），
--     故 menu_code 取 `pricing:rule` 必被覆盖；末尾自检查此不变量。
--   · component = 'views/md/pricing-rule/index.vue'：与 dynamicRoutes.ts 的 componentMap
--     手工登记键（md/pricing-rule 与 md/pricing-rule/index）对应，缺一则渲染「页面组件未找到」。
--   · path = 'md/pricing-rule'。
--
-- ## 已知遗留（本迁移不处理，留待 D1 后续评审）
--   V11.618.0 的 5 个权限码 module_code 为空，且 sys_module_permission 无 `pricing:` 前缀映射；
--   本迁移不擅自补 module_code（避免替业务决定归属），如需纳入模块门请另起迁移裁定。
--
-- ## 幂等
--   ON CONFLICT (id) DO NOTHING；自检只断言不变量。
--
-- 【回滚】DELETE FROM sys_menu WHERE id = 81310;
-- ============================================================

INSERT INTO sys_menu
  (id, tenant_id, parent_id, deleted, create_time, update_time,
   menu_name, menu_code, menu_type, path, component, route_name, redirect, icon,
   sort, is_external, is_cache, visible, status, client_type, remark,
   display_group, menu_level, module_code)
VALUES
  (81310, 0, 61101, 0, now(), now(),
   '价格规则', 'pricing:rule', 1,
   'md/pricing-rule', 'views/md/pricing-rule/index.vue', 'MdPricingRule', NULL, 'DollarOutlined',
   7, 0, 1, 1, 1, 'tenant-admin', '结构化定价规则引擎（B-1）：适用范围 + 条件 + 动作，支持取价预览命中链',
   0, 1, 'master-data')
ON CONFLICT (id) DO NOTHING;

-- ── 自检：只断言不变量 ──
DO $$
DECLARE
    v_menu   INTEGER;
    v_module INTEGER;
    v_perm   INTEGER;
BEGIN
    -- 1) 叶子已挂到「商品管理(61101)」且归属/组件正确
    SELECT COUNT(*) INTO v_menu
      FROM sys_menu m
      JOIN sys_menu p ON p.id = m.parent_id AND p.deleted = 0
     WHERE m.id = 81310 AND m.deleted = 0
       AND p.id = 61101
       AND m.parent_id = 61101
       AND m.client_type = 'tenant-admin'
       AND m.module_code = 'master-data'
       AND m.menu_code = 'pricing:rule'
       AND m.component = 'views/md/pricing-rule/index.vue';
    IF v_menu <> 1 THEN
        RAISE EXCEPTION '自检失败：价格规则菜单 81310 未正确挂载到 61101（或 client_type/module_code/menu_code/component 不对）';
    END IF;

    -- 2) module_code 必须在 sys_module 里注册（audit-module-ownership.py 同口径）
    SELECT COUNT(*) INTO v_module FROM sys_module
     WHERE module_code = 'master-data' AND deleted = 0;
    IF v_module <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_module 里没有注册 master-data 模块';
    END IF;

    -- 3) menu_code 必须有对应权限码前缀（否则菜单对谁都不可见）
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'pricing:rule:%';
    IF v_perm < 5 THEN
        RAISE EXCEPTION '自检失败：pricing:rule:* 权限码不足（% 个，期望 ≥5）—— 菜单可见性派生会失效', v_perm;
    END IF;

    RAISE NOTICE 'V11.619.0 自检通过：价格规则菜单 81310 已就位，pricing:rule 权限码前缀齐备';
END $$;
