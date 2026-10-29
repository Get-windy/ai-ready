-- ══════════════════════════════════════════════════════════════════════════════
-- 会计科目主数据口径归一：借贷方向 + 64xx 科目类型
--
-- ── 背景 ─────────────────────────────────────────────────────────────────
--   外链同步（`sync-engine/core/master_sync.py` 的 `_sync_subject`）此前把源系统
--   ql361 的字段原样写进 finance_account_subject，两处口径没有翻译：
--
--   ① direction：源系统 `jd` 是 **0=贷、1=借**；
--      本系统 direction 是 **1=借、2=贷**。
--      结果：贷方科目被写成 0（本系统视为未知/非法），借方科目被写成 1（碰巧正确）。
--
--   ② subject_type：源系统把 64xx（主营业务成本/其他业务成本/税金及附加）归为
--      「损益类」，本系统按 **成本类(4)** 参与报表（利润表成本行、存货结转口径）；
--      同步按首位 6→5 推断，把它们写成了损益类 5。
--
--   代码侧已在 `_sync_subject` 中修正：jd 0→2 / 1→1，64xx → 4；
--   本迁移只负责把**存量**数据拨到同一口径，防止下一次同步前的报表继续错。
--
-- ── 范围与幂等 ───────────────────────────────────────────────────────────
--   · 全租户执行：同步由各租户分别跑，脏值可能出现在任何租户下；
--   · 第一条只动 direction ∈ (0,1) 的行，已是 2 的行不动；
--   · 第二条只动 64xx 且 subject_type = 5 的行，已是 4 的行不动；
--   · 两条都是「按旧值精确命中」，重复执行结果不变。
--
-- ── 种子数据安全性 ───────────────────────────────────────────────────────
--   V11.633.0 播种的科目 direction 只有 1/2（借方 1、贷方 2），subject_type
--   也没有 64xx+5 的组合，因此本迁移不会误改种子租户的正常数据。
--
-- ── 回滚 ─────────────────────────────────────────────────────────────────
--   数据方向不建议自动回滚（无法区分哪些行原本就是 1 / 2）；
--   如需人工恢复，请用回填前建立的备份表
--   finance_account_subject_bak_20261020（仅 dev 库存在）。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 借贷方向：源系统 jd 0=贷 / 1=借 → 本系统 1=借 / 2=贷 ───────────────────
UPDATE finance_account_subject
   SET direction = CASE direction WHEN 0 THEN 2 WHEN 1 THEN 1 ELSE direction END
 WHERE direction IN (0, 1);

-- ── ② 64xx：源系统归损益类 → 本系统按成本类(4)参与报表 ────────────────────────
UPDATE finance_account_subject
   SET subject_type = 4
 WHERE subject_code LIKE '64%'
   AND subject_type = 5;

-- ── ③ 自检（NOTICE，不阻断迁移链）────────────────────────────────────────
DO $$
DECLARE
    bad_direction integer;
    bad_cost_type integer;
BEGIN
    -- 归一后 1 是本系统合法的「借」，只需排查非法的 0（源系统贷方残留）
    SELECT count(*) INTO bad_direction
      FROM finance_account_subject
     WHERE direction = 0;

    SELECT count(*) INTO bad_cost_type
      FROM finance_account_subject
     WHERE subject_code LIKE '64%'
       AND subject_type = 5;

    IF bad_direction > 0 THEN
        RAISE NOTICE 'V11.663.0: 仍有 % 行 direction 为非法值 0', bad_direction;
    END IF;

    IF bad_cost_type > 0 THEN
        RAISE NOTICE 'V11.663.0: 仍有 % 行 64xx 科目为损益类 5', bad_cost_type;
    END IF;

    RAISE NOTICE 'V11.663.0: 科目方向/成本类口径归一完成';
END $$;
