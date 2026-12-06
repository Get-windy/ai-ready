-- 自动同步分时段心跳间隔（2026-12-06）
-- 用途：白天高频、夜间低频，避免 Cron 只能按固定频率跑。
-- 结构：JSON 数组，每项 {start:"HH:mm", end:"HH:mm", interval:秒}
--   · end <= start 表示跨午夜（如 18:00-08:00）
--   · interval 最小 10 秒
--   · 为空时保持原有 sync_cron 行为
ALTER TABLE sync_data_source
    ADD COLUMN IF NOT EXISTS sync_windows TEXT;

COMMENT ON COLUMN sync_data_source.sync_windows IS
  '自动同步分时段间隔 JSON：[{"start":"08:00","end":"18:00","interval":30},...]；为空则走 sync_cron';
