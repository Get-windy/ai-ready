-- ══════════════════════════════════════════════════════════════════════════════
-- 源端字段漂移留痕（sync_schema_drift）
--
-- 【背景】源系统（ql361 等）新增字段时，`sync_field_mapping` 里没有对应行 ⇒
--   该字段在业务表里**静默丢失**：同步日志全绿、页面某列永远是空/默认值，
--   没有任何地方能看出「源侧多了一个字段、我们没接」。
--   `sync_source_schema_field`（V11.753.0）本来就是为了对比源侧字段清单而建的目录表，
--   但此前只有「人工点刷新」一个写入口，日常同步过程中**没人巡检**。
--
-- 【本表职责】只记录「巡检发现的漂移」：
--   · 由同步引擎在**每类单据的首批记录**进入映射前扫一次字段集合（见
--     core/schema_drift.py 的 record_source_fields），与 sync_source_schema_field
--     目录比对，多出来的字段写一行；
--   · 顺带把新字段补进目录表，下一次巡检就不再重复报。
--
-- 【硬约束】本表**只写不读同步链路**：字段漂移检测的任何异常都被吞掉（只记 debug/warning），
--   业务数据照旧落库 —— 漂移是「要人看的告警」，绝不能变成同步的失败点。
--   老库没跑这条迁移时，检测逻辑会因表不存在而直接跳过。
--
-- 【幂等】唯一键 (tenant_id, source_type, bill_type, field_name, change_type)，
--   重复发现同一字段只更新 last_seen（以及空着的 sample_value），不刷行。
--   change_type 预留给后续的 removed/type_changed，默认 'added'。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS sync_schema_drift (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT       NOT NULL,
    source_type VARCHAR(32)  NOT NULL,
    bill_type   VARCHAR(64)  NOT NULL,
    field_name  VARCHAR(128) NOT NULL,
    -- added / removed / type_changed（本次只产生 added）
    change_type VARCHAR(16)  DEFAULT 'added',
    first_seen  TIMESTAMP    DEFAULT now(),
    last_seen   TIMESTAMP    DEFAULT now(),
    -- ⚠️ 只存「类型或脱敏提示」，**绝不写字段值明文**（源端可能是客户手机号/身份证）
    sample_value TEXT,
    -- 人工「处理过」标记：前端标记后不再计入待处理列表（本迁移只建列，不做 UI 联动）
    resolved    BOOLEAN      DEFAULT FALSE,
    create_time TIMESTAMP    DEFAULT now()
);

-- upsert 的幂等键（ON CONFLICT 必须能匹配到这个唯一索引）
CREATE UNIQUE INDEX IF NOT EXISTS uk_sync_schema_drift
    ON sync_schema_drift (tenant_id, source_type, bill_type, field_name, change_type);

-- 巡检列表：按租户查「还没处理的漂移」
CREATE INDEX IF NOT EXISTS idx_sync_schema_drift_lookup
    ON sync_schema_drift (tenant_id, source_type, bill_type, last_seen DESC);

-- 目录表（sync_source_schema_field，V11.753.0）已经建好：
--   · 唯一索引 uk_sync_source_schema_field (tenant_id, source_type, bill_type, field_name) WHERE deleted = 0
--     —— 就是引擎 upsert 时 ON CONFLICT DO NOTHING 会命中的那个；
--   · 查询索引 idx_sync_schema_field_lookup (tenant_id, source_type, bill_type) WHERE deleted = 0。
-- 巡检读「已知字段集合」时若要按字段名过滤，再加一个覆盖列更全的索引（纯读优化，可安全跳过）。
CREATE INDEX IF NOT EXISTS idx_sync_schema_field_bill_type
    ON sync_source_schema_field (source_type, bill_type, field_name)
    WHERE deleted = 0;

COMMENT ON TABLE  sync_schema_drift              IS '源端字段漂移留痕：同步巡检发现源侧新增/变更的字段';
COMMENT ON COLUMN sync_schema_drift.change_type  IS '漂移类型：added（本次唯一来源）/removed/type_changed';
COMMENT ON COLUMN sync_schema_drift.sample_value IS '脱敏提示（类型名或截断示例），不存字段值明文';
COMMENT ON COLUMN sync_schema_drift.resolved     IS '是否已人工处理';
