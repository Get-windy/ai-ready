-- ══════════════════════════════════════════════════════════════════════════════
-- 租户套餐定价与操作员席位（2026-12-05 用户口径）
--
--   基础版：首年 99 元/年，续费 999 元/年，含 5 个操作员；
--   专业版：首年 999 元/年，续费 1999 元/年，含 10 个操作员；
--   企业版：4999 元/年，含 30 个操作员；
--   超出后每增加 1 个操作员 100 元/年；操作员离职可转让席位。
--
-- 本迁移：
--   ① sys_tenant_package 补 first_year_price / extra_user_price；
--   ② 更新三档价格与 included users（max_users）；
--   ③ tenant_plan_order 补首年标记、基础价、额外席位字段；
--   ④ 初始化/校准各非系统租户的 sys_tenant_quota.max_users。
-- ══════════════════════════════════════════════════════════════════════════════

ALTER TABLE sys_tenant_package ADD COLUMN IF NOT EXISTS first_year_price BIGINT;
ALTER TABLE sys_tenant_package ADD COLUMN IF NOT EXISTS extra_user_price BIGINT;

UPDATE sys_tenant_package SET
    price = 99900,          -- 续费 999 元
    first_year_price = 9900, -- 首年 99 元
    max_users = 5,
    extra_user_price = 10000,
    update_time = now()
WHERE package_code = 'basic' AND deleted = 0;

UPDATE sys_tenant_package SET
    price = 199900,          -- 续费 1999 元
    first_year_price = 99900, -- 首年 999 元
    max_users = 10,
    extra_user_price = 10000,
    update_time = now()
WHERE package_code = 'professional' AND deleted = 0;

UPDATE sys_tenant_package SET
    price = 499900,          -- 4999 元/年
    first_year_price = 499900,
    max_users = 30,
    extra_user_price = 10000,
    update_time = now()
WHERE package_code = 'enterprise' AND deleted = 0;

ALTER TABLE tenant_plan_order ADD COLUMN IF NOT EXISTS first_year INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tenant_plan_order ADD COLUMN IF NOT EXISTS base_price BIGINT;
ALTER TABLE tenant_plan_order ADD COLUMN IF NOT EXISTS extra_users INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tenant_plan_order ADD COLUMN IF NOT EXISTS included_users INTEGER;
ALTER TABLE tenant_plan_order ADD COLUMN IF NOT EXISTS extra_user_price BIGINT;

-- 校准存量租户配额：max_users = 当前档位包含的操作员数
-- （已有超额用户不删除；只是后续新增/启用会被席位上限拦住，需购买额外席位）
INSERT INTO sys_tenant_quota
    (tenant_id, tenant_name, tenant_code, max_users, max_storage, max_api_calls,
     used_users, used_storage, used_api_calls, create_time, update_time)
SELECT t.id, t.tenant_name, t.tenant_code, p.max_users,
       p.storage_quota || 'GB', p.api_call_limit,
       0, '0GB', 0, now(), now()
  FROM sys_tenant t
  JOIN sys_tenant_package p
    ON p.package_code = COALESCE(NULLIF(t.level, ''), 'basic')
   AND p.deleted = 0
 WHERE t.deleted = 0 AND t.id <> 1
   AND NOT EXISTS (SELECT 1 FROM sys_tenant_quota q WHERE q.tenant_id = t.id);

UPDATE sys_tenant_quota q
SET max_users = p.max_users,
    max_storage = p.storage_quota || 'GB',
    max_api_calls = p.api_call_limit,
    update_time = now()
  FROM sys_tenant t
  JOIN sys_tenant_package p
    ON p.package_code = COALESCE(NULLIF(t.level, ''), 'basic')
   AND p.deleted = 0
 WHERE q.tenant_id = t.id AND t.deleted = 0 AND t.id <> 1;

-- 自检
DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n FROM sys_tenant_package
     WHERE deleted = 0 AND (first_year_price IS NULL OR extra_user_price IS NULL);
    IF n > 0 THEN
        RAISE EXCEPTION '仍有 % 条套餐缺少首年价/额外席位价', n;
    END IF;

    SELECT count(*) INTO n FROM sys_tenant t
     WHERE t.deleted = 0 AND t.id <> 1
       AND NOT EXISTS (SELECT 1 FROM sys_tenant_quota q WHERE q.tenant_id = t.id);
    IF n > 0 THEN
        RAISE EXCEPTION '仍有 % 个租户缺少配额记录', n;
    END IF;
END $$;
