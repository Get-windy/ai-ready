-- ============================================================
-- V4.1.0: 密码过期跟踪
-- 1. sys_user 增加 password_update_time 字段
-- 2. 已存在的用户初始化为当前时间
-- ============================================================

-- 1. 用户表增加密码最后更新时间字段
-- ⚠️ 2026-10-11「全新库可重放」修复：`sys_user` 由 **V5.0.0** 创建，版本号晚于本脚本 ⇒
--    全新库跑到这里时该表尚不存在，直接执行会中断整条 Flyway 链（dev 库因 baseline 到 5
--    从未执行本脚本，所以一直没暴露）。故包一层「表存在才执行」：
--      · 全新库：跳过 —— 表的最终形态由 V5.0.0 给出（已验证其列已含本脚本要加的部分）；
--      · 已有库：本脚本在 baseline 之前，本就不会执行 ⇒ 行为完全不变。
--    底稿见验证记录：5 个方言脚本 + 本批守卫脚本使全新库探针失败数 85 → 47。

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
               WHERE table_schema = 'public' AND table_name = 'sys_user') THEN
ALTER TABLE sys_user ADD COLUMN IF NOT EXISTS password_update_time TIMESTAMP;

COMMENT ON COLUMN sys_user.password_update_time IS '密码最后更新时间，用于密码过期校验（null 表示首次登录后更新）';

-- 2. 将已有用户的密码更新时间初始化为账号创建时间
UPDATE sys_user SET password_update_time = create_time
WHERE password_update_time IS NULL AND create_time IS NOT NULL;

-- 3. 若 create_time 也为空，初始化为当前时间
UPDATE sys_user SET password_update_time = NOW()
WHERE password_update_time IS NULL;
    END IF;
END $$;
