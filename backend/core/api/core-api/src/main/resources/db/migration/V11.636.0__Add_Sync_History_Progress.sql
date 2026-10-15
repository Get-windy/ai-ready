-- ============================================================
-- 同步进度列：回答「这类单据是全量同步完了，还是只同步了一部分」
--
-- 背景（2026-10-15，用户口径）：
--   「要能核实当前同步的单据是已经全量同步了，还是同步了一部分！这样后续就可以继续同步，
--     当然是否全量要多指标核实。」
--
--   改造前 `sync_history` 只有 `records_total`（**同步结束时**才写）与 `records_synced`，
--   同步**进行中**看不出任何进度 —— 一次全量跑 20 小时，用户只知道"在跑"，
--   不知道拉到哪了、还剩多少，也就无从判断能不能"接着上次继续"。
--
-- 本批加两列（与 V11.635.0 的 last_activity_at 合起来构成"进度三件套"）：
--   `source_total`   源系统报告的**总条数**（第一页就拿到，边跑边写）
--   `pages_fetched`  **已拉取页数**（每页 +1）
--
-- 是否"已全量"要**多指标交叉核实**，不能只看一个数：
--   ① `source_total`        源系统自己报的总数
--   ② `records_synced`      本次实际同步成功的条数
--   ③ `pages_fetched`       已拉页数（× 页大小 ≈ 已覆盖范围）
--   ④ 本地业务表实际行数     落库后的真实结果（由使用方另行核对）
--   ⇒ 判据：`source_total` 有值 且 `records_synced >= source_total` 且 `status='success'`。
--     任一缺失/不符 ⇒ 只到"部分同步"，可继续。
--
-- 【回滚】
--   ALTER TABLE sync_history DROP COLUMN IF EXISTS source_total;
--   ALTER TABLE sync_history DROP COLUMN IF EXISTS pages_fetched;
-- ============================================================

ALTER TABLE sync_history ADD COLUMN IF NOT EXISTS source_total  INTEGER;
ALTER TABLE sync_history ADD COLUMN IF NOT EXISTS pages_fetched INTEGER;

COMMENT ON COLUMN sync_history.source_total IS
    '源系统报告的总条数（第一页即取得，边同步边写）。用于判断"是否已全量"，必须与 records_synced、pages_fetched 交叉核实，单看它会误判';
COMMENT ON COLUMN sync_history.pages_fetched IS
    '已拉取页数（每页 +1）。与 last_activity_at 一起反映"拉到哪了"，也是断点续传的落点';

-- 回填：已完成的历史行，页数按已同步条数粗估没有意义（页大小已变过），一律留 NULL，
-- 由使用方按"无页数字段 = 老记录"处理。这里**刻意不回填**，避免用假数据冒充真实进度。

-- ══════════════════════════════════════════════════════════════
-- 自检：只断言不变量
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_col INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_col FROM information_schema.columns
     WHERE table_name = 'sync_history' AND column_name IN ('source_total', 'pages_fetched');
    IF v_col <> 2 THEN
        RAISE EXCEPTION '自检失败：sync_history 进度列只建出 % / 2（期望 source_total + pages_fetched）', v_col;
    END IF;

    RAISE NOTICE 'V11.636.0 自检通过：sync_history.source_total + pages_fetched（进度可见）';
END $$;
