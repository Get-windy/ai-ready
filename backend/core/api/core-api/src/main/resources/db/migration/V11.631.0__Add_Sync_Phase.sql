-- ============================================================
-- 外链同步：引入「系统切换阶段」phase —— 让同步知道"现在处于哪一步"
--
-- ## 为什么需要它（2026-10-14）
--   租户换系统的**正确用法**是一条三阶段路线，不是"一次性把数据搬过来"：
--     ① external_primary 外链为准：旧系统还在用，单据全量同步进来；
--     ② dual 双系统并行：两边都在录单；**库存/资金/往来余额必须以本系统为准**
--        （并行期旧系统的这些数本身就不准），单据继续同步；
--     ③ internal_only 只用本系统：停止同步，全部切到本系统。
--
--   在此之前，全仓**没有任何"阶段"概念**（Java / Python / 前端 / 迁移脚本 grep
--   `phase|stage|阶段` 零命中），同步范围只能靠人手改 `bill_types` 表达 ——
--   而阶段二真正要禁的不是"某类单据"，是"**基础资料以旧系统为准**"，
--   这一条用 bill_types 根本表达不出来。
--
--   ⇒ 本迁移加一等公民 `phase`，由它派生"允许的同步范围"与"基础资料的权威方"。
--     消费点：引擎 core/db.py 读取 → orchestrator 校验 → master_sync 的权威方闸门。
--
-- ## 默认值为什么是 external_primary
--   现有租户（dev 库两条配置）本来就在按"外链为准"全量同步，默认值必须保持**行为不变**。
--   阶段推进是租户的显式动作，绝不能靠迁移"猜"。
--
-- ## 取值域（用 CHECK 约束钉住，任何层写错都进不来）
--   external_primary / dual / internal_only
--
-- ## 幂等 / 回滚
--   ADD COLUMN IF NOT EXISTS + 约束按 pg_constraint 名判存在 ⇒ 可重复执行。
--   回滚：ALTER TABLE sync_data_source DROP CONSTRAINT IF EXISTS ck_sync_data_source_phase;
--         ALTER TABLE sync_data_source DROP COLUMN IF EXISTS phase;
--
-- ## 自检（断言不变量，不锁条数 —— 见 flyway-selfcheck-no-snapshot-assert）
--   ① 列存在；② 无越界取值。**不断言配置条数**：那是活数据，会被业务改。
-- ============================================================

ALTER TABLE sync_data_source
    ADD COLUMN IF NOT EXISTS phase VARCHAR(32) NOT NULL DEFAULT 'external_primary';

COMMENT ON COLUMN sync_data_source.phase IS
    '系统切换阶段：external_primary=外链为准(阶段一，单据与基础资料均以源为准) / '
    'dual=双系统并行(阶段二，单据继续同步，但库存/资金/往来余额以本系统为准、禁止被源绝对量覆盖) / '
    'internal_only=只用本系统(阶段三，停止一切同步)。由租户显式推进，迁移只给默认值。';

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_sync_data_source_phase') THEN
        ALTER TABLE sync_data_source ADD CONSTRAINT ck_sync_data_source_phase
            CHECK (phase IN ('external_primary', 'dual', 'internal_only'));
    END IF;
END $$;

DO $$
DECLARE
    v_bad INTEGER;
BEGIN
    -- ① 列必须在（用 information_schema 而不是 select * 探测）
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
         WHERE table_name = 'sync_data_source' AND column_name = 'phase'
    ) THEN
        RAISE EXCEPTION '自检失败：sync_data_source.phase 列未建成';
    END IF;

    -- ② 取值不得越界（不变量：域约束；与上面的 CHECK 双保险，CHECK 被误删时这里能拦住）
    SELECT COUNT(*) INTO v_bad FROM sync_data_source
     WHERE phase IS NULL OR phase NOT IN ('external_primary', 'dual', 'internal_only');
    IF v_bad > 0 THEN
        RAISE EXCEPTION '自检失败：sync_data_source.phase 有 % 行取值越界', v_bad;
    END IF;

    RAISE NOTICE 'V11.631.0 自检通过：phase 列与域约束已就位（默认 external_primary）';
END $$;
