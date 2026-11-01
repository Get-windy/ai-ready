-- 高频查询索引（2026-10-31）
--
-- 日志实证：GET /api/user/page 出现过 991ms 慢请求；未读消息接口被前端高频轮询。
-- 两条查询都只扫单表，缺的是组合索引：
--   · sys_user   : WHERE tenant_id + deleted，ORDER BY create_time DESC
--   · sys_message: WHERE receiver_id + is_read + msg_type（未读数 COUNT 聚合）

CREATE INDEX IF NOT EXISTS idx_sys_user_tenant_deleted_create
    ON sys_user (tenant_id, deleted, create_time DESC);

CREATE INDEX IF NOT EXISTS idx_sys_message_receiver_unread
    ON sys_message (receiver_id, is_read, msg_type);
