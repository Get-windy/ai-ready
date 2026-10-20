-- 打印客户端上报的打印机列表
-- 结构：[{ "name": "...", "displayName": "...", "isDefault": true, "status": "ready" }]
-- 客户端心跳时整表覆盖，便于前端选择远程打印的目标打印机。
ALTER TABLE sys_print_client ADD COLUMN IF NOT EXISTS printers_json TEXT;

COMMENT ON COLUMN sys_print_client.printers_json IS '客户端上报的打印机列表（JSON 数组，心跳时覆盖）';
