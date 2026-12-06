-- ══════════════════════════════════════════════════════════════════════════════
-- 外链同步字段映射：发布 / 回滚审计（V11.757.0）
--
-- 背景：现有 sync_mapping_revision 只记 published_by（谁发的），
--       没有「谁在什么时候、以什么身份、发布了多少行、涉及哪些单据类型」的独立审计行。
--       本次只要求「每次发布/回滚留一条可追溯的审计行」，**不要求逐字段 diff**。
--
-- 设计取舍：
--   ① 审计表与快照表分离 —— 快照是「内容」，审计是「动作」，两者生命周期不同
--      （审计行可能被保留更久，也可能将来被接入统一操作日志）。
--   ② 只增不改：不加 deleted / version 等 MyBatis-Plus 审计列，也没有 update_time，
--      从结构上禁止「改历史审计」。
--   ③ diff_jsonb 先放精简结构（{"billTypes":[...],"rows":n,"status":"PUBLISHED"}），
--      留出 jsonb 以便日后真正做字段级 diff 时**不用再改表**。
--   ④ 归属口径与 v2 四张表一致：tenant_id 是**数据归属列**（0 = 平台通用方案），
--      不是会话过滤列；因此本表同样需要登记到
--      MyBatisPlusConfig.IGNORE_TENANT_TABLES（见 SyncMappingV2ServiceImpl 类注释），
--      否则租户会话读平台通用方案的审计行会被插件注入 tenant_id 条件而查不到。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS sync_mapping_audit (
    id          BIGINT PRIMARY KEY,
    profile_id  BIGINT,
    tenant_id   BIGINT,
    version     INTEGER,
    action      VARCHAR(16),     -- PUBLISH / ROLLBACK（回滚也会写一条 PUBLISH，remark 里注明）
    actor_id    BIGINT,          -- 操作人用户 id（取不到时为 0）
    actor_name  VARCHAR(128),    -- 操作人显示名快照（用户改名/删除后仍可追溯）
    row_count   INTEGER,         -- 本次发布涉及的映射行数
    bill_types  TEXT,            -- 去重后的单据类型，逗号分隔
    remark      VARCHAR(300),    -- 发布备注 / 回滚说明
    diff_jsonb  JSONB,           -- 精简变更描述（非逐字段 diff）
    create_time TIMESTAMP DEFAULT now()
);

-- 主查询形态：按方案倒序列出最近审计（详情页 / 追溯）
CREATE INDEX IF NOT EXISTS idx_sync_mapping_audit_profile_time
    ON sync_mapping_audit (profile_id, create_time DESC);

COMMENT ON TABLE sync_mapping_audit IS '映射方案发布/回滚审计：每次发布或回滚一行，只增不改';
COMMENT ON COLUMN sync_mapping_audit.action IS '动作：PUBLISH=发布（回滚经发布落地，remark 注明回滚来源版本）';
COMMENT ON COLUMN sync_mapping_audit.row_count IS '本次发布的映射行数';
COMMENT ON COLUMN sync_mapping_audit.bill_types IS '本次涉及的单据类型（去重、逗号分隔）';
COMMENT ON COLUMN sync_mapping_audit.diff_jsonb IS '精简变更描述，如 {"billTypes":["sale_order"],"rows":12}';
