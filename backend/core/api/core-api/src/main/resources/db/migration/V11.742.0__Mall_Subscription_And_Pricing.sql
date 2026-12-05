-- ══════════════════════════════════════════════════════════════════════════════
-- 商城订阅（SKU 额度 + 年费）· 2026-12-05 用户口径
--
--   · 三档都能使用商城；企业版不建订阅、无限量免费；
--   · 基础版/专业版：
--       ≤100 SKU     免费，按年点击续订，累计最多免费 3 年；
--       ≤1000 SKU    500 元/年；
--       >1000 SKU    1000 元/年。
--   · 购买支持「平台确认（线下）」与「在线支付（渠道后接）」两种模式；
--   · 到期停用商城；未到期超额度只允许查看/下架，禁止新增上架。
--
-- 本迁移：
--   ① 建 mall_subscription / mall_purchase_order；
--   ② 给所有非系统租户开通 trade 模块（三档都能用商城）；
--   ③ 初始化存量租户的订阅（企业版无限免费；其余免费 100 SKU / 1 年 / 已用 1 年）；
--   ④ 新增「交易 → 商城管理 → 商城订阅」菜单与权限码。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 订阅表 ──────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS mall_subscription (
    id               BIGINT PRIMARY KEY,
    tenant_id        BIGINT       NOT NULL,
    deleted          INTEGER      NOT NULL DEFAULT 0,
    plan_type        VARCHAR(20)  NOT NULL DEFAULT 'FREE',   -- FREE / PAID / ENTERPRISE
    sku_limit        INTEGER      NOT NULL DEFAULT 100,
    annual_price     BIGINT       NOT NULL DEFAULT 0,        -- 分；0=免费
    start_time       TIMESTAMP,
    expire_time      TIMESTAMP,
    free_years_used  INTEGER      NOT NULL DEFAULT 0,
    status           INTEGER      NOT NULL DEFAULT 1,        -- 1=启用
    last_reminder_date DATE,
    create_time      TIMESTAMP    DEFAULT now(),
    update_time      TIMESTAMP    DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_mall_subscription_tenant
    ON mall_subscription (tenant_id) WHERE deleted = 0;
COMMENT ON TABLE mall_subscription IS '商城订阅：SKU 额度、年费与到期时间';

CREATE TABLE IF NOT EXISTS mall_purchase_order (
    id                 BIGINT PRIMARY KEY,
    tenant_id          BIGINT       NOT NULL,
    deleted            INTEGER      NOT NULL DEFAULT 0,
    order_no           VARCHAR(64)  NOT NULL,
    sku_limit          INTEGER      NOT NULL,
    annual_price       BIGINT       NOT NULL DEFAULT 0,      -- 分
    years              INTEGER      NOT NULL DEFAULT 1,
    pay_mode           VARCHAR(20)  NOT NULL DEFAULT 'OFFLINE', -- OFFLINE / ONLINE
    channel            VARCHAR(20),
    payment_request_id BIGINT,
    status             INTEGER      NOT NULL DEFAULT 0,      -- 0待支付 1已支付 2已取消 3已拒绝 4退款中 5已退款
    requested_by       BIGINT,
    confirmed_by       BIGINT,
    confirmed_time     TIMESTAMP,
    remark             VARCHAR(500),
    create_time        TIMESTAMP    DEFAULT now(),
    update_time        TIMESTAMP    DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_mall_purchase_order_no
    ON mall_purchase_order (order_no) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_mall_purchase_order_tenant
    ON mall_purchase_order (tenant_id, status) WHERE deleted = 0;
COMMENT ON TABLE mall_purchase_order IS '商城订阅购买/续费订单（线下确认与在线支付共用）';

-- ── ② 三档都能使用商城：给所有非系统租户开通 trade ───────────────────────────
-- 先复活墓碑行
UPDATE sys_tenant_module tm
SET deleted = 0, status = 0, update_time = now()
FROM sys_tenant t, sys_module m
WHERE tm.tenant_id = t.id
  AND tm.module_code = 'trade'
  AND t.deleted = 0 AND t.id <> 1
  AND m.module_code = 'trade' AND m.deleted = 0
  AND tm.deleted = 1
  AND NOT EXISTS (
      SELECT 1 FROM sys_tenant_module a
       WHERE a.tenant_id = tm.tenant_id AND a.module_code = 'trade' AND a.deleted = 0
  );

-- 再插入完全缺失的行
INSERT INTO sys_tenant_module
    (id, tenant_id, deleted, create_time, update_time,
     module_code, module_name, purchase_type, status)
SELECT base.max_id + row_number() OVER (ORDER BY t.id),
       t.id, 0, now(), now(), 'trade', m.module_name, 'permanent', 0
  FROM sys_tenant t
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_tenant_module) AS base
  JOIN sys_module m ON m.module_code = 'trade' AND m.deleted = 0
 WHERE t.deleted = 0 AND t.id <> 1
   AND NOT EXISTS (
       SELECT 1 FROM sys_tenant_module tm
        WHERE tm.tenant_id = t.id AND tm.module_code = 'trade'
   );

-- ── ③ 初始化存量租户订阅 ─────────────────────────────────────────────────────
INSERT INTO mall_subscription
    (id, tenant_id, deleted, plan_type, sku_limit, annual_price,
     start_time, expire_time, free_years_used, status, create_time, update_time)
SELECT base.max_id + row_number() OVER (ORDER BY t.id),
       t.id,
       0,
       CASE WHEN t.level = 'enterprise' THEN 'ENTERPRISE' ELSE 'FREE' END,
       CASE WHEN t.level = 'enterprise' THEN 2147483647 ELSE 100 END,
       0,
       now(),
       CASE WHEN t.level = 'enterprise' THEN NULL ELSE now() + interval '1 year' END,
       CASE WHEN t.level = 'enterprise' THEN 0 ELSE 1 END,
       1,
       now(),
       now()
  FROM sys_tenant t
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM mall_subscription) AS base
 WHERE t.deleted = 0 AND t.id <> 1
   AND NOT EXISTS (
       SELECT 1 FROM mall_subscription s
        WHERE s.tenant_id = t.id AND s.deleted = 0
   );

-- ── ④ 菜单：交易 → 商城管理 → 商城订阅 ───────────────────────────────────────
INSERT INTO sys_menu (id, tenant_id, parent_id, deleted, create_time, update_time,
                      menu_name, menu_code, menu_type, path, component, route_name, redirect,
                      icon, sort, is_external, is_cache, visible, status, client_type,
                      remark, biz_flow_tag, display_group, display_mode, menu_level, module_code)
VALUES
    (80482, 0, 61509, 0, now(), now(),
     '商城订阅', 'trade:subscription', 1, 'trade/subscription', 'views/trade/subscription/index.vue',
     'TradeSubscription', '', 'CreditCardOutlined', 50, 0, 1, 1, 1, 'tenant-admin',
     '', '', 0, 0, 0, 'trade')
ON CONFLICT (id) DO NOTHING;

-- ── ⑤ 权限码 ─────────────────────────────────────────────────────────────────
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status, module_code)
SELECT v.id, 1, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0, 'trade'
FROM (VALUES
    (921001::BIGINT, '商城订阅查看', 'trade:subscription:view',     '/api/mall-subscription', 'GET',  950),
    (921002::BIGINT, '商城订阅免费续订', 'trade:subscription:renew',   '/api/mall-subscription/free-renew', 'POST', 951),
    (921003::BIGINT, '商城订阅购买', 'trade:subscription:purchase', '/api/mall-subscription/purchase', 'POST', 952),
    (921004::BIGINT, '商城订阅订单确认', 'trade:subscription:confirm', '/api/mall-subscription/orders/{id}/confirm', 'POST', 953),
    (921005::BIGINT, '商城订阅退款', 'trade:subscription:refund',  '/api/mall-subscription/orders/{id}/refund', 'POST', 954)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 超管：全部
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + row_number() OVER (ORDER BY p.id),
       1, p.id, 1, now()
  FROM sys_permission p
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission) AS base
 WHERE p.permission_code LIKE 'trade:subscription:%' AND p.deleted = 0
   AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- 租户管理员：查看 / 免费续订 / 购买（确认与退款属平台）
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + row_number() OVER (ORDER BY r.id, p.id),
       r.id, p.id, r.tenant_id, now()
  FROM sys_role r
  CROSS JOIN sys_permission p
  CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission) AS base
 WHERE r.deleted = 0 AND r.role_code = 'TENANT_ADMIN'
   AND p.deleted = 0
   AND p.permission_code IN ('trade:subscription:view',
                             'trade:subscription:renew',
                             'trade:subscription:purchase')
   AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp WHERE rp.role_id = r.id AND rp.permission_id = p.id);

-- ── ⑥ 自检 ───────────────────────────────────────────────────────────────────
DO $$
DECLARE
    n int;
BEGIN
    -- 6.1 所有非系统租户都必须有 trade 和一条订阅
    SELECT count(*) INTO n
      FROM sys_tenant t
     WHERE t.deleted = 0 AND t.id <> 1
       AND NOT EXISTS (SELECT 1 FROM sys_tenant_module tm
                        WHERE tm.tenant_id = t.id AND tm.module_code = 'trade'
                          AND tm.deleted = 0 AND tm.status = 0);
    IF n > 0 THEN
        RAISE EXCEPTION '仍有 % 个租户没有开通 trade', n;
    END IF;

    SELECT count(*) INTO n
      FROM sys_tenant t
     WHERE t.deleted = 0 AND t.id <> 1
       AND NOT EXISTS (SELECT 1 FROM mall_subscription s
                        WHERE s.tenant_id = t.id AND s.deleted = 0);
    IF n > 0 THEN
        RAISE EXCEPTION '仍有 % 个租户没有商城订阅', n;
    END IF;

    -- 6.2 菜单与 5 个权限码必须存在
    IF NOT EXISTS (SELECT 1 FROM sys_menu WHERE id = 80482 AND deleted = 0) THEN
        RAISE EXCEPTION '商城订阅菜单 80482 未登记';
    END IF;
    SELECT count(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'trade:subscription:%';
    IF n <> 5 THEN
        RAISE EXCEPTION '商城订阅权限码应为 5 条，实际 %', n;
    END IF;
END $$;
