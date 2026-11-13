-- 外部渠道 SKU 映射表
--
-- 为什么需要：外部平台（淘宝/京东等）的库存、价格、上下架接口都以「平台商品 ID + 平台 SKU ID」
-- 定位商品，而本地 ERP 用 sku_code 定位。没有映射时只能靠「商家编码」字符串猜测，
-- 一旦商家编码与本地 SKU 不一致，推送就会打到错误商品上（比失败更糟）。
-- 该表是双向映射的唯一来源：
--   * 外部订单行 → 本地商品：external_sku_id / external_product_id → sku_code
--   * 本地库存/价格 → 外部平台：sku_code → external_product_id + external_sku_id
CREATE TABLE IF NOT EXISTS external_sku_mapping (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL,
    channel_code        VARCHAR(50) NOT NULL,
    sku_code            VARCHAR(100) NOT NULL,
    external_product_id VARCHAR(100),
    external_sku_id     VARCHAR(100),
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    deleted             INT DEFAULT 0,
    version             INT DEFAULT 0
);

COMMENT ON TABLE external_sku_mapping IS '外部渠道商品/SKU 映射（本地 sku_code ↔ 平台商品/SKU ID）';
COMMENT ON COLUMN external_sku_mapping.sku_code IS '本地商品 SKU（erp_product.sku），同一渠道内唯一';
COMMENT ON COLUMN external_sku_mapping.external_product_id IS '平台商品 ID（淘宝 num_iid）';
COMMENT ON COLUMN external_sku_mapping.external_sku_id IS '平台 SKU ID（淘宝 sku_id）；单品可为空';

-- 同一租户同一渠道下，本地 SKU 只能映射到一个平台商品
CREATE UNIQUE INDEX IF NOT EXISTS uk_external_sku_mapping_sku
    ON external_sku_mapping (tenant_id, channel_code, sku_code) WHERE deleted = 0;

-- 反向查询：外部订单行按平台 SKU / 商品 ID 找本地 SKU
CREATE INDEX IF NOT EXISTS idx_external_sku_mapping_external_sku
    ON external_sku_mapping (tenant_id, channel_code, external_sku_id);
CREATE INDEX IF NOT EXISTS idx_external_sku_mapping_external_product
    ON external_sku_mapping (tenant_id, channel_code, external_product_id);
