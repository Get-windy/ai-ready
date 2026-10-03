-- ============================================================
-- 同步配置的账号/密码**一律清空**，由租户自己配置（2026-10-03，用户第三次收口）
--
-- ## 一、为什么还要再清一次
--
-- V11.607.0 只清了**非平台租户**的凭据，刻意保留了平台租户（tenant_id = 1）那一行 ——
-- 当时的理由是"那是平台自己拉演示数据用的账号，本就属它"。
-- 用户随后明确：「**非平台租户和平台租户的账号/密码都置空，租户自己配置**」。
--
-- 口径统一为：**同步配置里的登录凭据永远由使用方（租户）自己填**，
-- 系统不预置任何账号 —— 包括平台自己的那份。这样"谁打开同步，谁就得先填自己的账号"，
-- 不会出现"某租户打开后发现账号已经填好了、还是别人的"（V11.607.0 已经消掉了"多租户共用同一账号"
-- 的那一层，这里是同一条口径的最后一格）。
--
-- ## 二、备份（可回滚）
--
-- 清空前的原值已落在 `backups/sync-data-source-credentials-20261003.json`（含两行，
-- 已 gitignore），同一份值也在 `tools/.secrets.local.json` 的 `ql361.*` 里。
--
-- 幂等：只更新还存在凭据的行；重复执行无副作用。
-- 回滚：从上述备份把 source_username / source_password 写回对应 id 的行。
-- ============================================================

-- ── ① 体检：报出还带凭据的行（只报告，不中断）──
DO $$
DECLARE
    v_rows  INTEGER;
    v_ids   TEXT;
    v_tenants TEXT;
BEGIN
    SELECT COUNT(*) INTO v_rows FROM sync_data_source
     WHERE deleted = 0 AND (source_username IS NOT NULL OR source_password IS NOT NULL);
    SELECT COALESCE(string_agg(id::text, ', '), '(无)') INTO v_ids FROM sync_data_source
     WHERE deleted = 0 AND (source_username IS NOT NULL OR source_password IS NOT NULL);
    SELECT COALESCE(string_agg(DISTINCT tenant_id::text, ', '), '(无)') INTO v_tenants FROM sync_data_source
     WHERE deleted = 0 AND (source_username IS NOT NULL OR source_password IS NOT NULL);
    RAISE NOTICE 'V11.608.0 体检：仍带凭据的同步配置 = % 行（id=[%]，租户=[%]）', v_rows, v_ids, v_tenants;
END $$;

-- ── ② 清空**所有**行的凭据（含平台租户）────────────────────────────
UPDATE sync_data_source
   SET source_username = NULL, source_password = NULL, update_time = NOW()
 WHERE deleted = 0
   AND (source_username IS NOT NULL OR source_password IS NOT NULL);

-- ── ③ 变更清单落 biz_migration_log ─────────────────────────────────
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT '同步配置凭据全清（含平台租户）',
       '(sync_data_source.source_username/source_password → NULL)',
       1,
       'SUCCESS',
       '把 sync_data_source 里**所有**行的 source_username / source_password 置空（V11.607.0 只清了非平台租户）。'
       '判据=用户裁定「非平台租户和平台租户的账号/密码都置空，租户自己配置」。'
       '清空前的两行原值备份在 backups/sync-data-source-credentials-20261003.json（gitignore），'
       '同值也在 tools/.secrets.local.json 的 ql361.* 里。'
       '回滚：从备份按 id 写回。',
       NOW()
WHERE NOT EXISTS (SELECT 1 FROM biz_migration_log
                   WHERE source_table = '同步配置凭据全清（含平台租户）'
                     AND target_table = '(sync_data_source.source_username/source_password → NULL)');

-- ── ④ 自检：不变量 —— 库里不再有任何同步凭据 ──────────────────────
DO $$
DECLARE
    v_left INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_left FROM sync_data_source
     WHERE deleted = 0 AND (source_username IS NOT NULL OR source_password IS NOT NULL);
    IF v_left <> 0 THEN
        RAISE EXCEPTION 'V11.608.0 自检失败：仍有 % 行同步配置带着账号/密码（应为 0）', v_left;
    END IF;
END $$;
