-- 批量打印的批次信息：同一批次的多个任务在客户端连续打印，中间不插入其他任务。
-- batch_index 从 1 开始；batch_count 是该批次的任务总数。
ALTER TABLE sys_print_task ADD COLUMN IF NOT EXISTS batch_no VARCHAR(64);
ALTER TABLE sys_print_task ADD COLUMN IF NOT EXISTS batch_index INTEGER;
ALTER TABLE sys_print_task ADD COLUMN IF NOT EXISTS batch_count INTEGER;

COMMENT ON COLUMN sys_print_task.batch_no IS '批量打印批次号；为空表示非批量任务';
COMMENT ON COLUMN sys_print_task.batch_index IS '批次内序号（从 1 开始）';
COMMENT ON COLUMN sys_print_task.batch_count IS '批次内任务总数';
