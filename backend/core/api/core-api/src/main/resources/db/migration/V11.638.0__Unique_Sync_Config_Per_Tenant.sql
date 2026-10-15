-- ============================================================
-- 每个租户**只能有一条**外链同步配置
--
-- 用户口径（2026-10-15）：
--   「同租户配了多条同平台配置，或者同时多个不同同步平台配置，应该不能允许，
--     这会出现数据错误！」
--
-- 为什么必须挡住（不是洁癖，是真会写错数据）：
--   ① **同平台两条配置 = 两个 config_id ⇒ 两把独立的同步锁 ⇒ 真并行**
--      （锁的粒度见 `sync-engine/core/orchestrator.py` 的 `_config_locks[config_id]`）。
--      若两条用同一个外部账号，ql361 是「后登录踢前登录」⇒ 两边互相踢，
--      表现为反复"认证错误 → 重新登录"、同步永远跑不完（2026-10-15 实际踩过）。
--   ② **不同平台的多条配置之间**虽然账号不同，但都从**同一个出口 IP** 出去：
--      平台一旦按 IP 限流，一条跑凶了会连累另一条；库存/资金这类绝对量同步叠加时，
--      先后顺序不确定 ⇒ 谁覆盖谁不确定。
--   ③ 从产品口径看，一个租户就该"绑一个旧系统"，多绑本身也没有业务含义。
--
-- 为什么约束落在 `tenant_id`（而不是 `(tenant_id, source_type)`）：
--   按 `(tenant_id, source_type)` 只挡得住①挡不住②。用户明确说了"或者同时多个不同
--   同步平台配置"也不能允许 ⇒ 只按租户唯一。
--
-- ⚠️ 部分唯一索引（`WHERE deleted = 0`）是**刻意的**：逻辑删除语义下，
--    租户删掉旧配置后必须还能建新的（范式同 V11.584.0）。
--
-- 【回滚】
--   DROP INDEX IF EXISTS uk_sync_ds_tenant_alive;
-- ============================================================

-- 前置自检：加约束前先确认现有数据不违反它，否则索引建不上、会以
-- "could not create unique index ... contains duplicated values" 的形式炸在迁移里，
-- 而那个报错不会告诉你**是哪个租户重复了**。先自己查一次、把话说清楚。
DO $$
DECLARE
    dup RECORD;
    dup_cnt INTEGER := 0;
BEGIN
    FOR dup IN
        SELECT tenant_id, COUNT(*) AS n
          FROM sync_data_source
         WHERE deleted = 0
         GROUP BY tenant_id
        HAVING COUNT(*) > 1
    LOOP
        dup_cnt := dup_cnt + 1;
        RAISE WARNING '租户 % 有 % 条未删除的同步配置，无法加"每租户一条"唯一约束', dup.tenant_id, dup.n;
    END LOOP;

    IF dup_cnt > 0 THEN
        RAISE EXCEPTION
            '自检失败：有 % 个租户配了多条同步配置。请先人工收敛（保留一条、删除或停用其余），再重跑本迁移', dup_cnt;
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_sync_ds_tenant_alive
    ON sync_data_source (tenant_id) WHERE deleted = 0;

COMMENT ON INDEX uk_sync_ds_tenant_alive IS
    '每个租户至多一条未删除的同步配置（用户口径 2026-10-15：多条会并行互相踢、或争同一出口 IP 的配额，会写错数据）';

-- ══════════════════════════════════════════════════════════════
-- 自检
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_idx INTEGER;
    v_dup INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE tablename = 'sync_data_source' AND indexname = 'uk_sync_ds_tenant_alive';
    IF v_idx <> 1 THEN
        RAISE EXCEPTION '自检失败：唯一索引 uk_sync_ds_tenant_alive 未建出';
    END IF;

    SELECT COUNT(*) INTO v_dup FROM (
        SELECT tenant_id FROM sync_data_source WHERE deleted = 0
         GROUP BY tenant_id HAVING COUNT(*) > 1
    ) t;
    IF v_dup > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 个租户配了多条配置', v_dup;
    END IF;

    RAISE NOTICE 'V11.638.0 自检通过：每租户至多一条同步配置（部分唯一索引）';
END $$;
