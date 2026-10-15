-- ============================================================
-- 同步历史记「本次抓取的时间窗」（sync_from / sync_to）
--
-- 用户口径（2026-10-15）：「肯定可以核查的，比如**日期间隔是多久**、加载多少页等」
--
-- 为什么这两列是"能不能核查完整性"的地基：
--   现在的同步是**一次全量抓**（`client.get_bill_list` 的 conditionparam 里只有 billtype，
--   不带任何日期），跑完只留下「成功 N 条」。于是：
--     · 无法回答"这次到底覆盖了哪段时间"，也就无从判断**有没有漏掉某一段**；
--     · 更没法做爬虫的**分片累加核实**（把时间切成若干段分别抓、累加，
--       与一次全量的 total 对照 —— 一次说 51、分片累加得 5000 ⇒ 51 当场被证伪）。
--   先把窗口记下来，分片与核对才有落脚点。
--
-- 语义：
--   `sync_from`  本次抓取的**起点**（增量 = 上次成功时间；全量 = NULL「不限起点」）
--   `sync_to`    本次抓取的**终点**（通常为 NULL = 抓到当下）
--   两者都为空 = 一次不限窗口的全量。
--
-- 【回滚】
--   ALTER TABLE sync_history DROP COLUMN IF EXISTS sync_from;
--   ALTER TABLE sync_history DROP COLUMN IF EXISTS sync_to;
-- ============================================================

ALTER TABLE sync_history ADD COLUMN IF NOT EXISTS sync_from TIMESTAMP;
ALTER TABLE sync_history ADD COLUMN IF NOT EXISTS sync_to   TIMESTAMP;

COMMENT ON COLUMN sync_history.sync_from IS
    '本次抓取的起点（增量=上次成功时间；全量=NULL=不限起点）。用于回答"这次覆盖了哪段时间"以及分片累加核实';
COMMENT ON COLUMN sync_history.sync_to IS
    '本次抓取的终点（通常 NULL = 抓到当下）';

-- 刻意**不回填**：老记录当时抓的是哪段窗口已经不可考，编一个值比留空更有害。

DO $$
DECLARE
    v_col INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_col FROM information_schema.columns
     WHERE table_name = 'sync_history' AND column_name IN ('sync_from', 'sync_to');
    IF v_col <> 2 THEN
        RAISE EXCEPTION '自检失败：sync_history 时间窗列只建出 % / 2', v_col;
    END IF;
    RAISE NOTICE 'V11.639.0 自检通过：sync_history.sync_from / sync_to（抓取窗口可查）';
END $$;
