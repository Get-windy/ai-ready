-- ============================================================
-- 客商合并留痕表（审计 E2）
--
-- ## 背景：合并目前「不可回滚」
--
-- `MdCustomerController#mergePartner`（PUT /api/erp/md/customer/{id}/merge-partner）做三件事：
--   ① 把源档案在**全部业务表**里的引用迁到目标（`migratePartyReferences`，按 information_schema
--      动态发现引用列，实测 4 种列名 party_id/partner_id/customer_id/supplier_id，
--      施工期实测覆盖 ERP/CRM/WMS/DMS/财务/商城 90+ 处）；
--   ② 目标主档承接身份 roles / 分类补位 / 期初金额累加；
--   ③ 源档案**物理删除**（`DELETE FROM biz_party`，绕过 @TableLogic）。
--      ⚠️ 2026-10-02 口径返工（第二批指令 T3 / V11.585）：③ 已改为**逻辑删除**
--      （`UPDATE biz_party SET deleted = 1`，见 MdCustomerController#mergePartner）。
--      本表（留痕）的职责不变，且因源行不再物理消失，`source_snapshot` 与软删行可互为印证。
--
-- 第 ③ 步是这套流程里唯一不可逆的动作：行没了就没有"它原来长什么样"的副本，
-- 一旦是"合错了对象"（选错目标），既无法还原源档案，也无法知道当时迁走了多少条引用。
-- 事务只能保证"要么全成、要么全不成"，防的是流程中途失败，防不了"合完才发现合错了"。
--
-- ## 本表做什么 / 不做什么（把边界说清楚，避免过度承诺）
--
-- 做：记录**合并前源档案的整行快照** + 迁移计数 + 操作人与时间 ⇒ 合并可追溯；
--     源档案的主档字段可以据此**人工还原**（重新插入 biz_party 一行）。
-- 不做：不做自动回滚。引用迁移是 90+ 张表上的 UPDATE，要把它们精确倒回去需要
--       "每张表动了哪些行"的逐行记录，本表没有记，因此**引用层面只能人工排查**。
--      （如果将来确有自动回滚需求，再补一张 merge_ref_detail 记录 target/row_id 级别明细。）
--
-- ## 幂等
--
-- CREATE TABLE / INDEX IF NOT EXISTS：重复执行无副作用。
-- ============================================================

CREATE TABLE IF NOT EXISTS biz_party_merge_log (
    id                BIGINT       PRIMARY KEY,
    tenant_id         BIGINT,
    source_id         BIGINT       NOT NULL,
    -- 合并前源档案整行 JSON（PostgreSQL row_to_json 原样落库），人工还原的唯一依据
    source_snapshot   TEXT         NOT NULL,
    target_id         BIGINT       NOT NULL,
    moved_contacts    INTEGER      NOT NULL DEFAULT 0,
    moved_attachments INTEGER      NOT NULL DEFAULT 0,
    -- 引用迁移命中的业务行数（累加值，不含按表拆分）
    moved_references  INTEGER      NOT NULL DEFAULT 0,
    merged_by         BIGINT,
    merge_time        TIMESTAMP    NOT NULL DEFAULT now()
);

COMMENT ON TABLE biz_party_merge_log IS
    '客商合并留痕（审计 E2）：合并前源档案快照 + 迁移计数，供事后追溯与人工还原主档';
COMMENT ON COLUMN biz_party_merge_log.source_snapshot IS
    '合并前 biz_party 整行 row_to_json；源行已被物理删除，本列是其唯一副本';

CREATE INDEX IF NOT EXISTS idx_biz_party_merge_log_source ON biz_party_merge_log (source_id);
CREATE INDEX IF NOT EXISTS idx_biz_party_merge_log_target ON biz_party_merge_log (target_id);

-- 自检：只断言结构不变量（表 + 两个索引存在），不断言行数
DO $$
DECLARE
    v_table INTEGER;
    v_index INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_table FROM information_schema.tables
     WHERE table_name = 'biz_party_merge_log';
    SELECT COUNT(*) INTO v_index FROM pg_indexes
     WHERE tablename = 'biz_party_merge_log'
       AND indexname IN ('idx_biz_party_merge_log_source', 'idx_biz_party_merge_log_target');
    IF v_table <> 1 OR v_index <> 2 THEN
        RAISE EXCEPTION 'V11.585.0 自检失败：表=%（期望1）索引=%（期望2）', v_table, v_index;
    END IF;
    RAISE NOTICE 'V11.585.0 自检通过：biz_party_merge_log 表与两个索引均已建立';
END $$;
