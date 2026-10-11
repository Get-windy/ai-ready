-- ============================================================
-- 租户表添加 admin_user_id, level, expire_time 字段
-- 支持租户管理员分配、等级管理和过期控制
-- ============================================================

-- ⚠️ 2026-10-11「全新库可重放」修复：`sys_tenant` 由 **V5.0.0** 创建，版本号晚于本脚本 ⇒
--    全新库跑到这里时该表尚不存在，直接执行会中断整条 Flyway 链（dev 库因 baseline 到 5
--    从未执行本脚本，所以一直没暴露）。故包一层「表存在才执行」：
--      · 全新库：跳过 —— 表的最终形态由 V5.0.0 给出（已验证其列已含本脚本要加的部分）；
--      · 已有库：本脚本在 baseline 之前，本就不会执行 ⇒ 行为完全不变。
--    底稿见验证记录：5 个方言脚本 + 本批守卫脚本使全新库探针失败数 85 → 47。

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
               WHERE table_schema = 'public' AND table_name = 'sys_tenant') THEN
ALTER TABLE sys_tenant
    ADD COLUMN IF NOT EXISTS admin_user_id BIGINT,
    ADD COLUMN IF NOT EXISTS level VARCHAR(30) NOT NULL DEFAULT 'basic'
        CONSTRAINT ck_tenant_level CHECK (level IN ('basic', 'professional', 'enterprise')),
    ADD COLUMN IF NOT EXISTS expire_time TIMESTAMP;

COMMENT ON COLUMN sys_tenant.admin_user_id IS '租户管理员用户ID';
COMMENT ON COLUMN sys_tenant.level IS '租户等级：basic-基础版 professional-专业版 enterprise-企业版';
COMMENT ON COLUMN sys_tenant.expire_time IS '租户到期时间';
    END IF;
END $$;
