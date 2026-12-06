-- ══════════════════════════════════════════════════════════════════════════════
-- 外链同步**配置变更审计**（sync_config_audit，V11.759.0）
--
-- 【背景】`sync_data_source` 上的几个字段直接决定「系统会不会自己跑起来」：
--     · phase             —— 换系统三阶段（外链为准 / 双系统并行 / 只用本系统）
--     · sync_cron         —— 定时同步的执行频率
--     · auto_sync_enabled —— 是否允许无人触发的定时运行
--     · status            —— 这条配置是否可用（停用后手动也不给跑）
--     · bill_types        —— 同步哪些单据类型
--   它们原来只有 `update_time` / `update_by` 两列：「谁在什么时候把阶段从
--   external_primary 推到 dual」这种问题，事后**答不出来**（只能看到最后一次改的时间和改的人，
--   看不到改了哪个字段、改前是什么）。仓库里 `sync_mapping_audit`（V11.757.0）已经给映射发布
--   建了审计，配置侧一直是空的。
--
-- 【本表职责】字段级留痕：一次保存里**每个发生变化的字段**一行
--   (config_id, field_name, old_value, new_value, actor_id, actor_name, create_time)。
--   只记录上面那 5 个高影响字段 —— 不是把整行快照进来。
--
-- 【硬约束】
--   ① 审计写入**绝不允许影响配置保存**：Java 侧 catch 后只记 warn（配置已经存好了，
--      不能因为审计表缺失/约束冲突把这次保存回滚成 500）；
--   ② 只增不改：没有 deleted / update_time / version，结构上不提供改历史审计的路径；
--   ③ 值列统一 TEXT：`bill_types` 是 JSON 串、`phase`/`sync_cron` 是短串、`status`/`auto_sync_enabled`
--      是 0/1，用 TEXT 一种类型装下，读出来前端直接比对展示，不需要再做类型转换。
--
-- 【租户口径】tenant_id 是**会话隔离列**（不是 sync_mapping_* 那种 0=平台通用的归属列）：
--   配置本身就是按租户隔离的，审计跟着配置走。Java 侧查询显式带
--   `tenant_id = #{tenantId}`，不依赖插件兜底。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS sync_config_audit (
    id          BIGINT PRIMARY KEY,
    tenant_id   BIGINT,
    config_id   BIGINT,
    -- 操作人（取不到时为 0，与 sync_mapping_audit.actor_id 同口径）
    actor_id    BIGINT,
    -- 操作人显示名快照：用户改名/注销后审计仍可读
    actor_name  VARCHAR(128),
    -- 发生变化的字段名：phase / sync_cron / auto_sync_enabled / status / bill_types
    field_name  VARCHAR(64),
    old_value   TEXT,
    new_value   TEXT,
    create_time TIMESTAMP DEFAULT now()
);

-- 主查询形态：按配置倒序列出最近的变更（配置详情里的「变更记录」）
CREATE INDEX IF NOT EXISTS idx_sync_config_audit_config_time
    ON sync_config_audit (config_id, create_time DESC);

-- 租户级巡检：某租户最近都改了什么
CREATE INDEX IF NOT EXISTS idx_sync_config_audit_tenant_time
    ON sync_config_audit (tenant_id, create_time DESC);

COMMENT ON TABLE  sync_config_audit                 IS '同步配置变更审计：高影响字段的字段级留痕，只增不改';
COMMENT ON COLUMN sync_config_audit.field_name      IS '变化的字段：phase/sync_cron/auto_sync_enabled/status/bill_types';
COMMENT ON COLUMN sync_config_audit.old_value       IS '变更前的值（null 表示原本为空）';
COMMENT ON COLUMN sync_config_audit.new_value       IS '变更后的值';
COMMENT ON COLUMN sync_config_audit.actor_name      IS '操作人显示名快照';
