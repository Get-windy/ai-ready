-- ============================================================
-- 外链同步「默认关闭」收口（2026-10-03，用户第二次裁定）
--
-- ## 一、为什么要再改一次
--
-- V11.606.0 把外链同步拆成独立模块 `sync`（不随租户默认开通），但对**已有启用配置的租户**
-- 做了一次"数据证据补授"（kep 认为"不能把在用的功能关掉"）。用户登录该租户的超管账号后实测：
--   「我看到已配置同步平台是显示已经打开同步功能了！这个是有问题的，
--     是否开启同步需要租户级的超管选择是否启用，以及配置同步平台的登录信息等」
--
-- 也就是：**"要不要开"这件事本身必须是租户超管的显式选择**，不能由平台代劳预置。
-- 具体是两层"已开启"：
--   ① 模块层：`sys_tenant_module` 里有 `sync` 开通行（V11.606.0 数据证据补授的）；
--   ② 配置层：`sync_data_source` 那行 `status = 1`（已启用）—— 页面据此显示"已启用"。
--
-- ## 二、本次改法（两层都归零，交还给租户）
--
--   ① **撤销自动补授**：把 `sync` 的开通行软删（保留痕迹，不做硬删）。
--      代价与意图：租户在菜单里看不到「外链同步」，直到**租户管理员**在「应用中心」
--      自行开启该模块（`POST /api/set/app-center/modules/sync/enable`，白名单自助开通）。
--   ② **配置归零**：把 `sync_data_source` 已启用的行改为 `status = 0`（停用）。
--      引擎的口径是 `WHERE status = 1`（core/db.py#get_tenant_configs），所以停用即不再定时同步。
--      租户进页面看到的是"已禁用"，由他自己点「启用同步」。
--
--   **刻意不做**：不清空 `source_username` / `source_password`。
--   理由：① 密码是**不可逆**的（清了就找不回来），而它在同步引擎侧仍是可用凭据；
--        ② 页面本来就支持租户自己改（登录账号/密码表单，密码不回显、"留空表示沿用原密码"）。
--   若确实要"连账号一起重填"，那是另一次显式决定，不该夹在本次默认关闭里做掉。
--
-- 幂等：UPDATE 全部带条件；软删带 `deleted = 0` 条件；重复执行无副作用。
-- 回滚：把本次软删的开通行改回 `deleted = 0`；把 `sync_data_source` 的 status 改回 1
--       （具体哪些行见下方 biz_migration_log 的列举）。
-- ============================================================

-- ── ① 体检：报出当前"已开启"的规模（只报告，不中断）──
DO $$
DECLARE
    v_grant   INTEGER;
    v_tenants TEXT;
    v_cfg     INTEGER;
    v_cfg_ids TEXT;
BEGIN
    SELECT COUNT(*) INTO v_grant FROM sys_tenant_module
     WHERE deleted = 0 AND status = 0 AND module_code = 'sync';
    SELECT COALESCE(string_agg(DISTINCT tenant_id::text, ', '), '(无)') INTO v_tenants
      FROM sys_tenant_module WHERE deleted = 0 AND status = 0 AND module_code = 'sync';
    SELECT COUNT(*) INTO v_cfg FROM sync_data_source WHERE deleted = 0 AND status = 1;
    SELECT COALESCE(string_agg(id::text, ', '), '(无)') INTO v_cfg_ids
      FROM sync_data_source WHERE deleted = 0 AND status = 1;

    RAISE NOTICE 'V11.607.0 体检：sync 模块已开通行=%（租户=[%]）；已启用同步配置=% 行（id=[%]）',
        v_grant, v_tenants, v_cfg, v_cfg_ids;
END $$;

-- ── ② 撤销自动补授：sync 开通行软删（不改别的模块）──────────────────
UPDATE sys_tenant_module
   SET deleted = 1, update_time = NOW()
 WHERE deleted = 0
   AND module_code = 'sync';

-- ── ③ 配置层归零：已启用的同步配置改为停用（引擎 WHERE status = 1 不再命中）──
UPDATE sync_data_source
   SET status = 0, update_time = NOW()
 WHERE deleted = 0
   AND status = 1;

-- ── ④ 租户侧**共享凭据**清空（2026-10-03 用户追问后补）────────────────
-- 背景：实测两行配置（租户 1 kingdee / 租户 2104 ql361）用的是**同一个 ql361 账号**。
-- 引擎是按"每行自己的账号"登录的（core/db.py → source adapter，无全局兜底）⇒
-- 「多个租户都开着 + 账号相同」就会各自把**同一套外部数据**拉进自己的租户。
-- 用户口径是"每个租户的同步账号独立、由租户超管自己配" ⇒ 租户侧不能继承平台那套账号。
-- 处置：**非平台租户**的行清空 source_username / source_password，强制租户自己填。
--   · 平台租户（tenant_id = 1）自己的行不动 —— 那是平台自己拉演示数据用的，账号本就属它；
--   · 清空前已把两行的原值备份到 backups/sync-data-source-credentials-20261003.json（已 gitignore），
--     且同一份值也在 tools/.secrets.local.json 的 ql361.* 里，可随时恢复。
UPDATE sync_data_source
   SET source_username = NULL, source_password = NULL, update_time = NOW()
 WHERE deleted = 0
   AND tenant_id <> 1
   AND (source_username IS NOT NULL OR source_password IS NOT NULL);

-- ── ⑤ 变更清单落 biz_migration_log ─────────────────────────────────
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT '外链同步默认关闭（撤补授 + 配置停用 + 清租户侧共享凭据）',
       '(sys_tenant_module 软删 / sync_data_source status→0 / 凭据置空)',
       3,
       'SUCCESS',
       '① 撤销 V11.606.0 的 sync 数据证据补授（开通行软删）；② sync_data_source 的 status=1 全部改为 0'
       '（引擎 WHERE status=1 不再命中）；③ 非平台租户的 source_username/source_password 置空 —— '
       '因为实测两行配置用的是同一个 ql361 账号，谁打开谁就拉同一套数据，与"每租户独立账号"的口径冲突。'
       '判据=用户裁定「是否开启同步需要租户级的超管选择是否启用，以及配置同步平台的登录信息」。'
       '凭据原值备份：backups/sync-data-source-credentials-20261003.json（+ tools/.secrets.local.json 的 ql361.*）。'
       '租户启用路径：应用中心自助开启 sync 模块 → 进外链同步页 → **填自己的平台账号密码** → 点「启用同步」。'
       '回滚：开通行 deleted 改回 0；status 改回 1；凭据从上述备份恢复。',
       NOW()
WHERE NOT EXISTS (SELECT 1 FROM biz_migration_log
                   WHERE source_table = '外链同步默认关闭（撤补授 + 配置停用 + 清租户侧共享凭据）'
                     AND target_table = '(sys_tenant_module 软删 / sync_data_source status→0 / 凭据置空)');

-- ── ⑤ 自检：断言"默认关闭"这个不变量（不做行数快照，只断言状态）──
DO $$
DECLARE
    v_grant INTEGER;
    v_cfg   INTEGER;
    v_cred  INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_grant FROM sys_tenant_module
     WHERE deleted = 0 AND status = 0 AND module_code = 'sync';
    IF v_grant <> 0 THEN
        RAISE EXCEPTION 'V11.607.0 自检失败：仍有 % 个租户被预置开通 sync（应为 0，交给租户自己开）', v_grant;
    END IF;

    SELECT COUNT(*) INTO v_cfg FROM sync_data_source WHERE deleted = 0 AND status = 1;
    IF v_cfg <> 0 THEN
        RAISE EXCEPTION 'V11.607.0 自检失败：仍有 % 行同步配置是"已启用"（应为 0，交给租户自己开）', v_cfg;
    END IF;

    -- 非平台租户不得残留共享凭据（否则"谁打开谁拉同一套数据"）
    SELECT COUNT(*) INTO v_cred FROM sync_data_source
     WHERE deleted = 0 AND tenant_id <> 1
       AND (source_username IS NOT NULL OR source_password IS NOT NULL);
    IF v_cred <> 0 THEN
        RAISE EXCEPTION 'V11.607.0 自检失败：仍有 % 行"非平台租户"的同步配置带着凭据（应为 0）', v_cred;
    END IF;
END $$;
