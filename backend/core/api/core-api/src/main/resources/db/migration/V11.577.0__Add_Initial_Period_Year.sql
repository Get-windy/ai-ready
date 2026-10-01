-- ============================================================
-- 期初数据补「归属年度」：库存期初 + 资金账户期初
--
-- ## 为什么要这一列（业界口径调研，2026-10-01）
--
-- 用户提问「期初年度不只是库存的问题，资金、应收应付都应该有」。查业界做法后确认这个判断：
--
--   · **用友 U8**：总账「结转上年数据」时若新年度已录期初会提示
--     「本年已经录入期初余额，继续执行结转上年将清除已录入的期初数据」——
--     说明期初是**按会计年**独立存放、且可被上年结转覆盖的。
--     期初的锁定点是「**已记账**」：记账后不能改期初，要改必须「恢复记账到期初」。
--   · **金蝶**：「账户初始数据**仅允许在启用期间录入或修改**；如已完成结账，需先
--     **反结账至启用期间**再操作」，且「期初数据受出纳所在期间和进销存期间影响，
--     只有出纳管理、库存管理都**没结账**才能编辑」。
--     ⇒ 关键结论：**库存期初与财务期初受同一套「期间结账」约束**，不是两套规则。
--   · 年结后的通用解锁路径都是「**反结账 → 调整上年 → 重新结转**」。
--
-- 本仓现状：财务侧**已经**按年度存期初（`finance_initial_subject.period_year`、
-- `finance_initial_partner.period_year`，并按该年度会计期间是否全部关账做硬拦），
-- 而**库存期初（erp_stock.is_initial=1）没有年度**、资金账户（finance_account）也**没有期初余额**。
-- 结果就是本列要解决的那个 P1：**已月结年度的库存期初仍可改数量/单价**，而财务期初同龄径已硬拦。
--
-- ## 本次做法（对齐既有财务口径，不新造概念）
--
--   1. `erp_stock.initial_period_year`：该期初行**归属的会计年度**。
--      回填取 `create_time` 的年份 —— 本仓的期初行都是同步/建账时一次性灌入的，
--      没有更早的业务日期可用；回填后由页面在录入时显式指定/修正。
--   2. `finance_account.initial_balance` + `initial_period_year`：资金账户（现金/银行）
--      的期初余额与归属年度。此前账户只有 `balance`（当前余额），期初是缺失的 ——
--      于是「期初 + 本期发生 = 期末」这条最基本的资金勾稽没有起点，对不上账时无从追。
--      `initial_balance` 回填 0（不猜测历史期初；0 表示"未录入"）。
--
-- ⚠️ 没有把 `period_year` 设成 NOT NULL：期初行之外的历史数据不需要它；
--    页面录入时按业务年写入。校验逻辑在 Service 侧（见 StockServiceImpl）。
--
-- 幂等：IF NOT EXISTS + 条件回填（只回填 NULL），重复执行无副作用。
-- ============================================================

ALTER TABLE erp_stock ADD COLUMN IF NOT EXISTS initial_period_year INTEGER;
COMMENT ON COLUMN erp_stock.initial_period_year IS
    '期初库存归属的会计年度（仅 is_initial=1 有意义）。该年度会计期间已全部关账时禁止修改期初，'
    '口径与财务期初（finance_initial_subject.period_year）一致';

-- 回填：只填期初行且尚未有年度的，取建单年份（本仓期初行都是建账时一次性灌入，无更早业务日期可用）
UPDATE erp_stock
   SET initial_period_year = EXTRACT(YEAR FROM COALESCE(create_time, NOW()))::int
 WHERE is_initial = 1
   AND initial_period_year IS NULL
   AND deleted = 0;

ALTER TABLE finance_account ADD COLUMN IF NOT EXISTS initial_balance NUMERIC(18,2) DEFAULT 0;
ALTER TABLE finance_account ADD COLUMN IF NOT EXISTS initial_period_year INTEGER;
COMMENT ON COLUMN finance_account.initial_balance IS
    '期初余额（现金/银行账户的建账期初）。「期初 + 本期发生 = 期末」的起点；0 表示未录入';
COMMENT ON COLUMN finance_account.initial_period_year IS
    '期初余额归属的会计年度；该年度已全部关账时禁止修改（口径同财务期初）';

-- 注意软删列名：财务这几张表用的是 `deleted_flag`（不是 `deleted`），见 MyBatisPlusConfig 的注释
UPDATE finance_account
   SET initial_balance = 0
 WHERE initial_balance IS NULL
   AND deleted_flag = 0;
