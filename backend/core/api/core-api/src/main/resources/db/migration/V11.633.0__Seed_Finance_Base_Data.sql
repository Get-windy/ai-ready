-- ============================================================
-- V11.633.0：初始化财务基础数据（会计科目 / 账套 / 会计期间）
--
-- ## 为什么需要
--   「外链同步 → 单据 → 总账 → 利润表」这条链目前断在**基础数据层为空**：
--   `finance_account_subject` / `sys_accounting_book` / `fin_accounting_period` 全 0 行。
--   会计科目为空 ⇒ 业财集成生成凭证时按科目码查不到，直接抛「科目编码不存在」
--   并把整笔业务回滚（BusinessAccountingServiceImpl#createVoucherFromBusiness:
--   `findBySubjectCode(...).orElseThrow(...)`，凭证与业务同事务）；
--   会计期间为空 ⇒ VoucherServiceImpl#assertPeriodOpen 的 `ifPresent` 不触发，
--   「已关账期间禁止记账」这条红线静默失效（VoucherServiceImpl.java:144-149）；
--   账套为空 ⇒ 记账/报表缺少核算主体。
--
--   历史种子 V11.28.0 / V11.389.0 曾在 `tenant_id = 1` 下播过一批科目，但本库
--   这三张表现为 0 行（业务数据被清理），且那两支写的是平台租户 1，与本次要修的
--   业务租户不是同一个 ⇒ 必须按当前租户重播（见下「租户口径」）。
--
-- ## 租户口径（tenant_id = 2104228493089542145）
--   三张表**均带 tenant_id、且均不在** MyBatisPlusConfig.IGNORE_TENANT_TABLES
--   （core-base/.../base/config/MyBatisPlusConfig.java:30-262）内 ⇒ 由租户拦截器
--   按**会话租户**自动过滤。本租户为 2104228493089542145（sys_tenant.tenant_code=HZJDYPSH），
--   所以三个 INSERT 都必须显式写 tenant_id = 2104228493089542145，
--   写 1 或 0 会话里一律读不到（"表建了却读不出来"的经典形态）。
--   AccountsSubject / AccountingPeriod 继承的 BaseEntity 有 tenant_id 与 deleted_flag
--   （erp-finance/.../model/entity/BaseEntity.java:52,58）。
--
-- ## 口径依据
--   · subject_type：1-资产 2-负债 3-权益 4-成本 5-损益
--     （erp-finance/.../model/entity/AccountSubject.java:43-48；报表判定同口径：
--      FinancialReportServiceImpl.java:197-202 资产/负债/权益取 1/2/3，
--      :552 过滤 4‖5，:604 `== 4` 单列成本类分支）
--   · direction：1-借方 2-贷方（AccountSubject.java:50-55；
--     FinancialReportServiceImpl.java:575 `direction==1` 视为借方；
--     :606 `direction==2` 判为收入类 ⇒ **收入类科目必须 =2**，否则利润表被误判为费用）
--   · 科目码清单：逐个取自源码里真实的 setSubjectCode / SUBJECT_ 常量 / 报表取数清单
--     （详见下方各组注释的 file:line）
--   · 报表取数（FinancialReportServiceImpl.java:819/830/841/858）：
--     收入 {"6001","6051","6111","6301"}、成本 {"6401","6402","6403"}、
--     费用 {"6601","6602","6603","6701","6711"}、所得税 {"6801"}
--   · 会计期间 status：1-开启 0-关闭（已月结）（AccountingPeriod.java:12-14,53-56；
--     建期间默认 1：AccountingPeriodServiceImpl.java:88）；period_code 格式 yyyy-MM
--     （AccountingPeriod.java:35-38；AccountingPeriodServiceImpl.java:160）
--   · 账套：fiscal_year_start 默认 '01-01'、currency 默认 'CNY'
--     （SysAccountingBookServiceImpl.java:47-48,97-98）；status 1-启用 0-停用
--     （SysAccountingBook.java:49-50）；chart_of_accounts 为自由文本，代码无约定值
--
-- ## 幂等
--   · 科目：finance_account_subject 上**没有** (tenant_id, subject_code) 唯一索引
--     （仅 PK(id) + idx_finance_account_subject_aux_type），故不能用 ON CONFLICT，
--     沿用 NOT EXISTS(tenant_id, subject_code, deleted_flag=0) 守卫。
--   · 期间：WHERE NOT EXISTS(tenant_id, period_code)（虽存在 uk_fin_period_tenant_code，
--     仍用 NOT EXISTS 保持全文件一种写法）。
--   · 账套：WHERE NOT EXISTS(tenant_id, deleted=0) —— 保证「有且仅有一个账套」。
--   重复执行 = 空操作，不报错、不产生重复行。
--
-- ## 回滚
--   DELETE FROM finance_account_subject WHERE tenant_id = 2104228493089542145;
--   DELETE FROM fin_accounting_period   WHERE tenant_id = 2104228493089542145
--                                         AND period_year = EXTRACT(YEAR FROM CURRENT_DATE)::int;
--   DELETE FROM sys_accounting_book     WHERE tenant_id = 2104228493089542145 AND code = 'MAIN';
--
-- ## 自检口径
--   只断言**不变量**（必备科目码齐全 / 科目码不重复 / 有且仅有一个账套 /
--   当年 12 个期间齐全 / period_code 与年月自洽），**不断言"条数=某个数字"这类快照**
--   （血泪教训 flyway-selfcheck-no-snapshot-assert）。失败只 RAISE NOTICE 报出，
--   不 RAISE EXCEPTION（不让本迁移炸掉整条链）。
-- ============================================================

-- ══════════════════════════════════════════════════════════════
-- 一、会计科目（全部建为一级叶子：level=1 / parent_id=NULL / is_leaf=true）
--
--   为什么不做父子层级：代码只按 subject_code 匹配取数
--   （AccountSubjectMapper#findBySubjectCode: `WHERE subject_code=? AND deleted_flag=0`），
--   报表按 level 过滤、按 parentId 汇总，层级缺失只会「不合并」不会漏数
--   （FinancialReportServiceImpl.java:288-304；AccountSubjectTreeBuilder.java:34-36
--   对 parent 不在集合内的节点自动升为顶层，无 parentId 不报错）。
--   全一级叶子零风险且最简，故不做层级。
--
--   科目码 → 名称 → type → dir 及其依据（文件:行）：
--     资产(type1/dir1)：
--       1001 库存现金   CashTransferServiceImpl.java:53、StoredCardAccountingServiceImpl.java:37
--       1002 银行存款   CashTransferServiceImpl.java:54、PaymentAccountingService.java:239
--       1122 应收账款   SalesAccountingService.java:103、PartnerLedgerServiceImpl.java:54
--       1123 预付账款   PaymentAccountingService.java:285
--       1403 库存商品   PurchaseAccountingService.java:88
--       1405 库存商品   SalesAccountingService.java:109,178,355,402
--       1601 固定资产   标准科目表（V11.28.0 既有种子；当前代码无直接引用）
--       1602 累计折旧   FixedAssetAccountingService.java:60（备抵科目，dir=2 贷）
--       1901 待处理财产损溢 ReconciliationServiceImpl.java:314
--     负债(type2/dir2)：
--       2202 应付账款   PurchaseAccountingService.java:94、PartnerLedgerServiceImpl.java:55
--       2203 预收账款   StoredCardAccountingServiceImpl.java:41、PaymentAccountingService.java:245
--       2241 其他应付款 ExpenseAccountingService.java:58
--     权益(type3/dir2)：
--       4001 实收资本   标准科目表（V11.28.0 既有种子）
--       4103 本年利润   MonthClosingServiceImpl.java:75（期末结转损益对方科目）
--     收入(type5/dir2，dir 必须=2 否则利润表 :606 误判）：
--       6001 主营业务收入 SalesAccountingService.java:104、FinancialReportServiceImpl.java:819
--       6051 其他业务收入 FinancialReportServiceImpl.java:819
--       6111 投资收益     FinancialReportServiceImpl.java:819
--       6301 营业外收入   OtherIncomeDocServiceImpl.java:48、FinancialReportServiceImpl.java:819
--     成本(type4/dir1，报表 :604 以 type==4 单列成本类）：
--       6401 主营业务成本 SalesAccountingService.java:108、FinancialReportServiceImpl.java:830
--       6402 其他业务成本 FinancialReportServiceImpl.java:830
--       6403 税金及附加   FinancialReportServiceImpl.java:830
--     费用(type5/dir1）：
--       6601 销售费用     FinancialReportServiceImpl.java:841
--       6602 管理费用     ExpenseDocServiceImpl.java:60、ExpenseAccountingService.java:52
--       6603 财务费用     FinancialReportServiceImpl.java:841
--       6604 折旧费       FixedAssetAccountingService.java:54
--       6701 资产减值损失 FinancialReportServiceImpl.java:841
--       6711 营业外支出   FinancialReportServiceImpl.java:841
--       6801 所得税费用   FinancialReportServiceImpl.java:858
--
--   ⚠️ 未播的码：1000 / 5000 / 8000 / 9500 —— 全仓取证（--include=*.java/sql/vue/ts）
--      只在**测试金额/配置超时/个税起征点**里出现，没有任何 setSubjectCode / 常量 /
--      报表清单引用它们是会计科目码。无依据即不编名称，故不播（详见交付说明）。
-- ══════════════════════════════════════════════════════════════

WITH t AS (SELECT 2104228493089542145::bigint AS tid)
INSERT INTO finance_account_subject
    (subject_code, subject_name, parent_id, level, subject_type, direction,
     is_leaf, is_enabled, deleted_flag, tenant_id, mnemonic_code, full_name, remark,
     created_at, updated_at)
SELECT seed.subject_code, seed.subject_name, NULL::bigint, seed.level,
       seed.subject_type, seed.direction,
       true, true, 0, t.tid, NULL::varchar, seed.subject_name, seed.remark,
       now(), now()
FROM (VALUES
    -- 资产类 1 / 借方 1
    ('1001', '库存现金',       1, 1, 1, '资产类一级科目'),
    ('1002', '银行存款',       1, 1, 1, '资产类一级科目'),
    ('1122', '应收账款',       1, 1, 1, '资产类一级科目'),
    ('1123', '预付账款',       1, 1, 1, '资产类一级科目（预付供应商）'),
    ('1403', '库存商品',       1, 1, 1, '资产类一级科目（采购入库）'),
    ('1405', '库存商品',       1, 1, 1, '资产类一级科目（销售出库结转成本对方科目）'),
    ('1601', '固定资产',       1, 1, 1, '资产类一级科目'),
    ('1602', '累计折旧',       1, 1, 2, '资产备抵科目，贷方余额'),
    ('1901', '待处理财产损溢', 1, 1, 1, '资产类一级科目（对账差异过渡）'),
    -- 负债类 2 / 贷方 2
    ('2202', '应付账款',       1, 2, 2, '负债类一级科目'),
    ('2203', '预收账款',       1, 2, 2, '负债类一级科目（预收/储值卡余额）'),
    ('2241', '其他应付款',     1, 2, 2, '负债类一级科目'),
    -- 权益类 3 / 贷方 2
    ('4001', '实收资本',       1, 3, 2, '权益类一级科目'),
    ('4103', '本年利润',       1, 3, 2, '权益类一级科目（期末结转损益对方科目）'),
    -- 收入类 5 / 贷方 2
    ('6001', '主营业务收入',   1, 5, 2, '损益类（收入）一级科目'),
    ('6051', '其他业务收入',   1, 5, 2, '损益类（收入）一级科目'),
    ('6111', '投资收益',       1, 5, 2, '损益类（收入）一级科目'),
    ('6301', '营业外收入',     1, 5, 2, '损益类（收入）一级科目'),
    -- 成本类 4 / 借方 1
    ('6401', '主营业务成本',   1, 4, 1, '成本类一级科目'),
    ('6402', '其他业务成本',   1, 4, 1, '成本类一级科目'),
    ('6403', '税金及附加',     1, 4, 1, '成本类一级科目'),
    -- 费用类 5 / 借方 1
    ('6601', '销售费用',       1, 5, 1, '损益类（费用）一级科目'),
    ('6602', '管理费用',       1, 5, 1, '损益类（费用）一级科目'),
    ('6603', '财务费用',       1, 5, 1, '损益类（费用）一级科目'),
    ('6604', '折旧费',         1, 5, 1, '损益类（费用）一级科目（固定资产计提折旧）'),
    ('6701', '资产减值损失',   1, 5, 1, '损益类（费用）一级科目'),
    ('6711', '营业外支出',     1, 5, 1, '损益类（费用）一级科目'),
    ('6801', '所得税费用',     1, 5, 1, '损益类（费用）一级科目')
) AS seed(subject_code, subject_name, level, subject_type, direction, remark)
CROSS JOIN t
WHERE NOT EXISTS (
    SELECT 1 FROM finance_account_subject s
     WHERE s.tenant_id = t.tid
       AND s.subject_code = seed.subject_code
       AND s.deleted_flag = 0
);

-- ══════════════════════════════════════════════════════════════
-- 二、账套（每个租户 1 本，status=1 启用）
--
--   code/name 代码无约定默认值，取业务语义化的 'MAIN' / '主账套'；
--   org_id 绑法人（org_type=COMPANY AND is_legal_entity=1，SysAccountingBookServiceImpl.java:186-200）
--   —— 当前 sys_org 无行（业务数据已清空待重新同步），子查询取不到 ⇒ org_id 落 NULL；
--   待法人组织同步进来后可在「账套」页绑定，或按本文件回滚段重跑。
--   fiscal_year_start/currency 取代码默认值（SysAccountingBookServiceImpl.java:47-48,97-98）。
--   chart_of_accounts 代码未约定取值（VARCHAR(64) 自由文本，V11.621.0:149），取 'CAS'。
--   status=1：当前阶段「一个租户只允许启用 1 个账套」（SysAccountingBookServiceImpl.java:202-208），
--   本迁移只建这 1 本，满足约束。
-- ══════════════════════════════════════════════════════════════

WITH t AS (SELECT 2104228493089542145::bigint AS tid)
INSERT INTO sys_accounting_book
    (tenant_id, org_id, code, name, fiscal_year_start, currency, chart_of_accounts,
     status, remark, deleted, create_time, update_time)
SELECT t.tid,
       (SELECT o.id FROM sys_org o
         WHERE o.tenant_id = t.tid
           AND o.org_type = 'COMPANY'
           AND o.is_legal_entity = 1
           AND o.deleted = 0
         ORDER BY o.id
         LIMIT 1),
       'MAIN', '主账套', '01-01', 'CNY', 'CAS',
       1, '由 V11.633.0 初始化（财务基础数据）', 0, now(), now()
FROM t
WHERE NOT EXISTS (
    SELECT 1 FROM sys_accounting_book b
     WHERE b.tenant_id = t.tid
       AND b.deleted = 0
);

-- ══════════════════════════════════════════════════════════════
-- 三、会计期间：当前自然年 12 个月，status=1（开启，未月结）
--
--   年度用 EXTRACT(YEAR FROM CURRENT_DATE) 动态取（不写死年份，避免过期）。
--   period_code = yyyy-MM（AccountingPeriod.java:35-38 与该表 uk_fin_period_tenant_code）。
--   start_date/end_date = 自然月首日/末日；status=1 表示未月结
--   （AccountingPeriod.java:53-56、AccountingPeriodServiceImpl.java:88）。
-- ══════════════════════════════════════════════════════════════

WITH t AS (SELECT 2104228493089542145::bigint AS tid),
     y AS (SELECT EXTRACT(YEAR FROM CURRENT_DATE)::int AS yr)
INSERT INTO fin_accounting_period
    (tenant_id, period_year, period_month, period_code, start_date, end_date,
     status, deleted_flag, remark, created_at, updated_at)
SELECT t.tid,
       y.yr,
       m.mon,
       to_char(make_date(y.yr, m.mon, 1), 'YYYY-MM'),
       make_date(y.yr, m.mon, 1),
       (make_date(y.yr, m.mon, 1) + INTERVAL '1 month' - INTERVAL '1 day')::date,
       1, 0, '由 V11.633.0 初始化', now(), now()
FROM t
CROSS JOIN y
CROSS JOIN generate_series(1, 12) AS m(mon)
WHERE NOT EXISTS (
    SELECT 1 FROM fin_accounting_period p
     WHERE p.tenant_id = t.tid
       AND p.period_code = to_char(make_date(y.yr, m.mon, 1), 'YYYY-MM')
);

-- ══════════════════════════════════════════════════════════════
-- 四、自检：只断言不变量，失败仅 RAISE NOTICE（不让迁移炸）
-- ══════════════════════════════════════════════════════════════

DO $$
DECLARE
    v_tid      BIGINT  := 2104228493089542145;
    v_yr       INTEGER := EXTRACT(YEAR FROM CURRENT_DATE)::int;
    v_missing  INTEGER;
    v_dup      INTEGER;
    v_books    INTEGER;
    v_months   INTEGER;
    v_badcode  INTEGER;
    v_fail     INTEGER := 0;
BEGIN
    -- 1) 必备科目码全部存在（逐个断言，报出缺哪些）
    SELECT COUNT(*) INTO v_missing
      FROM (VALUES ('1001'),('1002'),('1122'),('1123'),('1403'),('1405'),('1601'),
                   ('1602'),('1901'),('2202'),('2203'),('2241'),('4001'),('4103'),
                   ('6001'),('6051'),('6111'),('6301'),('6401'),('6402'),('6403'),
                   ('6601'),('6602'),('6603'),('6604'),('6701'),('6711'),('6801')) AS v(code)
     WHERE NOT EXISTS (
         SELECT 1 FROM finance_account_subject s
          WHERE s.tenant_id = v_tid AND s.subject_code = v.code AND s.deleted_flag = 0);
    IF v_missing > 0 THEN
        v_fail := v_fail + 1;
        RAISE NOTICE '[selfcheck] 会计科目缺少 % 个必备科目码', v_missing;
    END IF;

    -- 2) 科目码不重复（同租户、未删除）
    SELECT COUNT(*) INTO v_dup FROM (
        SELECT subject_code FROM finance_account_subject
         WHERE tenant_id = v_tid AND deleted_flag = 0
         GROUP BY subject_code HAVING COUNT(*) > 1) d;
    IF v_dup > 0 THEN
        v_fail := v_fail + 1;
        RAISE NOTICE '[selfcheck] 存在 % 个重复科目码', v_dup;
    END IF;

    -- 3) 有且仅有一个账套（未删除）
    SELECT COUNT(*) INTO v_books FROM sys_accounting_book
     WHERE tenant_id = v_tid AND deleted = 0;
    IF v_books <> 1 THEN
        v_fail := v_fail + 1;
        RAISE NOTICE '[selfcheck] 账套数 = %（期望恰好 1）', v_books;
    END IF;

    -- 4) 当年 12 个期间齐全（按月份集合完整性断言，不是全表条数快照）
    SELECT COUNT(DISTINCT period_month) INTO v_months
      FROM fin_accounting_period
     WHERE tenant_id = v_tid AND period_year = v_yr AND deleted_flag = 0
       AND period_month BETWEEN 1 AND 12;
    IF v_months <> 12 THEN
        v_fail := v_fail + 1;
        RAISE NOTICE '[selfcheck] 会计年度 % 的开启月份仅 %/12', v_yr, v_months;
    END IF;

    -- 5) period_code 与 年/月 自洽（yyyy-MM）
    SELECT COUNT(*) INTO v_badcode
      FROM fin_accounting_period
     WHERE tenant_id = v_tid AND period_year = v_yr AND deleted_flag = 0
       AND period_code <> to_char(make_date(period_year, period_month, 1), 'YYYY-MM');
    IF v_badcode > 0 THEN
        v_fail := v_fail + 1;
        RAISE NOTICE '[selfcheck] % 条期间的 period_code 与年月不一致', v_badcode;
    END IF;

    IF v_fail = 0 THEN
        RAISE NOTICE 'V11.633.0 自检通过：科目齐全无重复 / 账套唯一 / % 年度 12 期齐全且编码自洽', v_yr;
    ELSE
        RAISE NOTICE 'V11.633.0 自检有 % 项不变量未满足（见上），迁移不中断', v_fail;
    END IF;
END $$;
