-- 同步死信表：记录同步过程中失败的单元，供自动重投与人工排查。
--
-- 背景：sync-engine 原先失败只在日志留一行、sync_history 留一个状态，
-- 没有可重投的载体，也无法回答「哪些单据一直没同步成功」。
--
-- 幂等：CREATE TABLE/INDEX IF NOT EXISTS，重复执行安全。
-- fingerprint 是「租户+配置+单据类型+页/单号」的稳定指纹，用于把同一条失败累加计数，
-- 而不是每次失败都插新行。

CREATE TABLE IF NOT EXISTS sync_dead_letter (
    id              BIGSERIAL PRIMARY KEY,
    fingerprint     VARCHAR(256) NOT NULL UNIQUE,
    tenant_id       BIGINT       NOT NULL,
    config_id       BIGINT,
    bill_type       VARCHAR(64),
    page_no         INTEGER,
    bill_id         VARCHAR(128),
    error_message   TEXT,
    error_detail    TEXT,
    attempts        INTEGER      NOT NULL DEFAULT 1,
    status          VARCHAR(16)  NOT NULL DEFAULT 'pending',
    created_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_attempt_at TIMESTAMP,
    next_retry_at   TIMESTAMP,
    resolved_at     TIMESTAMP
);

-- status: pending=待重投 / retrying=重投中 / dead=超过上限已放弃 / resolved=已恢复

CREATE INDEX IF NOT EXISTS idx_sync_dl_retry  ON sync_dead_letter (status, next_retry_at);
CREATE INDEX IF NOT EXISTS idx_sync_dl_tenant ON sync_dead_letter (tenant_id, created_at DESC);
