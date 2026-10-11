-- =====================================================
-- V3.0.0: 产品资料完善 - 属性/多单位/多条形码/附件/关联
-- =====================================================

-- 1. erp_product 增加字段
ALTER TABLE erp_product
    ADD COLUMN IF NOT EXISTS weight DECIMAL(12,4) DEFAULT 0,
    ADD COLUMN IF NOT EXISTS volume DECIMAL(12,4) DEFAULT 0,
    ADD COLUMN IF NOT EXISTS origin VARCHAR(100),
    ADD COLUMN IF NOT EXISTS brand VARCHAR(200),
    ADD COLUMN IF NOT EXISTS tax_rate DECIMAL(5,2) DEFAULT 13.00,
    ADD COLUMN IF NOT EXISTS purchase_price DECIMAL(20,2) DEFAULT 0,
    ADD COLUMN IF NOT EXISTS retail_price DECIMAL(20,2) DEFAULT 0,
    ADD COLUMN IF NOT EXISTS shelf_life_days INTEGER DEFAULT 0,
    ADD COLUMN IF NOT EXISTS is_batch_managed INTEGER DEFAULT 0,
    ADD COLUMN IF NOT EXISTS is_serial_managed INTEGER DEFAULT 0,
    ADD COLUMN IF NOT EXISTS approval_status VARCHAR(20) DEFAULT 'DRAFT',
    ADD COLUMN IF NOT EXISTS approval_by BIGINT,
    ADD COLUMN IF NOT EXISTS approval_time TIMESTAMP;

COMMENT ON COLUMN erp_product.weight IS '重量(kg)';
COMMENT ON COLUMN erp_product.volume IS '体积(m³)';
COMMENT ON COLUMN erp_product.origin IS '产地';
COMMENT ON COLUMN erp_product.brand IS '品牌';
COMMENT ON COLUMN erp_product.tax_rate IS '税率%';
COMMENT ON COLUMN erp_product.purchase_price IS '采购价';
COMMENT ON COLUMN erp_product.retail_price IS '零售价';
COMMENT ON COLUMN erp_product.shelf_life_days IS '保质期(天)';
COMMENT ON COLUMN erp_product.is_batch_managed IS '是否启用批次管理';
COMMENT ON COLUMN erp_product.is_serial_managed IS '是否启用序列号管理';
COMMENT ON COLUMN erp_product.approval_status IS '审批状态 DRAFT/PENDING/APPROVED/REJECTED';
COMMENT ON COLUMN erp_product.approval_by IS '审批人';
COMMENT ON COLUMN erp_product.approval_time IS '审批时间';

-- 2. 产品辅助属性定义表(如颜色、尺寸、材质等)
CREATE TABLE IF NOT EXISTS erp_product_attribute_def (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    attr_name       VARCHAR(100) NOT NULL,
    attr_type       VARCHAR(30) NOT NULL DEFAULT 'TEXT',
    sort_order      INTEGER DEFAULT 0,
    status          INTEGER NOT NULL DEFAULT 1,
    remark          VARCHAR(500),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_product_attribute_def.attr_name IS '属性名称(如颜色、尺寸)';
COMMENT ON COLUMN erp_product_attribute_def.attr_type IS '属性类型 TEXT/SELECT/COLOR/NUMBER';
COMMENT ON TABLE erp_product_attribute_def IS '产品辅助属性定义表';

-- 3. 产品属性值选项(如下拉选项的值)
CREATE TABLE IF NOT EXISTS erp_product_attribute_option (
    id              BIGSERIAL PRIMARY KEY,
    attr_def_id     BIGINT NOT NULL REFERENCES erp_product_attribute_def(id),
    option_value    VARCHAR(200) NOT NULL,
    option_label    VARCHAR(200),
    color_hex       VARCHAR(20),
    sort_order      INTEGER DEFAULT 0,
    status          INTEGER NOT NULL DEFAULT 1,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_product_attribute_option.option_value IS '选项值';
COMMENT ON COLUMN erp_product_attribute_option.option_label IS '选项标签';
COMMENT ON COLUMN erp_product_attribute_option.color_hex IS '颜色十六进制值';
COMMENT ON TABLE erp_product_attribute_option IS '产品属性值选项表';
CREATE INDEX IF NOT EXISTS idx_attr_opt_def ON erp_product_attribute_option(attr_def_id);

-- 4. 产品-属性值关联表
CREATE TABLE IF NOT EXISTS erp_product_attribute_value (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    product_id      BIGINT NOT NULL REFERENCES erp_product(id),
    attr_def_id     BIGINT NOT NULL REFERENCES erp_product_attribute_def(id),
    attr_value      VARCHAR(500) NOT NULL,
    sort_order      INTEGER DEFAULT 0,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_product_attribute_value.attr_value IS '属性值(文本或选项ID)';
COMMENT ON TABLE erp_product_attribute_value IS '产品属性值关联表';
CREATE INDEX IF NOT EXISTS idx_pav_product ON erp_product_attribute_value(product_id);
CREATE INDEX IF NOT EXISTS idx_pav_attr ON erp_product_attribute_value(attr_def_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_pav_unique ON erp_product_attribute_value(product_id, attr_def_id);

-- 5. 产品多单位换算表
CREATE TABLE IF NOT EXISTS erp_product_unit (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    product_id      BIGINT NOT NULL REFERENCES erp_product(id),
    unit_name       VARCHAR(50) NOT NULL,
    is_base_unit    INTEGER NOT NULL DEFAULT 0,
    conversion_rate DECIMAL(20,6) NOT NULL DEFAULT 1,
    barcode         VARCHAR(100),
    sort_order      INTEGER DEFAULT 0,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_product_unit.unit_name IS '单位名称(如箱/包/盒)';
COMMENT ON COLUMN erp_product_unit.is_base_unit IS '是否基本单位';
COMMENT ON COLUMN erp_product_unit.conversion_rate IS '换算率(相对基本单位)';
COMMENT ON COLUMN erp_product_unit.barcode IS '该单位的条码';
COMMENT ON TABLE erp_product_unit IS '产品多单位换算表';
CREATE INDEX IF NOT EXISTS idx_pu_product ON erp_product_unit(product_id);

-- 6. 产品多条形码表
CREATE TABLE IF NOT EXISTS erp_product_barcode (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    product_id      BIGINT NOT NULL REFERENCES erp_product(id),
    barcode         VARCHAR(100) NOT NULL,
    barcode_type    VARCHAR(20) DEFAULT 'EAN13',
    is_default      INTEGER NOT NULL DEFAULT 0,
    unit_id         BIGINT REFERENCES erp_product_unit(id),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_product_barcode.barcode IS '条形码';
COMMENT ON COLUMN erp_product_barcode.barcode_type IS '条形码类型 EAN13/CODE128/QR';
COMMENT ON COLUMN erp_product_barcode.is_default IS '是否默认条码';
COMMENT ON COLUMN erp_product_barcode.unit_id IS '对应单位';
COMMENT ON TABLE erp_product_barcode IS '产品多条形码表';
CREATE INDEX IF NOT EXISTS idx_pb_product ON erp_product_barcode(product_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_pb_barcode ON erp_product_barcode(tenant_id, barcode);

-- 7. 产品附件表
CREATE TABLE IF NOT EXISTS erp_product_attachment (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    product_id      BIGINT NOT NULL REFERENCES erp_product(id),
    file_name       VARCHAR(200) NOT NULL,
    file_url        VARCHAR(500) NOT NULL,
    file_size       BIGINT DEFAULT 0,
    file_type       VARCHAR(50),
    category        VARCHAR(20) DEFAULT 'IMAGE',
    sort_order      INTEGER DEFAULT 0,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_product_attachment.file_name IS '文件名';
COMMENT ON COLUMN erp_product_attachment.file_url IS '文件URL';
COMMENT ON COLUMN erp_product_attachment.file_size IS '文件大小(字节)';
COMMENT ON COLUMN erp_product_attachment.file_type IS 'MIME类型';
COMMENT ON COLUMN erp_product_attachment.category IS '附件分类 IMAGE/DOC/VIDEO/OTHER';
COMMENT ON TABLE erp_product_attachment IS '产品附件表';
CREATE INDEX IF NOT EXISTS idx_pattach_product ON erp_product_attachment(product_id);

-- 8. 产品关联表(推荐/替代/配件)
CREATE TABLE IF NOT EXISTS erp_product_related (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    product_id      BIGINT NOT NULL REFERENCES erp_product(id),
    related_product_id BIGINT NOT NULL REFERENCES erp_product(id),
    relation_type   VARCHAR(30) NOT NULL,
    sort_order      INTEGER DEFAULT 0,
    remark          VARCHAR(500),
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_product_related.relation_type IS '关联类型 UPSELL/CROSSSELL/ALTERNATIVE/ACCESSORY/BUNDLE';
COMMENT ON TABLE erp_product_related IS '产品关联表';
CREATE INDEX IF NOT EXISTS idx_prel_product ON erp_product_related(product_id);
CREATE INDEX IF NOT EXISTS idx_prel_related ON erp_product_related(related_product_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_prel_unique ON erp_product_related(product_id, related_product_id, relation_type);

-- 9. 产品SKU生成规则表
CREATE TABLE IF NOT EXISTS erp_product_sku_rule (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL DEFAULT 0,
    rule_name       VARCHAR(100) NOT NULL,
    rule_format     VARCHAR(200) NOT NULL,
    separator       VARCHAR(10) DEFAULT '-',
    seq_length      INTEGER DEFAULT 4,
    seq_start       INTEGER DEFAULT 1,
    is_default      INTEGER NOT NULL DEFAULT 0,
    status          INTEGER NOT NULL DEFAULT 1,
    deleted         INTEGER NOT NULL DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON COLUMN erp_product_sku_rule.rule_name IS '规则名称';
COMMENT ON COLUMN erp_product_sku_rule.rule_format IS 'SKU格式模板(如 {CATEGORY}-{ATTR_COLOR}-{SEQ})';
COMMENT ON COLUMN erp_product_sku_rule.separator IS '分隔符';
COMMENT ON COLUMN erp_product_sku_rule.seq_length IS '序号长度';
COMMENT ON COLUMN erp_product_sku_rule.seq_start IS '序号起始值';
COMMENT ON TABLE erp_product_sku_rule IS '产品SKU生成规则表';
