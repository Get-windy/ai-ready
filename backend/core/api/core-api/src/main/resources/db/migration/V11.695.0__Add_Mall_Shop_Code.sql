-- 商城店铺编码（2026-11-20）
--
-- 【背景】多租户商城的稳定店铺标识不能依赖域名：Shopify 用永久的
--   `{store}.myshopify.com` 作为租户标识，自定义域名只是可替换的外壳。
--   本项目同理：租户没有独立域名时，C 端用「店铺编码」进入店铺
--   （`/s/{shopCode}` 或 `?shop={shopCode}`），域名仅作可选增强。
--
-- 【口径】shop_code 为店铺对外唯一标识：
--   · 小写字母/数字/连字符，租户管理员可在「商城设置」修改；
--   · 迁移时按租户编码生成默认值（如 HZJDYPSH → hzjd 不强制，直接小写全码也可读）；
--   · 唯一索引只约束未删除行，允许店铺停用/重建。
--
-- 【兼容】auth_domain 保留，作为「可选自定义域名」；解析顺序 shop_code →
--   tenant_code → auth_domain → 租户 id。

ALTER TABLE tenant_shop_config
    ADD COLUMN IF NOT EXISTS shop_code VARCHAR(64);

-- 初始值：优先用租户编码的小写形式；没有租户行时用 shop-{id} 兜底
UPDATE tenant_shop_config c
SET shop_code = lower(t.tenant_code)
FROM sys_tenant t
WHERE c.tenant_id = t.id
  AND (c.shop_code IS NULL OR c.shop_code = '');

UPDATE tenant_shop_config
SET shop_code = 'shop-' || id
WHERE shop_code IS NULL OR shop_code = '';

CREATE UNIQUE INDEX IF NOT EXISTS uk_tenant_shop_config_code
    ON tenant_shop_config (shop_code)
    WHERE deleted = 0;

-- 校验：每个未删除的店铺都必须有编码，且编码唯一
DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n FROM tenant_shop_config
     WHERE deleted = 0 AND (shop_code IS NULL OR shop_code = '');
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个店铺缺少 shop_code', n;
    END IF;

    SELECT count(*) INTO n FROM (
        SELECT shop_code FROM tenant_shop_config
         WHERE deleted = 0 GROUP BY shop_code HAVING count(*) > 1
    ) dup;
    IF n > 0 THEN
        RAISE EXCEPTION '存在 % 个重复的 shop_code', n;
    END IF;
END $$;
