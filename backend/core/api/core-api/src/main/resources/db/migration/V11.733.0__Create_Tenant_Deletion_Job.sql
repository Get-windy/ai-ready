-- 租户硬删除任务表（生产级做法：终止与数据释放分离，purge 异步分批执行）。
--
-- 背景（2026-12-04）：删除租户原先在 HTTP 请求内同步执行，且因为「租户下还有用户」
-- 直接 400 —— 自注册租户永远带管理员账号，等于永远删不掉。现改为：
--   · 软删除：立即生效，数据保留、账号停用；
--   · 硬删除：立即终止租户（停用账号、踢下线、从列表隐藏），
--     真实数据清理由本表驱动的后台任务分批完成（521 张 tenant_id 表，不能阻塞请求）。
--
-- 该表无 tenant_id 列（按租户 ID 显式读写），已登记到
-- MyBatisPlusConfig.IGNORE_TENANT_TABLES，避免租户插件注入不存在列。
CREATE TABLE IF NOT EXISTS sys_tenant_deletion_job (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL,
    tenant_code   VARCHAR(64),
    mode          VARCHAR(16)  NOT NULL DEFAULT 'hard',
    -- pending=冷静期中/待执行 · running=执行中 · done=已完成 · failed=失败（可重试）
    -- cancelled=冷静期内被取消（租户恢复，任务终止）
    status        VARCHAR(16)  NOT NULL DEFAULT 'pending',
    -- 冷静期结束时间：到期前不执行 purge；期间可取消或「立即清理」
    execute_after TIMESTAMP    NOT NULL DEFAULT now(),
    -- 进度游标：最后一张已处理的表名；NULL = 尚未执行前置清理（无 tenant_id 的子表等）
    cursor_table  VARCHAR(128),
    tables_total  INTEGER      NOT NULL DEFAULT 0,
    tables_done   INTEGER      NOT NULL DEFAULT 0,
    rows_deleted  BIGINT       NOT NULL DEFAULT 0,
    attempts      INTEGER      NOT NULL DEFAULT 0,
    error_message VARCHAR(2000),
    create_by     BIGINT,
    create_time   TIMESTAMP    NOT NULL DEFAULT now(),
    update_time   TIMESTAMP    NOT NULL DEFAULT now(),
    finish_time   TIMESTAMP
);

-- 同一租户同时只允许一个进行中的硬删任务（幂等 + 防重复提交）
CREATE UNIQUE INDEX IF NOT EXISTS uk_tenant_deletion_job_active
    ON sys_tenant_deletion_job (tenant_id)
    WHERE status IN ('pending', 'running');

CREATE INDEX IF NOT EXISTS idx_tenant_deletion_job_status
    ON sys_tenant_deletion_job (status, execute_after);

COMMENT ON TABLE sys_tenant_deletion_job IS '租户硬删除任务（异步分批释放租户数据）';
COMMENT ON COLUMN sys_tenant_deletion_job.cursor_table IS '最后一张已处理的表；NULL 表示前置清理尚未完成';
