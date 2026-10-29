package cn.aiedge.erp.finance.service.impl;

import cn.aiedge.erp.finance.dto.BalanceSheetQuery;
import cn.aiedge.erp.finance.dto.BalanceSheetReportDTO;
import cn.aiedge.erp.finance.dto.BalanceSheetRowDTO;
import cn.aiedge.erp.finance.dto.IncomeStatementQuery;
import cn.aiedge.erp.finance.dto.IncomeStatementReportDTO;
import cn.aiedge.erp.finance.dto.IncomeStatementRowDTO;
import cn.aiedge.erp.finance.mapper.AccountSubjectMapper;
import cn.aiedge.erp.finance.mapper.LedgerEntryMapper;
import cn.aiedge.erp.finance.model.entity.AccountSubject;
import cn.aiedge.erp.finance.model.entity.LedgerEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 财务报表对外链同步科目树的兼容口径。
 *
 * <p>外链租户的科目与种子租户不同：单字符大类节点（1/2/4/6，level=1）之下才是业务一级科目
 * （6001/6401 等，level=2）；direction 采用源系统 0=贷、1=借；6401 等的 subject_type 仍为 5。
 * 本测试用真实金额钉死折算后利润表与资产负债表不再归零，同时确认无大类节点的种子租户口径不变。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FinancialReportServiceImplTest {

    @Mock
    private LedgerEntryMapper ledgerEntryMapper;
    @Mock
    private AccountSubjectMapper accountSubjectMapper;

    private FinancialReportServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new FinancialReportServiceImpl(ledgerEntryMapper, accountSubjectMapper);
    }

    @Test
    @DisplayName("外链科目树：层级1应圈到level=2的一级业务科目，且0=贷/1=借双口径生效")
    void shouldGenerateIncomeStatementForExternallySyncedSubjects() {
        List<AccountSubject> subjects = new ArrayList<>();
        subjects.add(subject(1L, "6", "损益类", null, 1, 5, null));
        subjects.add(subject(2L, "6001", "主营业务收入", 1L, 2, 5, 0));
        subjects.add(subject(3L, "6301", "营业外收入", 1L, 2, 5, 0));
        subjects.add(subject(4L, "6401", "主营业务成本", 1L, 2, 5, 1));
        subjects.add(subject(5L, "6602", "管理费用", 1L, 2, 5, 1));

        List<LedgerEntry> entries = new ArrayList<>();
        entries.add(entry(2L, 10, "0", "522239.96"));
        entries.add(entry(3L, 10, "0", "32"));
        entries.add(entry(4L, 10, "416598.84", "0"));
        entries.add(entry(5L, 10, "56036.34", "0"));

        when(accountSubjectMapper.selectList(null)).thenReturn(subjects);
        when(ledgerEntryMapper.findByFiscalYear(2026)).thenReturn(entries);

        IncomeStatementQuery query = new IncomeStatementQuery();
        query.setFiscalYear(2026);
        query.setFiscalPeriod(10);
        query.setSubjectLevel(1);
        query.setShowZero(Boolean.TRUE);

        IncomeStatementReportDTO report = service.generateIncomeStatementReport(query);

        assertMoney("522239.96", report.getRevenueTotal());
        assertMoney("0", report.getOtherIncomeTotal());
        assertMoney("32", report.getNonOperatingIncomeTotal());
        assertMoney("416598.84", report.getCostTotal());
        assertMoney("56036.34", report.getExpenseTotal());
        // 现有报表口径：6301 营业外收入在营业利润之后计入，故营业利润为 49,604.78
        assertMoney("49604.78", report.getOperatingProfit());
        // 收入合计 522,271.96 - 支出合计 472,635.18 = 利润总额 49,636.78
        assertMoney("49636.78", report.getTotalProfit());
        assertMoney("49636.78", report.getNetProfit());

        // 大类节点不产生明细行；6001 在层级1下必须可见
        assertFalse(report.getRows().stream().anyMatch(r -> "6".equals(r.getItemCode())),
                "单字符大类节点不应作为报表行出现");
        // 6001 作为「一、营业收入」汇总行的取数科目（subjectCode），不单列明细行
        assertNotNull(findRowBySubjectCode(report.getRows(), "6001"), "层级1应圈到 6001");
        assertNotNull(findRow(report.getRows(), "6401"), "6401 应按成本列示");
        assertNotNull(findRow(report.getRows(), "6602"), "6602 应列为费用");
    }

    @Test
    @DisplayName("种子科目树：无大类节点时层级过滤保持原口径")
    void shouldKeepSeedSubjectHierarchyBehavior() {
        List<AccountSubject> subjects = new ArrayList<>();
        subjects.add(subject(11L, "6001", "主营业务收入", null, 1, 5, 2));
        subjects.add(subject(12L, "6401", "主营业务成本", null, 1, 4, 1));

        List<LedgerEntry> entries = new ArrayList<>();
        entries.add(entry(11L, 10, "0", "100"));
        entries.add(entry(12L, 10, "40", "0"));

        when(accountSubjectMapper.selectList(null)).thenReturn(subjects);
        when(ledgerEntryMapper.findByFiscalYear(2026)).thenReturn(entries);

        IncomeStatementQuery query = new IncomeStatementQuery();
        query.setFiscalYear(2026);
        query.setFiscalPeriod(10);
        query.setSubjectLevel(1);

        IncomeStatementReportDTO report = service.generateIncomeStatementReport(query);

        assertMoney("100", report.getRevenueTotal());
        assertMoney("40", report.getCostTotal());
        assertMoney("60", report.getOperatingProfit());
    }

    @Test
    @DisplayName("外链科目树：资产负债表层级1应恢复资产侧金额且不重复计入大类节点")
    void shouldGenerateBalanceSheetForExternallySyncedSubjects() {
        List<AccountSubject> subjects = new ArrayList<>();
        subjects.add(subject(1L, "1", "资产类", null, 1, 1, 1));
        subjects.add(subject(2L, "1001", "现金库存", 1L, 2, 1, 1));
        // 明细挂在 level=3：level=1 的资产负债表也必须把它汇总进 1001
        subjects.add(subject(7L, "100101", "现金", 2L, 3, 1, 1));
        subjects.add(subject(3L, "2", "负债类", null, 1, 2, 0));
        subjects.add(subject(4L, "2202", "应付账款", 3L, 2, 2, 0));
        subjects.add(subject(5L, "4", "所有者权益类", null, 1, 3, 0));
        subjects.add(subject(6L, "4103", "本年利润", 5L, 2, 3, 0));

        List<LedgerEntry> entries = new ArrayList<>();
        entries.add(openingEntry(7L, 1, "100000", "0"));
        entries.add(openingEntry(4L, 1, "0", "40000"));
        entries.add(openingEntry(6L, 1, "0", "60000"));

        when(accountSubjectMapper.selectList(null)).thenReturn(subjects);
        when(ledgerEntryMapper.findByFiscalYear(2026)).thenReturn(entries);

        BalanceSheetQuery query = new BalanceSheetQuery();
        query.setFiscalYear(2026);
        query.setFiscalPeriod(1);
        query.setSubjectLevel(1);
        query.setShowZero(Boolean.TRUE);

        BalanceSheetReportDTO report = service.generateBalanceSheetReport(query);

        assertMoney("100000", report.getAssetEndTotal());
        assertMoney("40000", report.getLiabilityEndTotal());
        assertMoney("60000", report.getEquityEndTotal());
        assertMoney("0", report.getDifference());
        assertTrue(report.getBalanced(), "资产应等于负债+权益");

        BalanceSheetRowDTO cashRow = report.getRows().stream()
                .filter(r -> "现金库存".equals(r.getAssetItemName()))
                .findFirst().orElse(null);
        assertNotNull(cashRow, "层级1下资产侧应匹配到 1001 现金库存");
        assertMoney("100000", cashRow.getAssetEndBalance());
    }

    private AccountSubject subject(Long id, String code, String name, Long parentId,
                                   Integer level, Integer type, Integer direction) {
        AccountSubject s = new AccountSubject();
        s.setId(id);
        s.setSubjectCode(code);
        s.setSubjectName(name);
        s.setParentId(parentId);
        s.setLevel(level);
        s.setSubjectType(type);
        s.setDirection(direction);
        s.setIsEnabled(Boolean.TRUE);
        s.setDeletedFlag(0);
        return s;
    }

    /** 本期发生额条目：debit/credit 为 null 时按 0 处理 */
    private LedgerEntry entry(Long subjectId, int period, String debit, String credit) {
        LedgerEntry e = new LedgerEntry();
        e.setSubjectId(subjectId);
        e.setFiscalPeriod(period);
        e.setPeriodDebit(new BigDecimal(debit));
        e.setPeriodCredit(new BigDecimal(credit));
        return e;
    }

    /** 期初余额条目（第 1 期期初决定年初/期末起点） */
    private LedgerEntry openingEntry(Long subjectId, int period, String openingDebit, String openingCredit) {
        LedgerEntry e = new LedgerEntry();
        e.setSubjectId(subjectId);
        e.setFiscalPeriod(period);
        e.setOpeningDebit(new BigDecimal(openingDebit));
        e.setOpeningCredit(new BigDecimal(openingCredit));
        e.setPeriodDebit(BigDecimal.ZERO);
        e.setPeriodCredit(BigDecimal.ZERO);
        return e;
    }

    private IncomeStatementRowDTO findRow(List<IncomeStatementRowDTO> rows, String itemCode) {
        return rows.stream()
                .filter(r -> itemCode.equals(r.getItemCode()))
                .findFirst().orElse(null);
    }

    private IncomeStatementRowDTO findRowBySubjectCode(List<IncomeStatementRowDTO> rows, String subjectCode) {
        return rows.stream()
                .filter(r -> subjectCode.equals(r.getSubjectCode()))
                .findFirst().orElse(null);
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertNotNull(actual, "金额不应为 null");
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "期望 " + expected + "，实际 " + actual);
    }
}
