package cn.aiedge.accounting.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.finance.cashtransfer.service.impl.CashTransferServiceImpl;
import cn.aiedge.erp.finance.expensedoc.service.impl.ExpenseDocServiceImpl;
import cn.aiedge.erp.finance.otherincome.service.impl.OtherIncomeDocServiceImpl;
import cn.aiedge.erp.finance.service.LedgerBulkContext;
import cn.aiedge.erp.finance.service.LedgerService;
import cn.aiedge.erp.payment.service.integration.PaymentAccountingService;
import cn.aiedge.erp.purchase.service.integration.PurchaseAccountingService;
import cn.aiedge.erp.sale.service.integration.SalesAccountingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 业务单据的**批量补记**：把外链同步进来的、尚未生成凭证的单据，一次性补记成会计凭证。
 *
 * <h3>为什么需要它</h3>
 * <p>外链同步是 Python 引擎用 asyncpg 直连业务表 upsert，<b>不经过 Java 的
 * {@code BusinessAccountingService}</b>；全仓也没有触发器 / 定时任务 / MQ。
 * 所以同步进来的单据本身不会触发记账 —— 凭证链路必须由本入口在同步完成后补跑。</p>
 *
 * <h3>口径</h3>
 * <ul>
 *   <li>只补**已审核/已完成**的单据：销售出库 status=11、销售退货 status=2、
 *       采购入库 status=9、采购退货 status=4、费用单 status=1、其他收入 status=1。</li>
 *   <li><b>凭证日期取单据业务日期</b>，不是补记当天 —— 否则历史业务会全部计进本月。</li>
 *   <li>幂等：按 {@code finance_voucher_item(source_type, source_id)} 判断该单据是否已记账；
 *       已存在即计入 skipped，可安全重复执行。</li>
 *   <li>每张单据独立事务（下游 service 均为 {@code REQUIRES_NEW} 或逐单提交），
 *       一张失败不拖累整批。</li>
 * </ul>
 *
 * <h3>上限闸门</h3>
 * <p>单类型命中超过 {@value #MAX_PER_TYPE} 张时在**取明细之前**直接拒绝，
 * 避免无界扫描把服务拖死（本仓已有同类事故记录）。请缩小区间后分批补。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountingRepostService {

    /** 单类型一次最多补记多少张 —— 超过就要求缩小区间。 */
    public static final int MAX_PER_TYPE = 50_000;

    /** 返回体里最多保留多少条失败详情，避免 5 万条失败把响应撑爆。 */
    private static final int MAX_FAILED_DETAILS = 50;

    private final JdbcTemplate jdbcTemplate;
    private final SalesAccountingService salesAccountingService;
    private final PurchaseAccountingService purchaseAccountingService;
    private final ExpenseDocServiceImpl expenseDocService;
    private final OtherIncomeDocServiceImpl otherIncomeDocService;
    private final PaymentAccountingService paymentAccountingService;
    private final CashTransferServiceImpl cashTransferService;
    private final LedgerService ledgerService;

    /**
     * 按业务日期区间批量补记。
     *
     * @param tenantId 当前租户（从会话取，不接受入参）
     * @param from     业务日期起（含）
     * @param to       业务日期止（含）
     * @param types    逗号分隔的单据类型；null/空 = 全部
     * @param dryRun   true = 只统计，不落库
     */
    public Map<String, Object> repost(Long tenantId, LocalDate from, LocalDate to,
                                      String types, boolean dryRun) {
        if (tenantId == null) {
            throw BusinessException.badRequest("缺少租户上下文");
        }
        if (from == null || to == null) {
            throw BusinessException.badRequest("from / to 必填（业务日期区间），避免全表扫描");
        }
        if (to.isBefore(from)) {
            throw BusinessException.badRequest("to 不能早于 from");
        }
        Set<String> selected = parseTypes(types);
        LocalDateTime start = from.atStartOfDay();
        LocalDateTime end = to.plusDays(1).atStartOfDay();

        Map<String, TypeStat> stats = new LinkedHashMap<>();
        // 批量模式：逐张凭证过账时跳过「科目 × 期间」总账重算，等全部凭证生成完再统一重建。
        // dryRun 只统计、不生成凭证，不进入批量模式。
        if (!dryRun) {
            LedgerBulkContext.begin();
        }
        try {
            if (selected.contains("sale_outbound")) {
                stats.put("sale_outbound", repostSaleOutbound(tenantId, start, end, dryRun));
            }
            if (selected.contains("sale_return")) {
                stats.put("sale_return", repostSaleReturn(tenantId, start, end, dryRun));
            }
            if (selected.contains("purchase_inbound")) {
                stats.put("purchase_inbound", repostPurchaseInbound(tenantId, start, end, dryRun));
            }
            if (selected.contains("purchase_return")) {
                stats.put("purchase_return", repostPurchaseReturn(tenantId, start, end, dryRun));
            }
            if (selected.contains("expense")) {
                stats.put("expense", repostExpense(tenantId, start, end, dryRun));
            }
            if (selected.contains("other_income")) {
                stats.put("other_income", repostOtherIncome(tenantId, start, end, dryRun));
            }
            if (selected.contains("receipt")) {
                stats.put("receipt", repostReceipt(tenantId, start, end, dryRun));
            }
            if (selected.contains("payment")) {
                stats.put("payment", repostPayment(tenantId, start, end, dryRun));
            }
            if (selected.contains("pre_receipt")) {
                stats.put("pre_receipt", repostPreReceipt(tenantId, start, end, dryRun));
            }
            if (selected.contains("pre_payment")) {
                stats.put("pre_payment", repostPrePayment(tenantId, start, end, dryRun));
            }
            if (selected.contains("cash_transfer")) {
                stats.put("cash_transfer", repostCashTransfer(tenantId, start, end, dryRun));
            }
        } finally {
            // 无论处理过程是否抛异常都必须清理，避免线程池复用线程时批量标记泄漏。
            if (!dryRun) {
                LedgerBulkContext.end();
            }
        }

        Map<String, Object> perType = new LinkedHashMap<>();
        long totalMatched = 0;
        long totalPosted = 0;
        long totalSkipped = 0;
        long totalPending = 0;
        long totalFailed = 0;
        for (Map.Entry<String, TypeStat> e : stats.entrySet()) {
            TypeStat s = e.getValue();
            perType.put(e.getKey(), s.toMap());
            totalMatched += s.matched;
            totalPosted += s.posted;
            totalSkipped += s.skipped;
            totalPending += s.pending;
            totalFailed += s.failedCount;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", from.toString());
        result.put("to", to.toString());
        result.put("dryRun", dryRun);
        result.put("perType", perType);
        result.put("totalMatched", totalMatched);
        result.put("totalPosted", totalPosted);
        result.put("totalSkipped", totalSkipped);
        result.put("totalPending", totalPending);
        result.put("totalFailed", totalFailed);
        if (!dryRun) {
            // 全部凭证生成完毕，按 from..to 覆盖的每个会计月（升序）统一重建总账，
            // 保证期初余额按时间顺序正确滚动。
            result.put("ledgerRebuild", rebuildLedger(tenantId, from, to));
        }
        return result;
    }

    /**
     * 按 {@code from..to} 覆盖的每个会计月（升序）重建总账。
     *
     * <p>用于历史补记全部跑完后「按时间顺序」重算所有期间：每个期间的期初来自其之前
     * 所有期间的已过账分录净额，因此必须升序重建。某个月重建失败只记录日志并继续
     * 后续月份，不会回滚或吞掉已经生成的凭证。</p>
     *
     * @return 月份数、重建科目数、各月明细与失败期间
     */
    public Map<String, Object> rebuildLedger(Long tenantId, LocalDate from, LocalDate to) {
        if (tenantId == null) {
            throw BusinessException.badRequest("缺少租户上下文");
        }
        if (from == null || to == null) {
            throw BusinessException.badRequest("from / to 必填（业务日期区间），避免全表扫描");
        }
        if (to.isBefore(from)) {
            throw BusinessException.badRequest("to 不能早于 from");
        }

        List<Map<String, Object>> periods = new ArrayList<>();
        List<Map<String, Object>> failedPeriods = new ArrayList<>();
        int subjectCount = 0;
        int rebuiltMonthCount = 0;

        for (YearMonth ym : monthsBetween(from, to)) {
            int year = ym.getYear();
            int month = ym.getMonthValue();
            try {
                // 只重建有已过账凭证的期间；无分录时科目数为 0，直接跳过。
                int subjects = ledgerService.countPostedSubjects(year, month);
                if (subjects > 0) {
                    ledgerService.rebuildPeriod(year, month);
                    subjectCount += subjects;
                    rebuiltMonthCount++;
                }
                Map<String, Object> period = new LinkedHashMap<>();
                period.put("period", ym.toString());
                period.put("subjectCount", subjects);
                period.put("rebuilt", subjects > 0);
                periods.add(period);
            } catch (Exception e) {
                log.error("[会计补记] 总账重建失败，继续后续期间: tenant={}, year={}, period={}",
                        tenantId, year, month, e);
                Map<String, Object> failed = new LinkedHashMap<>();
                failed.put("period", ym.toString());
                failed.put("error", e.getMessage());
                failedPeriods.add(failed);
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", from.toString());
        result.put("to", to.toString());
        result.put("monthCount", periods.size() + failedPeriods.size());
        result.put("rebuiltMonthCount", rebuiltMonthCount);
        result.put("subjectCount", subjectCount);
        result.put("periods", periods);
        result.put("failedPeriods", failedPeriods);
        log.info("[会计补记] 总账批量重建结束: tenant={}, from={}, to={}, months={}, rebuiltMonths={}, subjects={}, failed={}",
                tenantId, from, to, result.get("monthCount"), rebuiltMonthCount,
                subjectCount, failedPeriods.size());
        return result;
    }

    /** from..to 覆盖的会计月（升序，含首尾）。 */
    private List<YearMonth> monthsBetween(LocalDate from, LocalDate to) {
        List<YearMonth> months = new ArrayList<>();
        YearMonth end = YearMonth.from(to);
        for (YearMonth month = YearMonth.from(from); !month.isAfter(end); month = month.plusMonths(1)) {
            months.add(month);
        }
        return months;
    }

    // ══════════════════════ 各单据类型 ══════════════════════

    /**
     * 销售出库（601）：一张单生成「应收 + 收入 + 成本」一张凭证。
     * 金额 = {@code total_amount}；成本 = Σ 明细 {@code cost_amount}。
     */
    private TypeStat repostSaleOutbound(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT o.id, o.outbound_no, o.customer_id, o.customer_name, o.outbound_date, "
                + "       COALESCE(o.total_amount, 0) AS total_amount, o.org_id, "
                + "       COALESCE(c.cost, 0) AS cost_amount "
                + "FROM erp_sale_outbound o "
                + "LEFT JOIN (SELECT outbound_id, SUM(COALESCE(cost_amount, 0)) AS cost "
                + "           FROM erp_sale_outbound_item WHERE deleted = 0 GROUP BY outbound_id) c "
                + "       ON c.outbound_id = o.id "
                + "WHERE o.tenant_id = ? AND o.deleted = 0 AND o.status = 11 "
                + "  AND o.outbound_date >= ? AND o.outbound_date < ? "
                + "ORDER BY o.id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("sale_outbound", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("outbound_no"));
            if (voucherExists(tenantId, "SALE_SHIPMENT", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            try {
                salesAccountingService.createReceivableOnShipment(
                        id, no,
                        strVal(r.get("customer_id")), strVal(r.get("customer_name")),
                        decimal(r.get("total_amount")), decimal(r.get("cost_amount")),
                        dateVal(r.get("outbound_date")), longVal(r.get("org_id")),
                        dateVal(r.get("outbound_date")));
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /**
     * 销售退货单（602）：收入段冲减 + 成本段转回。
     * 金额口径与单据审批时一致：bill_amount → discount_bill_amount → total_amount。
     */
    private TypeStat repostSaleReturn(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT d.id, d.return_doc_no, d.customer_id, d.customer_name, d.order_date, d.org_id, "
                + "       COALESCE(NULLIF(d.bill_amount, 0), NULLIF(d.discount_bill_amount, 0), d.total_amount, 0) AS amount, "
                + "       COALESCE(c.cost, 0) AS cost_amount "
                + "FROM erp_sale_return_doc d "
                + "LEFT JOIN (SELECT return_doc_id, SUM(COALESCE(ref_cost_amount, 0)) AS cost "
                + "           FROM erp_sale_return_doc_item WHERE deleted = 0 GROUP BY return_doc_id) c "
                + "       ON c.return_doc_id = d.id "
                + "WHERE d.tenant_id = ? AND d.deleted = 0 AND d.status = 2 "
                + "  AND d.order_date >= ? AND d.order_date < ? "
                + "ORDER BY d.id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("sale_return", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("return_doc_no"));
            if (voucherExists(tenantId, "SALE_RETURN_DOC", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            try {
                salesAccountingService.repostSaleReturnDocVoucher(
                        id, no, longVal(r.get("customer_id")), strVal(r.get("customer_name")),
                        decimal(r.get("amount")), decimal(r.get("cost_amount")),
                        longVal(r.get("org_id")), dateVal(r.get("order_date")));
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /**
     * 采购入库（501）：Dr 存货 / Cr 应付账款。
     * 金额 = {@code total_amount_with_tax}，回退 {@code total_amount}。
     */
    private TypeStat repostPurchaseInbound(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT id, inbound_no, supplier_id, supplier_name, inbound_date, "
                + "       COALESCE(total_amount_with_tax, total_amount, 0) AS amount "
                + "FROM erp_purchase_inbound "
                + "WHERE tenant_id = ? AND deleted = 0 AND status = 9 "
                + "  AND inbound_date >= ? AND inbound_date < ? "
                + "ORDER BY id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("purchase_inbound", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("inbound_no"));
            if (voucherExists(tenantId, "PURCHASE_RECEIPT", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            try {
                purchaseAccountingService.createPayableOnReceipt(
                        id, no, strVal(r.get("supplier_id")), strVal(r.get("supplier_name")),
                        decimal(r.get("amount")), dateVal(r.get("inbound_date")),
                        dateVal(r.get("inbound_date")));
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /**
     * 采购退货（502）：Dr 应付账款 / Cr 存货（负数应付 + 红字凭证）。
     * 该方法本身已用业务日期作凭证日期，无需额外参数。
     */
    private TypeStat repostPurchaseReturn(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT id, return_no, supplier_id, supplier_name, return_date, "
                + "       COALESCE(total_amount_with_tax, total_amount, 0) AS amount "
                + "FROM erp_purchase_return "
                + "WHERE tenant_id = ? AND deleted = 0 AND status = 4 "
                + "  AND return_date >= ? AND return_date < ? "
                + "ORDER BY id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("purchase_return", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("return_no"));
            if (voucherExists(tenantId, "PURCHASE_RETURN", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            try {
                purchaseAccountingService.createPayableReversalOnReturn(
                        id, no, strVal(r.get("supplier_id")), strVal(r.get("supplier_name")),
                        decimal(r.get("amount")), dateVal(r.get("return_date")));
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /** 费用单（903）：按明细费用科目 / 付款账户科目生成凭证。 */
    private TypeStat repostExpense(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT id, doc_no FROM erp_expense_doc "
                + "WHERE tenant_id = ? AND deleted = 0 AND status = 1 "
                + "  AND doc_date >= ? AND doc_date < ? "
                + "ORDER BY id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("expense", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("doc_no"));
            if (voucherExists(tenantId, "EXPENSE_DOC", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            try {
                expenseDocService.repostVoucher(id);
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /** 其他收入（904）：营业外收入。 */
    private TypeStat repostOtherIncome(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT id, doc_no FROM fin_other_income_doc "
                + "WHERE tenant_id = ? AND deleted = 0 AND status = 1 "
                + "  AND COALESCE(is_reversed, 0) = 0 "
                + "  AND income_date >= ? AND income_date < ? "
                + "ORDER BY id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("other_income", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("doc_no"));
            if (voucherExists(tenantId, "OTHER_INCOME", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            try {
                otherIncomeDocService.repostVoucher(id);
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /** 收款单（801）：Dr 各收款账户 / Cr 应收账款。 */
    private TypeStat repostReceipt(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT id, receipt_no, customer_id, customer_name, receipt_date, "
                + "       COALESCE(receipt_amount, 0) AS amount, "
                + "       receipt_account1, COALESCE(receipt_amount1, 0) AS a1, "
                + "       receipt_account2, COALESCE(receipt_amount2, 0) AS a2, "
                + "       receipt_account3, COALESCE(receipt_amount3, 0) AS a3, "
                + "       receipt_account4, COALESCE(receipt_amount4, 0) AS a4 "
                + "FROM erp_receipt "
                + "WHERE tenant_id = ? AND deleted = 0 AND status = 6 "
                + "  AND receipt_date >= ? AND receipt_date < ? ORDER BY id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("receipt", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("receipt_no"));
            if (voucherExists(tenantId, "RECEIPT", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            BigDecimal amount = decimal(r.get("amount"));
            if (amount.signum() <= 0) {
                stat.fail(no, "收款金额为 0，无法记账");
                continue;
            }
            try {
                paymentAccountingService.repostReceiptVoucher(
                        id, no, strVal(r.get("customer_id")), strVal(r.get("customer_name")),
                        amount, dateVal(r.get("receipt_date")), accountLines(r, "receipt_account", "a"));
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /** 付款单（802）：Dr 应付账款 / Cr 各付款账户。 */
    private TypeStat repostPayment(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT id, payment_no, supplier_id, supplier_name, payment_date, "
                + "       COALESCE(payment_amount, 0) AS amount, "
                + "       payment_account1, COALESCE(payment_amount1, 0) AS a1, "
                + "       payment_account2, COALESCE(payment_amount2, 0) AS a2, "
                + "       payment_account3, COALESCE(payment_amount3, 0) AS a3, "
                + "       payment_account4, COALESCE(payment_amount4, 0) AS a4 "
                + "FROM erp_payment "
                + "WHERE tenant_id = ? AND deleted = 0 AND status = 2 "
                + "  AND payment_date >= ? AND payment_date < ? ORDER BY id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("payment", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("payment_no"));
            if (voucherExists(tenantId, "PAYMENT", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            BigDecimal amount = decimal(r.get("amount"));
            if (amount.signum() <= 0) {
                stat.fail(no, "付款金额为 0，无法记账");
                continue;
            }
            try {
                paymentAccountingService.repostPaymentVoucher(
                        id, no, strVal(r.get("supplier_id")), strVal(r.get("supplier_name")),
                        amount, dateVal(r.get("payment_date")), accountLines(r, "payment_account", "a"));
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /** 预收款单（807）：Dr 收款账户 / Cr 预收账款。 */
    private TypeStat repostPreReceipt(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        // 金额兜底：同步进来的预收单表头金额可能为 0（源端只给了 total_amount 或只落在明细行），
        // 依次回退到 amount / total_amount / 明细合计，避免把有金额的单据误判成 0。
        String sql = "SELECT p.id, p.pre_receipt_no, p.customer_id, p.customer_name, p.receipt_date, p.bank_account, "
                + "       COALESCE(NULLIF(COALESCE(p.pre_receipt_amount, 0), 0), "
                + "                NULLIF(COALESCE(p.amount, 0), 0), "
                + "                NULLIF(COALESCE(p.total_amount, 0), 0), "
                + "                (SELECT COALESCE(SUM(i.amount), 0) FROM erp_pre_receipt_item i "
                + "                  WHERE i.pre_receipt_id = p.id AND i.deleted = 0), 0) AS amount "
                + "FROM erp_pre_receipt p "
                + "WHERE p.tenant_id = ? AND p.deleted = 0 AND p.status = 'confirmed' "
                + "  AND p.receipt_date >= ? AND p.receipt_date < ? ORDER BY p.id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("pre_receipt", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("pre_receipt_no"));
            if (voucherExists(tenantId, "PRE_RECEIPT", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            BigDecimal amount = decimal(r.get("amount"));
            // 负数红字（退款/冲预收）和零净额的多账户互转也要记账：
            // 前者按反向分录，后者按明细行的正负拆借贷。只有「净额为 0 且明细无金额」才跳过。
            List<PaymentAccountingService.AccountLine> lines = detailAccountLines(
                    "erp_pre_receipt_item", "pre_receipt_id", id);
            if (lines.isEmpty()) {
                lines = singleAccount(r, "bank_account", amount);
            }
            boolean hasDetailAmount = lines.stream()
                    .anyMatch(l -> l.amount() != null && l.amount().signum() != 0);
            if (amount.signum() == 0 && !hasDetailAmount) {
                stat.fail(no, "预收金额为 0，无法记账");
                continue;
            }
            try {
                paymentAccountingService.repostPreReceiptVoucher(
                        id, no, strVal(r.get("customer_id")), strVal(r.get("customer_name")),
                        amount, dateVal(r.get("receipt_date")), lines);
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /** 预付款单（808）：Dr 预付账款 / Cr 付款账户。 */
    private TypeStat repostPrePayment(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        // 金额兜底：预付款单表头金额常为 0，源端金额只落在明细行，回退到明细合计。
        String sql = "SELECT p.id, p.pre_payment_no, p.supplier_id, p.supplier_name, p.payment_date, p.bank_account, "
                + "       COALESCE(NULLIF(COALESCE(p.pre_payment_amount, 0), 0), "
                + "                NULLIF(COALESCE(p.amount, 0), 0), "
                + "                (SELECT COALESCE(SUM(i.amount), 0) FROM erp_pre_payment_item i "
                + "                  WHERE i.pre_payment_id = p.id AND i.deleted = 0), 0) AS amount "
                + "FROM erp_pre_payment p "
                + "WHERE p.tenant_id = ? AND p.deleted = 0 AND p.status = 'confirmed' "
                + "  AND p.payment_date >= ? AND p.payment_date < ? ORDER BY p.id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("pre_payment", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("pre_payment_no"));
            if (voucherExists(tenantId, "PRE_PAYMENT", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            BigDecimal amount = decimal(r.get("amount"));
            // 同预收款：负数红字按反向分录，零净额多账户互转按明细正负拆借贷。
            List<PaymentAccountingService.AccountLine> lines = detailAccountLines(
                    "erp_pre_payment_item", "pre_payment_id", id);
            if (lines.isEmpty()) {
                lines = singleAccount(r, "bank_account", amount);
            }
            boolean hasDetailAmount = lines.stream()
                    .anyMatch(l -> l.amount() != null && l.amount().signum() != 0);
            if (amount.signum() == 0 && !hasDetailAmount) {
                stat.fail(no, "预付金额为 0，无法记账");
                continue;
            }
            try {
                paymentAccountingService.repostPrePaymentVoucher(
                        id, no, strVal(r.get("supplier_id")), strVal(r.get("supplier_name")),
                        amount, dateVal(r.get("payment_date")), lines);
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    /** 提存转账（901）：Dr 各转入账户 + 手续费 / Cr 转出账户。 */
    private TypeStat repostCashTransfer(Long tenantId, LocalDateTime start, LocalDateTime end, boolean dryRun) {
        String sql = "SELECT id, doc_no FROM erp_cash_transfer "
                + "WHERE tenant_id = ? AND deleted = 0 AND status = 1 "
                + "  AND doc_date >= ? AND doc_date < ? ORDER BY id";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId, start, end);
        TypeStat stat = statFor("cash_transfer", rows.size());
        for (Map<String, Object> r : rows) {
            Long id = longVal(r.get("id"));
            String no = strVal(r.get("doc_no"));
            if (voucherExists(tenantId, "CASH_TRANSFER", id, no)) {
                stat.skipped++;
                continue;
            }
            if (dryRun) {
                stat.pending++;
                continue;
            }
            try {
                cashTransferService.repostVoucher(id);
                stat.posted++;
            } catch (Exception e) {
                stat.fail(no, e.getMessage());
            }
        }
        return stat;
    }

    private List<PaymentAccountingService.AccountLine> accountLines(Map<String, Object> row,
                                                                   String accountPrefix, String amountPrefix) {
        List<PaymentAccountingService.AccountLine> lines = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            String name = strVal(row.get(accountPrefix + i));
            BigDecimal amount = decimal(row.get(amountPrefix + i));
            // 负数行是源系统的账户冲减/退款拆分，不能丢弃：丢掉会把 101 + (-10) 记成 101，
            // 造成账户明细合计超过单据金额（2026-10 SKD-20261013-007 实报）。
            if (name != null && !name.isBlank() && amount.signum() != 0) {
                lines.add(new PaymentAccountingService.AccountLine(name, amount));
            }
        }
        return lines;
    }

    private List<PaymentAccountingService.AccountLine> singleAccount(Map<String, Object> row,
                                                                     String accountColumn, BigDecimal amount) {
        String name = strVal(row.get(accountColumn));
        return name == null || name.isBlank()
                ? List.of()
                : List.of(new PaymentAccountingService.AccountLine(name, amount));
    }

    /**
     * 读取预收/预付明细的账户行。
     *
     * <p>表头 {@code bank_account} 在同步数据里大量为空（预付款 3017 张全为空），
     * 真正可靠的账户与金额在明细行（{@code account_no / account_name / amount}）。
     * 明细金额带符号：正数表示资金流入/流出，负数表示退款或账户间冲减。</p>
     */
    private List<PaymentAccountingService.AccountLine> detailAccountLines(String table, String foreignKey, Long docId) {
        List<PaymentAccountingService.AccountLine> lines = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT account_no, account_name, amount FROM " + table
                        + " WHERE " + foreignKey + " = ? AND deleted = 0 ORDER BY line_no", docId)) {
            String code = strVal(r.get("account_no"));
            String name = strVal(r.get("account_name"));
            BigDecimal amount = decimal(r.get("amount"));
            if ((code != null && !code.isBlank()) || (name != null && !name.isBlank())) {
                lines.add(new PaymentAccountingService.AccountLine(name, code, amount));
            }
        }
        return lines;
    }

    // ══════════════════════ 工具 ══════════════════════

    /**
     * 该业务单据是否已生成过凭证（有任一分录行即视为已记）。
     *
     * <p>判据同时看 {@code source_id} 与 {@code source_no}：外链同步重新 upsert 同一单号时
     * 会生成新的主键，只按主键判幂等会重复补记（2026-10 实测 85 张同号新 ID 单据）。</p>
     */
    private boolean voucherExists(Long tenantId, String sourceType, Long sourceId, String sourceNo) {
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM finance_voucher_item "
                        + "WHERE tenant_id = ? AND source_type = ? "
                        + "AND (source_id = ? OR (? IS NOT NULL AND source_no = ?)))",
                Boolean.class, tenantId, sourceType, sourceId, sourceNo, sourceNo);
        return Boolean.TRUE.equals(exists);
    }

    private TypeStat statFor(String type, int matched) {
        if (matched > MAX_PER_TYPE) {
            throw BusinessException.badRequest(
                    "命中单据过多：" + type + " 共 " + matched + " 张（上限 " + MAX_PER_TYPE
                            + "），请先缩小日期区间分批补记");
        }
        return new TypeStat(matched);
    }

    private Set<String> parseTypes(String types) {
        Set<String> all = new LinkedHashSet<>(List.of(
                "sale_outbound", "sale_return", "purchase_inbound",
                "purchase_return", "expense", "other_income",
                "receipt", "payment", "pre_receipt", "pre_payment", "cash_transfer"));
        if (types == null || types.isBlank()) {
            return all;
        }
        Set<String> selected = new LinkedHashSet<>();
        for (String t : types.split(",")) {
            String s = t.trim();
            if (all.contains(s)) {
                selected.add(s);
            } else if (!s.isEmpty()) {
                throw BusinessException.badRequest("不支持的单据类型：" + s
                        + "（可选 " + String.join(" / ", all) + "）");
            }
        }
        return selected.isEmpty() ? all : selected;
    }

    private static Long longVal(Object v) {
        return v == null ? null : ((Number) v).longValue();
    }

    private static String strVal(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static BigDecimal decimal(Object v) {
        if (v == null) {
            return BigDecimal.ZERO;
        }
        if (v instanceof BigDecimal bd) {
            return bd;
        }
        return new BigDecimal(String.valueOf(v));
    }

    private static LocalDate dateVal(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof LocalDate ld) {
            return ld;
        }
        if (v instanceof java.sql.Date sd) {
            return sd.toLocalDate();
        }
        if (v instanceof LocalDateTime ldt) {
            return ldt.toLocalDate();
        }
        if (v instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().toLocalDate();
        }
        String s = String.valueOf(v);
        return LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
    }

    /** 单个类型的补记统计。 */
    public static class TypeStat {
        public final long matched;
        public long posted;
        public long skipped;
        public long pending;
        public final List<Map<String, String>> failed = new ArrayList<>();
        private long failedCount;

        TypeStat(long matched) {
            this.matched = matched;
        }

        void fail(String no, String reason) {
            failedCount++;
            if (failed.size() < MAX_FAILED_DETAILS) {
                Map<String, String> item = new LinkedHashMap<>();
                item.put("no", no == null ? "" : no);
                item.put("reason", reason == null ? "" : reason);
                failed.add(item);
            }
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("matched", matched);
            m.put("posted", posted);
            m.put("skipped", skipped);
            m.put("pending", pending);
            m.put("failedCount", failedCount);
            m.put("failed", failed);
            return m;
        }
    }
}
