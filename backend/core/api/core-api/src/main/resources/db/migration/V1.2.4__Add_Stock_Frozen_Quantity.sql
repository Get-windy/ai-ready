-- Add frozen_quantity column to erp_stock table
--
-- ⚠️ 2026-10-11「全新库可重放」修复：`erp_stock` 是本仓的**核心表却排在很晚** —— 权威定义
--    在 V9.34.0，而 V1.2.4(本脚本)/V2.0.0/V6.8.0/V9.0.0/V9.32.0 都引用它 ⇒ 全新库必在最早
--    的引用点断开（dev 库因 baseline 到 5 从未执行这些脚本，所以一直没暴露）。
--    本脚本是**最早**需要它的地方，故在此建表（定义逐字取自 V9.34.0 的 public.erp_stock；
--    两处都是 IF NOT EXISTS ⇒ 先到者生效，不会重复建）。
CREATE TABLE IF NOT EXISTS erp_stock (
    id bigint NOT NULL,
    tenant_id bigint DEFAULT 1,
    product_id bigint,
    product_name character varying(200),
    product_code character varying(100),
    warehouse_id bigint,
    warehouse_name character varying(100),
    quantity numeric(18,2) DEFAULT 0,
    deleted integer DEFAULT 0,
    create_time timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    update_time timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    serial_no character varying(100),
    sku character varying(100),
    available_quantity numeric(18,4),
    frozen_quantity numeric(18,4) DEFAULT 0,
    safety_stock numeric(18,2) DEFAULT 0,
    min_stock numeric(18,2) DEFAULT 0,
    max_stock numeric(18,2) DEFAULT 0,
    unit character varying(50),
    batch_no character varying(100),
    production_date timestamp without time zone,
    validity_date timestamp without time zone,
    supplier_id bigint,
    supplier_name character varying(200),
    remark text,
    create_by bigint,
    update_by bigint
);

ALTER TABLE erp_stock ADD COLUMN IF NOT EXISTS frozen_quantity DECIMAL(18,4) DEFAULT 0;
COMMENT ON COLUMN erp_stock.frozen_quantity IS '冻结数量';
