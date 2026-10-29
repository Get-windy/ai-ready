-- ═══════════════════════════════════════════════════════════════
-- 用户名全局唯一
--
-- 登录发生在确定租户之前，系统按 username 跨租户定位账号（见 SysUserMapper#selectByUsername）。
-- 应用层 createUser 已改为全局查重；这里补数据库唯一索引兜底并发。
--
-- 只约束未删除账号（deleted = 0）：软删账号的用户名可以重新使用。
-- 若历史数据存在跨租户同名账号，本迁移会 fail-fast 并提示先清理。
-- ═══════════════════════════════════════════════════════════════

DO $$
DECLARE
    dup_groups INTEGER;
BEGIN
    SELECT COUNT(*) INTO dup_groups
    FROM (
        SELECT username
        FROM sys_user
        WHERE deleted = 0
        GROUP BY username
        HAVING COUNT(*) > 1
    ) t;

    IF dup_groups > 0 THEN
        RAISE EXCEPTION 'sys_user 存在 % 组跨租户同名账号，无法创建全局唯一索引；请先执行：SELECT username, COUNT(*) FROM sys_user WHERE deleted = 0 GROUP BY username HAVING COUNT(*) > 1', dup_groups;
    END IF;

    EXECUTE 'CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_user_username_active
             ON sys_user (username) WHERE deleted = 0';
END $$;
