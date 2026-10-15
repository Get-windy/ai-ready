-- ============================================================
-- 同步历史「最后活动时间」：判断同步是否卡住的**唯一依据**
--
-- 背景（2026-10-15，用户裁定）：
--   最初想用「一次同步跑了超过 30 分钟就当卡住」来提示用户 —— 这是**错的**。
--   全量同步本来就可能跑几小时（源系统 905 会计凭证有 20 万+ 条，实测每页 100 单约 20 秒），
--   把它标成"卡住"是误报。
--
--   正确的判据只有一条：**还有没有数据在动**。
--     · 有活动（还在落数据）→ 就是在同步，跑多久都正常；
--     · 一段时间没有任何活动 → 才是真的卡住了。
--
--   而"有没有活动"必须由**同步侧**来盖时间戳 —— 前端拿不到引擎的内部循环状态，
--   也不能靠 `sync_records` 反推（源系统返回空页时不会新增记录，会误判为卡住）。
--
-- 语义：
--   `start_time`       本次同步**开始**的时刻（不变）
--   `last_activity_at` 本次同步**最后一次有数据活动**的时刻（引擎每拉完一页就盖一次）
--   ⇒ 前端用 `NOW() - last_activity_at` 判断卡住；`status='running'` 且该值很久不动 = 卡住。
--
-- 【回滚】
--   ALTER TABLE sync_history DROP COLUMN IF EXISTS last_activity_at;
-- ============================================================

ALTER TABLE sync_history
    ADD COLUMN IF NOT EXISTS last_activity_at TIMESTAMP;

COMMENT ON COLUMN sync_history.last_activity_at IS
    '本次同步最后一次有数据活动的时刻（引擎每拉完一页盖一次）。与 start_time 一起用于判断"是还在同步还是卡住了"——只看时长的判据是错的';

-- 回填：存量记录用 start_time 兜底。
-- 不回填的话，所有旧记录该列都是 NULL，前端判"无活动"会一律当成卡住（误报）。
-- 注意只回填 NULL 的行，保证幂等（重跑不会覆盖引擎已经盖上的真实活动时间）。
UPDATE sync_history
   SET last_activity_at = start_time
 WHERE last_activity_at IS NULL;

-- ══════════════════════════════════════════════════════════════
-- 自检：只断言不变量
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_col INTEGER;
    v_null INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_col FROM information_schema.columns
     WHERE table_name = 'sync_history' AND column_name = 'last_activity_at';
    IF v_col <> 1 THEN
        RAISE EXCEPTION '自检失败：sync_history.last_activity_at 未建出';
    END IF;

    -- 回填后不应再有无活动的历史行（NULL 会让前端把旧记录全判成卡住）
    SELECT COUNT(*) INTO v_null FROM sync_history WHERE last_activity_at IS NULL;
    IF v_null > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 行 sync_history.last_activity_at 为 NULL', v_null;
    END IF;

    RAISE NOTICE 'V11.635.0 自检通过：sync_history.last_activity_at（已回填，无 NULL）';
END $$;
