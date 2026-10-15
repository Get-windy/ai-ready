-- ============================================================
-- 外链同步「自动同步开关」：把「能不能自动跑」从 status 里彻底剥离出来
--
-- 背景（2026-10-15，用户裁定）：
--   改造前，只要 `sync_data_source.status = 1`，Python 同步引擎的调度器就会按 `sync_cron`
--   自动跑 —— 不需要任何人登录、不需要任何前端操作（引擎 `core/db.py` 的
--   `get_tenant_configs()` 只过滤 status/deleted/phase）。
--   实际后果：一次 2026-10-14 14:38 手动触发的全量同步一直跑到 10-15 上午 10:57，
--   期间反复登录外部平台，把租户的同步账号反复挤下线（ql361 是单会话登录）。
--
-- 本列的语义 —— 与 `status` 是**两件事**，不可混用：
--   `status`            = 这条同步配置是否可用（0 停用 / 1 启用）。
--                         停用后**手动同步也不给跑**（引擎 orchestrator 会拒）。
--   `auto_sync_enabled` = 是否允许**后台定时自动同步**。默认 **0**。
--                         ⇒ 前端「立即同步」按钮（手动触发）**不受它限制**：租户点一次跑一次；
--                         ⇒ 只有它为 1，引擎调度器才会为该配置注册 cron 作业。
--
-- ⚠️ 默认 0 是**刻意的，也是本次迁移的核心语义**：
--    升级后，**所有租户的自动同步一律关闭**，必须由租户在自己的管理前端显式开启
--    （用户口径：「不能自动运行租户不知情的同步」「即便租户设置每天 2 点定时同步，
--    也需要用户前端显式配置」）。
--    即：本迁移会"静默停掉"存量租户的定时同步 —— 这正是期望行为，不是副作用。
--
-- 相关代码（改一处必须同改）：
--   · 引擎 `sync-engine/core/db.py`      —— get_auto_sync_configs() 的唯一消费者是调度器
--   · 引擎 `sync-engine/scheduler.py`    —— _reload_jobs() 只调度本列为 1 的配置
--   · Java `SyncConfigServiceImpl`       —— 写入/校验（开启前配置完整性校验，见 R5）
--   · 前端 `views/system/data-import`    —— 显式开关 + cron 仅在开启时可编辑
--
-- 【回滚】
--   DROP INDEX IF EXISTS idx_sync_ds_auto_enabled;
--   ALTER TABLE sync_data_source DROP CONSTRAINT IF EXISTS ck_sync_ds_auto_sync_enabled;
--   ALTER TABLE sync_data_source DROP COLUMN IF EXISTS auto_sync_enabled;
-- ============================================================

ALTER TABLE sync_data_source
    ADD COLUMN IF NOT EXISTS auto_sync_enabled INTEGER NOT NULL DEFAULT 0;

COMMENT ON COLUMN sync_data_source.auto_sync_enabled IS
    '是否允许后台定时自动同步：0 否（默认；须租户在前端显式开启）/ 1 是。与 status 是两件事——status 管"配置是否可用"，本列管"是否允许无人触发的自动运行"';

-- 取值域兜底（与 Java 侧校验同一口径）
ALTER TABLE sync_data_source DROP CONSTRAINT IF EXISTS ck_sync_ds_auto_sync_enabled;
ALTER TABLE sync_data_source
    ADD CONSTRAINT ck_sync_ds_auto_sync_enabled CHECK (auto_sync_enabled IN (0, 1));

-- 调度器按 (status, auto_sync_enabled) 过滤，只索引会用到的那一小撮未删除行
CREATE INDEX IF NOT EXISTS idx_sync_ds_auto_enabled
    ON sync_data_source (status, auto_sync_enabled) WHERE deleted = 0;

-- ══════════════════════════════════════════════════════════════
-- 自检：只断言不变量，不断言行数快照
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_col INTEGER;
    v_ck  INTEGER;
    v_def INTEGER;
BEGIN
    -- 1) 列存在
    SELECT COUNT(*) INTO v_col FROM information_schema.columns
     WHERE table_name = 'sync_data_source' AND column_name = 'auto_sync_enabled';
    IF v_col <> 1 THEN
        RAISE EXCEPTION '自检失败：sync_data_source.auto_sync_enabled 未建出';
    END IF;

    -- 2) CHECK 约束在
    SELECT COUNT(*) INTO v_ck FROM pg_constraint
     WHERE conname = 'ck_sync_ds_auto_sync_enabled';
    IF v_ck <> 1 THEN
        RAISE EXCEPTION '自检失败：auto_sync_enabled 的 CHECK 约束未建出';
    END IF;

    -- 3) 默认值必须是 0 —— 升级后自动同步一律关闭，这是本迁移的核心语义，必须断言
    SELECT COUNT(*) INTO v_def FROM information_schema.columns
     WHERE table_name = 'sync_data_source' AND column_name = 'auto_sync_enabled'
       AND column_default = '0';
    IF v_def <> 1 THEN
        RAISE EXCEPTION '自检失败：auto_sync_enabled 的默认值不是 0（升级后自动同步必须默认关闭）';
    END IF;

    RAISE NOTICE 'V11.634.0 自检通过：auto_sync_enabled（NOT NULL DEFAULT 0）+ CHECK(0,1) + 部分索引';
END $$;
