-- 回收旧取价引擎（PriceEngineController）遗留的权限码（2026-10-10，D1 清旧取价引擎）
--
-- 【背景】PriceEngineController（`/api/v1/price-engine` 家族：calculate / simulate / optimize /
--   history / statistics / strategies / validate / cache / health）已随旧引擎删除 —— 该引擎
--   从未装载规则（规则表 0 行、`IPriceRuleEngine.loadRules` 全仓无调用方），其客户等级折扣 /
--   数量折扣是硬编码编造值，业务早已改用 `PricingService`。**端点已删除，权限一并回收**，
--   否则权限矩阵里会留下"授权了却点了 404"的死码。
--
-- 【范围 —— 只这三个码，绝不误伤在用控制器】
--   pricing:engine:execute / pricing:engine:list / pricing:engine:view
--   由 V11.466.0 以 id 117000~117002 插入，并绑定给超管角色。
--   ⚠️ 同批（V11.466.0）的 `pricing:price:*` / `pricing:strategy:*` / `pricing:tier:*` /
--      `product:grade-price:*` **仍被保留的** PricingController / PriceStrategyConfigController /
--      PriceTierController / ProductGradePriceController 使用，**不得删除**。
--   ⚠️ PriceTierController 虽同样挂在 `/api/v1/price-engine/tiers` 前缀下，但它**是活端点**，
--      其 `pricing:tier:*` 码必须保留。
--
-- 【表结构口径】绑定关系实际落在 `sys_role_permission(role_id, permission_id)`，**不是**
--   `sys_role_menu`（后者绑 menu_id、无权限列）—— 以 V5.0.0 建表为准。
--
-- 【幂等】先删绑定、再删权限本体，均按 permission_code 反查；重复执行删除 0 行、不报错。
DO $$
DECLARE
    v_binds BIGINT;
    v_perms BIGINT;
BEGIN
    -- 1) 先删角色-权限绑定（按 permission_code 反查目标 id，避免硬编码 id 号段）
    WITH target AS (
        SELECT id FROM sys_permission
        WHERE permission_code IN ('pricing:engine:execute', 'pricing:engine:list', 'pricing:engine:view')
    )
    DELETE FROM sys_role_permission rp
    USING target t
    WHERE rp.permission_id = t.id;
    GET DIAGNOSTICS v_binds = ROW_COUNT;

    -- 2) 再删权限码本体
    DELETE FROM sys_permission
    WHERE permission_code IN ('pricing:engine:execute', 'pricing:engine:list', 'pricing:engine:view');
    GET DIAGNOSTICS v_perms = ROW_COUNT;

    RAISE NOTICE '旧取价引擎权限回收：删除角色-权限绑定 % 条、权限码 % 条', v_binds, v_perms;
END $$;
