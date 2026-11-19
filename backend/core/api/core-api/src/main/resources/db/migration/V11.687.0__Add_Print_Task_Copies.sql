-- 远程打印份数：打印弹窗选择的份数随任务下发到打印客户端。
-- 客户端静默打印时按该值设置 webContents.print({ copies })；NULL 由客户端按 1 处理。
ALTER TABLE sys_print_task ADD COLUMN IF NOT EXISTS copies INTEGER NULL;

COMMENT ON COLUMN sys_print_task.copies IS '打印份数（1~99），NULL 视为 1';
