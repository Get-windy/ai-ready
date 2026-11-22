-- 打印任务创建时冻结模板内容，避免「排队期间模板被发布/修改」导致同一张单据打出两个版本。
--
-- 生产口径：
--   · 任务创建时快照 template_json + rendered_html + template_version；
--   · 远程/离线客户端重连后拿到的是任务自己的快照，模板后来更新也不影响已排队任务；
--   · 模板发布后**新创建**的任务才使用新版本；
--   · 旧任务没有快照（NULL）时才回落到按 template_id 读当前模板（兼容历史数据）。
ALTER TABLE sys_print_task ADD COLUMN IF NOT EXISTS template_json TEXT;
ALTER TABLE sys_print_task ADD COLUMN IF NOT EXISTS rendered_html TEXT;
ALTER TABLE sys_print_task ADD COLUMN IF NOT EXISTS template_version INTEGER;

COMMENT ON COLUMN sys_print_task.template_json IS '任务创建时的模板正文快照（JSON 字符串）；NULL 表示历史任务，按 template_id 回退';
COMMENT ON COLUMN sys_print_task.rendered_html IS '任务创建时的预渲染 HTML；远程/离线客户端直接打印该快照，避免模板更新后输出漂移';
COMMENT ON COLUMN sys_print_task.template_version IS '任务创建时的模板版本号（sys_print_template.version）';
