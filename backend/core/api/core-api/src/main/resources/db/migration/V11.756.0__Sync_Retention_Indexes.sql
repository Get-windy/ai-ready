-- =====================================================
-- V11.756.0: 同步台账保留清理 —— 时间列索引
-- =====================================================
--
-- 【背景】同步台账一直只增不减：`sync_history` 每次同步新增若干行，
--   `sync_records` 保存源端全字段 JSONB（`data`），增长更快。
--   同步引擎新增的保留清理任务（core/retention.py，每日 04:10）按下面两条
--   时间列做 `WHERE <时间列> < now() - make_interval(days => :d)` 分批删除：
--
--     DELETE FROM sync_history  WHERE ctid IN (SELECT ctid FROM sync_history
--                                WHERE create_time < now() - make_interval(days => :d)
--                                AND status <> 'running' LIMIT :n);
--     DELETE FROM sync_records  WHERE ctid IN (SELECT ctid FROM sync_records
--                                WHERE created_at < now() - make_interval(days => :d)
--                                LIMIT :n);
--
--   没有索引时每批都要全表扫描，存量越多越慢，还会连带拖慢同步写入。
--
-- 【注意】两张表的时间列**名字不同**（已按实际结构核实）：
--   · sync_history.create_time  —— 见 V9.26.0 建表
--   · sync_records.created_at   —— 见 V11.732.0 建表（该表没有 create_time 列）
--
-- 【索引名】刻意不同于 V9.26.0 的 idx_sync_history_time（那是 start_time DESC），
--   便于运维从名字直接看出清理用的是哪一列。

CREATE INDEX IF NOT EXISTS idx_sync_history_create_time
    ON sync_history (create_time);

CREATE INDEX IF NOT EXISTS idx_sync_records_created_at
    ON sync_records (created_at);

COMMENT ON INDEX idx_sync_history_create_time IS '同步台账保留清理：按 create_time 定位过期同步历史';
COMMENT ON INDEX idx_sync_records_created_at IS '同步台账保留清理：按 created_at 定位过期原始报文';
