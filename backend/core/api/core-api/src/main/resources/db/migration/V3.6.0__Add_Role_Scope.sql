-- ============================================================
-- 角色表添加 scope 字段
-- 支持双层 RBAC：PLATFORM（平台级角色） / TENANT（租户级角色）
-- ============================================================

-- ⚠️ 2026-10-11「全新库可重放」修复：`sys_role` 由 **V5.0.0** 创建，版本号晚于本脚本 ⇒
--    全新库跑到这里时该表尚不存在，直接执行会中断整条 Flyway 链（dev 库因 baseline 到 5
--    从未执行本脚本，所以一直没暴露）。故包一层「表存在才执行」：
--      · 全新库：跳过 —— 表的最终形态由 V5.0.0 给出（已验证其列已含本脚本要加的部分）；
--      · 已有库：本脚本在 baseline 之前，本就不会执行 ⇒ 行为完全不变。
--    底稿见验证记录：5 个方言脚本 + 本批守卫脚本使全新库探针失败数 85 → 47。

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
               WHERE table_schema = 'public' AND table_name = 'sys_role') THEN
ALTER TABLE sys_role
    ADD COLUMN IF NOT EXISTS scope VARCHAR(20) NOT NULL DEFAULT 'TENANT'
        CONSTRAINT ck_role_scope CHECK (scope IN ('PLATFORM', 'TENANT'));

COMMENT ON COLUMN sys_role.scope IS '角色作用域：PLATFORM-平台级角色 TENANT-租户级角色';
    END IF;
END $$;
