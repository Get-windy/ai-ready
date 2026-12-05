-- ══════════════════════════════════════════════════════════════════════════════
-- 外链同步 iPaaS 可观测层：运行任务、连接器目录、错误队列增强
--
-- 2026-12-05 用户口径：把外链同步功能及页面完整按 iPaaS 成熟系统标准改造。
--
-- 现有能力已具备：连接器适配器、调度器、断点水位、暂停/限速、死信重投、sync_history。
-- 本迁移补齐「可观测与治理」所需的持久化元数据：
--   ① sync_job        —— 一次同步运行的汇总（跨多个单据类型）；
--   ② sync_history    —— 增加 job_id，作为运行下的步骤明细；
--   ③ sync_dead_letter—— 增加 job_id / error_type / payload / resolved_by，升级为错误队列；
--   ④ sync_connector  —— 平台连接器目录（来源/目标、版本、能力、schema 摘要）。
--
-- 不改变现有同步行为；旧表旧列全部保留。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 同步运行（Job）──────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS sync_job (
    id               BIGINT PRIMARY KEY,
    tenant_id        BIGINT      NOT NULL,
    config_id        BIGINT,
    job_id           VARCHAR(64) NOT NULL,
    source_type      VARCHAR(64),
    sync_type        VARCHAR(20) NOT NULL DEFAULT 'incremental', -- full/incremental/repair/master/update
    trigger_type     VARCHAR(20) NOT NULL DEFAULT 'manual',      -- manual/cron/api/retry
    status           VARCHAR(20) NOT NULL DEFAULT 'queued',      -- queued/running/success/partial/failed/cancelled
    bill_types       JSONB       NOT NULL DEFAULT '[]'::jsonb,
    total_steps      INTEGER     NOT NULL DEFAULT 0,
    finished_steps   INTEGER     NOT NULL DEFAULT 0,
    records_total    BIGINT      NOT NULL DEFAULT 0,
    records_synced   BIGINT      NOT NULL DEFAULT 0,
    records_created  BIGINT      NOT NULL DEFAULT 0,
    records_updated  BIGINT      NOT NULL DEFAULT 0,
    records_skipped  BIGINT      NOT NULL DEFAULT 0,
    records_failed   BIGINT      NOT NULL DEFAULT 0,
    started_at       TIMESTAMP,
    finished_at      TIMESTAMP,
    duration_ms      BIGINT,
    error_message    TEXT,
    created_by       BIGINT,
    create_time      TIMESTAMP DEFAULT now(),
    update_time      TIMESTAMP DEFAULT now(),
    deleted          INTEGER   NOT NULL DEFAULT 0,
    version          INTEGER   NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sync_job_id
    ON sync_job (tenant_id, job_id) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_sync_job_time
    ON sync_job (tenant_id, started_at DESC) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_sync_job_config
    ON sync_job (config_id, started_at DESC) WHERE deleted = 0;
COMMENT ON TABLE sync_job IS '外链同步运行汇总（一次触发跨多个单据类型）';

-- ── ② 历史明细挂到运行 ───────────────────────────────────────────────────────
ALTER TABLE sync_history ADD COLUMN IF NOT EXISTS job_id VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_sync_history_job
    ON sync_history (tenant_id, job_id);

-- ── ③ 死信升级为错误队列 ─────────────────────────────────────────────────────
ALTER TABLE sync_dead_letter ADD COLUMN IF NOT EXISTS job_id VARCHAR(64);
ALTER TABLE sync_dead_letter ADD COLUMN IF NOT EXISTS error_type VARCHAR(32);
ALTER TABLE sync_dead_letter ADD COLUMN IF NOT EXISTS payload JSONB;
ALTER TABLE sync_dead_letter ADD COLUMN IF NOT EXISTS resolved_by BIGINT;
CREATE INDEX IF NOT EXISTS idx_sync_dl_tenant_status
    ON sync_dead_letter (tenant_id, status, created_at DESC);

-- ── ④ 连接器目录 ─────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS sync_connector (
    id              BIGINT PRIMARY KEY,
    connector_code  VARCHAR(64) NOT NULL,
    connector_name  VARCHAR(100) NOT NULL,
    connector_type  VARCHAR(16) NOT NULL, -- SOURCE / TARGET
    adapter         VARCHAR(200),
    version         VARCHAR(32),
    capabilities    JSONB NOT NULL DEFAULT '{}'::jsonb,
    schema_json     JSONB NOT NULL DEFAULT '{}'::jsonb,
    status          INTEGER NOT NULL DEFAULT 1,
    create_time     TIMESTAMP DEFAULT now(),
    update_time     TIMESTAMP DEFAULT now(),
    deleted         INTEGER NOT NULL DEFAULT 0,
    version_no      INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sync_connector_code
    ON sync_connector (connector_code) WHERE deleted = 0;
COMMENT ON TABLE sync_connector IS '外链同步连接器目录（来源/目标适配器能力）';

INSERT INTO sync_connector
    (id, connector_code, connector_name, connector_type, adapter, version,
     capabilities, schema_json, status, create_time, update_time, deleted, version_no)
VALUES
    (960000000000000001, 'ql361', '来肯企汇 ql361', 'SOURCE',
     'adapters.sources.ql361', 'v2',
     '{"incremental":true,"masterData":true,"billTypes":true,"reports":true,"pagination":true,"rateLimit":true}'::jsonb,
     '{}'::jsonb, 1, now(), now(), 0, 0),
    (960000000000000002, 'ai_ready', 'AI-Ready 目标库', 'TARGET',
     'adapters.targets.ai_ready', 'v2',
     '{"upsert":true,"idempotent":true,"watermark":true,"masterData":true,"detail":true}'::jsonb,
     '{}'::jsonb, 1, now(), now(), 0, 0)
ON CONFLICT (connector_code) WHERE deleted = 0 DO NOTHING;

-- ── 自检 ─────────────────────────────────────────────────────────────────────
DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n FROM information_schema.tables
     WHERE table_schema = 'public' AND table_name IN ('sync_job', 'sync_connector');
    IF n <> 2 THEN
        RAISE EXCEPTION 'iPaaS 元数据表应为 2 张，实际 %', n;
    END IF;

    SELECT count(*) INTO n FROM information_schema.columns
     WHERE table_name = 'sync_history' AND column_name = 'job_id';
    IF n = 0 THEN
        RAISE EXCEPTION 'sync_history.job_id 未创建';
    END IF;

    SELECT count(*) INTO n FROM sync_connector WHERE deleted = 0;
    IF n < 2 THEN
        RAISE EXCEPTION '连接器目录种子不足，实际 %', n;
    END IF;
END $$;
