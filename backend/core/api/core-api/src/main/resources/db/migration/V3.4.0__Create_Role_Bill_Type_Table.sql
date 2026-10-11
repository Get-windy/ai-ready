-- ============================================================
-- 角色-单据类型权限表
-- 借鉴 ql361 的 bill_type 级权限控制模型
-- 每个角色可以访问哪些单据类型，以及对应的操作级别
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
CREATE TABLE IF NOT EXISTS sys_role_bill_type (
    id BIGSERIAL PRIMARY KEY,
    role_id BIGINT NOT NULL REFERENCES sys_role(id) ON DELETE CASCADE,
    bill_type VARCHAR(10) NOT NULL,
    permission_level SMALLINT NOT NULL DEFAULT 1
        CONSTRAINT ck_bill_type_level CHECK (permission_level IN (1, 2, 3)),
    created_by BIGINT,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_role_bill_type UNIQUE (role_id, bill_type)
);

COMMENT ON TABLE sys_role_bill_type IS '角色-单据类型权限表';
COMMENT ON COLUMN sys_role_bill_type.role_id IS '角色ID';
COMMENT ON COLUMN sys_role_bill_type.bill_type IS '单据类型代码（601=销售出库, 604=销售订单, 504=采购订单, 801=收款单）';
COMMENT ON COLUMN sys_role_bill_type.permission_level IS '权限级别: 1=查看, 2=编辑, 3=审核';
COMMENT ON COLUMN sys_role_bill_type.created_by IS '创建人';
COMMENT ON COLUMN sys_role_bill_type.create_time IS '创建时间';
COMMENT ON COLUMN sys_role_bill_type.update_time IS '更新时间';
    END IF;
END $$;
