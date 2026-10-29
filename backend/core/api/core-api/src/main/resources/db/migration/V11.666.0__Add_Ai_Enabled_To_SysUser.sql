-- AI 操作员标记：租户管理员在用户管理里勾选。
-- 只影响登录响应（是否返回能力清单入口），不参与权限/租户判定。
ALTER TABLE sys_user
    ADD COLUMN IF NOT EXISTS ai_enabled BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN sys_user.ai_enabled IS '是否 AI 操作员账号：登录后返回能力清单（manifest）与调用指南入口';
