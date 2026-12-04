-- sync_records 表：同步引擎保存源端原始行 JSONB（2026-12-04）
--
-- 【背景】同步引擎（Python）按 tenant_id + source_name + source_id 幂等 upsert 到这张表，
--   并在 repair / 红冲核对时回读原始行。但历史上所有迁移都**没有创建这张表**——
--   dev 库是手工建的，所以一直没暴露；空库首启的新环境跑完所有迁移后，
--   外链同步因 "relation sync_records does not exist" 直接失败。
--
-- 【结构】与 dev 库现有表对齐（id 用 BIGSERIAL，字符串列不限长）。

CREATE TABLE IF NOT EXISTS sync_records (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT,
    config_id     BIGINT,
    source_name   VARCHAR,
    source_id     VARCHAR,
    bill_type     VARCHAR,
    sync_id       BIGINT,
    data          JSONB,
    created_at    TIMESTAMP DEFAULT now(),
    updated_at    TIMESTAMP DEFAULT now(),
    mapped_status INTEGER
);

-- 幂等键：同一租户同一源同一源单号只有一行
CREATE UNIQUE INDEX IF NOT EXISTS idx_record_tenant_uid
    ON sync_records (tenant_id, source_name, source_id);
CREATE INDEX IF NOT EXISTS idx_record_bill_type ON sync_records (bill_type);
CREATE INDEX IF NOT EXISTS idx_record_sync_id   ON sync_records (sync_id);
