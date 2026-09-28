-- ══════════════════════════════════════════════════════════════════════════════
-- 租户级预置角色的「单据类型」授权补齐
--
-- ── 问题（2026-09-27 实测）───────────────────────────────────────────────
-- `sys_role_bill_type` 全库只有 5 行，全部属于系统租户的 SUPER_ADMIN。
-- 而前端 `checkRouteAccess()` 对带 `meta.billType` 的路由是 **fail-closed**：
--
--     if (billType) {
--       if (!new Set(userStore.billTypes).has(billType)) return false   // ← 跳 /403
--     }
--
-- 于是**任何没有单据类型授权的角色**，一打开销售订单/采购订单/库存等页面就被弹到 403
-- ——租户管理员登录后「看不出任何数据」，正是这个原因（配合当时另外两处 system:* 误拦）。
--
-- 为什么新租户会全空：`TenantRoleInitializer` 复制角色时只复制了 `sys_role_permission`，
-- **漏了 `sys_role_bill_type`**；而前端又没有任何配置该授权的入口 ⇒ 空就是永久空。
-- （同一类缺陷：只做了「主体」的复制，忘了关联表 —— 见镜像/双写对称性那一批教训。）
--
-- ── 取值域 ────────────────────────────────────────────────────────────────
-- 后端菜单/前端 `routeBillTypeMap` 实际使用到的只有 5 个码，与系统租户 SUPER_ADMIN
-- 持有的完全一致：`504 采购订单 / 601 销售出库·库存 / 604 销售订单 / 801 收款 / 802 付款`。
-- `permission_level` 沿用现有值 3（完全权限）。
--
-- ── 口径：给预置角色「宽松默认」而不是只给 TENANT_ADMIN ──────────────────
-- `sys_role_bill_type` 是**在功能权限之外**再加一层单据类型限制，本意是「收紧」；
-- 未配置时的前端行为却是「全禁」。预置角色能做什么已经由 `sys_role_permission`
-- 精确控制（如 SALES_REP 只有销售域的码），这层再全禁只会表现为「页面莫名打不开」。
-- 故给全部租户级预置角色配上完整值域 —— 宽松默认 + 将来按需收紧，
-- 比「默认锁死、且没有配置入口」安全。
--
-- 幂等：按 (role_id, bill_type) 判重；主键走序列，且先把序列对齐到表内最大值
--        （本表历史行是硬编码 id 插的，序列落后 —— 不修会直接撞 pkey，同 V11.534.0 的教训）。
-- ══════════════════════════════════════════════════════════════════════════════

SELECT setval('sys_role_bill_type_id_seq',
              GREATEST((SELECT COALESCE(MAX(id), 0) FROM sys_role_bill_type), 1));

INSERT INTO sys_role_bill_type
    (role_id, bill_type, permission_level, tenant_id, created_by, create_time, update_time)
SELECT r.id, v.bt, 3, r.tenant_id, NULL, now(), now()
FROM sys_role r
CROSS JOIN (VALUES ('504'), ('601'), ('604'), ('801'), ('802')) AS v(bt)
WHERE r.deleted = 0
  AND r.scope = 'TENANT'
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_bill_type x
       WHERE x.role_id = r.id AND x.bill_type = v.bt
  );

-- 自检：每个租户级角色都应持有全部 5 个单据类型
DO $$
DECLARE
    targets integer := 5;
    bad     text;
BEGIN
    SELECT string_agg(r.tenant_id::text || '/' || r.role_code, ', ')
      INTO bad
      FROM sys_role r
     WHERE r.deleted = 0 AND r.scope = 'TENANT'
       AND (SELECT count(*) FROM sys_role_bill_type x WHERE x.role_id = r.id) < targets;

    IF bad IS NOT NULL THEN
        RAISE EXCEPTION '以下租户级角色缺少单据类型授权（应各 % 个）：%', targets, bad;
    END IF;

    RAISE NOTICE '租户级角色的单据类型授权补齐完成';
END $$;
