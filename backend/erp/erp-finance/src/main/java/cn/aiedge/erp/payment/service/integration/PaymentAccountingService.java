package cn.aiedge.erp.payment.service.integration;

import cn.aiedge.erp.finance.dto.BusinessAccountingRequest;
import cn.aiedge.erp.finance.dto.VoucherDTO;
import cn.aiedge.erp.finance.mapper.AccountSubjectMapper;
import cn.aiedge.erp.finance.model.entity.AccountSubject;
import cn.aiedge.erp.finance.service.BusinessAccountingService;
import cn.aiedge.erp.finance.service.PayableService;
import cn.aiedge.erp.finance.service.ReceivableService;
import cn.aiedge.erp.finance.subjectmap.AccountingSubjectRole;
import cn.aiedge.erp.finance.subjectmap.service.AccountingSubjectMapService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW;

/**
 * 收付款模块记账集成服务
 * 直接调用财务模块的 {@link BusinessAccountingService} 创建收付款凭证，
 * 并调用 ReceivableService/PayableService 核销应收/应付
 *
 * 事务语义：凭证创建（网关方法已声明 REQUIRES_NEW）与核销（此处 TransactionTemplate
 * REQUIRES_NEW）均在独立事务中提交，失败只回滚自身，不污染调用方的
 * catch-and-continue 主流程事务，与原 HTTP 内调时代语义一致。
 */
@Slf4j
@Service
public class PaymentAccountingService {

    private final BusinessAccountingService businessAccountingService;
    private final ReceivableService receivableService;
    private final PayableService payableService;
    /** 记账角色 → 会计科目码的解析（租户可在「记账科目设置」里改），见 {@link AccountingSubjectRole} */
    private final AccountingSubjectMapService subjectMapService;
    /** 资金账户名 → 会计科目（按科目名称精确匹配，找不到回退 1002）。 */
    private final AccountSubjectMapper accountSubjectMapper;
    private final TransactionTemplate writeOffTxTemplate;

    public PaymentAccountingService(BusinessAccountingService businessAccountingService,
                                    ReceivableService receivableService,
                                    PayableService payableService,
                                    AccountingSubjectMapService subjectMapService,
                                    AccountSubjectMapper accountSubjectMapper,
                                    PlatformTransactionManager transactionManager) {
        this.businessAccountingService = businessAccountingService;
        this.receivableService = receivableService;
        this.payableService = payableService;
        this.subjectMapService = subjectMapService;
        this.accountSubjectMapper = accountSubjectMapper;
        this.writeOffTxTemplate = new TransactionTemplate(transactionManager);
        this.writeOffTxTemplate.setPropagationBehavior(PROPAGATION_REQUIRES_NEW);
    }

    // ══════════════════════ 批量补记（按业务日期 + 资金账户拆分） ══════════════════════

    /**
     * 一条「资金账户 + 金额」拆分项。
     *
     * <p>{@code subjectCode} 优先使用单据明细里的科目编码（预收/预付明细的 account_no）；
     * 为空时回退按 {@code accountName} 匹配科目。金额带符号：正数表示正常方向，
     * 负数表示源系统的退款/红字冲减。</p>
     */
    public record AccountLine(String accountName, String subjectCode, BigDecimal amount) {
        public AccountLine(String accountName, BigDecimal amount) {
            this(accountName, null, amount);
        }
    }

    /**
     * 补记收款单（801）：Dr 各收款账户 / Cr 应收账款。
     *
     * <p>凭证日期取单据业务日期。账户名按科目名称匹配（如「农业银行一」→ 100201）；
     * 匹配不到或单据未带账户明细时，差额记入默认 1002 银行存款，保证借贷平衡。</p>
     */
    public VoucherDTO repostReceiptVoucher(Long receiptId, String receiptNo, String customerId,
                                           String customerName, BigDecimal amount, LocalDate voucherDate,
                                           List<AccountLine> accounts) {
        // 净额以账户明细为准：明细里可能同时有正数和负数（账户冲减/退款），
        // 只按正数相加会把 101 + (-10) 记成 101，导致超出单据金额。
        BigDecimal net = netOf(accounts, amount);
        BusinessAccountingRequest req = buildRequest("RECEIPT", receiptId, receiptNo,
                "收款 - " + receiptNo, net.abs(), voucherDate);
        req.setCustomerId(customerId);
        req.setCustomerName(customerName);

        List<BusinessAccountingRequest.AccountingRequestItem> items = new ArrayList<>();
        BigDecimal allocated = addSignedAccountLines(items, accounts, true);
        addBankFallback(items, net.subtract(allocated));
        // 净额为正：贷应收账款；净额为负（退款）：借应收账款
        addCounterLine(items, "收回账款",
                subjectMapService.codeOf(AccountingSubjectRole.ACCOUNTS_RECEIVABLE),
                net, customerName, false);
        req.setItems(items);
        return businessAccountingService.createVoucherFromBusiness(req);
    }

    /**
     * 补记付款单（802）：Dr 应付账款 / Cr 各付款账户。
     */
    public VoucherDTO repostPaymentVoucher(Long paymentId, String paymentNo, String supplierId,
                                           String supplierName, BigDecimal amount, LocalDate voucherDate,
                                           List<AccountLine> accounts) {
        BigDecimal net = netOf(accounts, amount);
        BusinessAccountingRequest req = buildRequest("PAYMENT", paymentId, paymentNo,
                "付款 - " + paymentNo, net.abs(), voucherDate);
        req.setSupplierId(supplierId);
        req.setSupplierName(supplierName);

        List<BusinessAccountingRequest.AccountingRequestItem> items = new ArrayList<>();
        // 付款：账户正数记贷方（资金流出），负数记借方（资金退回）
        BigDecimal allocated = addSignedAccountLines(items, accounts, false);
        addBankFallback(items, net.subtract(allocated));
        // 净额为正：借应付账款；净额为负（退回）：贷应付账款
        addCounterLine(items, "支付应付账款",
                subjectMapService.codeOf(AccountingSubjectRole.ACCOUNTS_PAYABLE),
                net, supplierName, true);
        req.setItems(items);
        return businessAccountingService.createVoucherFromBusiness(req);
    }

    /**
     * 补记预收款单（807）：Dr 各收款账户 / Cr 预收账款（2203）。
     */
    public VoucherDTO repostPreReceiptVoucher(Long receiptId, String receiptNo, String customerId,
                                              String customerName, BigDecimal amount, LocalDate voucherDate,
                                              List<AccountLine> accounts) {
        // 预收红字（退款/冲预收）与零净额多账户互转都由账户行符号表达：
        // 净额 > 0 → Dr 账户 / Cr 预收；净额 < 0 → Dr 预收 / Cr 账户；净额 = 0 → 仅账户间互转。
        BigDecimal net = netOf(accounts, amount);
        BusinessAccountingRequest req = buildRequest("PRE_RECEIPT", receiptId, receiptNo,
                "预收款 - " + receiptNo, net.abs(), voucherDate);
        req.setCustomerId(customerId);
        req.setCustomerName(customerName);

        List<BusinessAccountingRequest.AccountingRequestItem> items = new ArrayList<>();
        BigDecimal allocated = addSignedAccountLines(items, accounts, true);
        addBankFallback(items, net.subtract(allocated));
        addCounterLine(items, "预收账款",
                subjectMapService.codeOf(AccountingSubjectRole.ADVANCE_RECEIPT),
                net, customerName, false);
        req.setItems(items);
        return businessAccountingService.createVoucherFromBusiness(req);
    }

    /**
     * 补记预付款单（808）：Dr 预付账款（1123） / Cr 各付款账户。
     */
    public VoucherDTO repostPrePaymentVoucher(Long paymentId, String paymentNo, String supplierId,
                                              String supplierName, BigDecimal amount, LocalDate voucherDate,
                                              List<AccountLine> accounts) {
        // 预付红字（供应商退款）与零净额多账户互转同样由账户行符号表达。
        BigDecimal net = netOf(accounts, amount);
        BusinessAccountingRequest req = buildRequest("PRE_PAYMENT", paymentId, paymentNo,
                "预付款 - " + paymentNo, net.abs(), voucherDate);
        req.setSupplierId(supplierId);
        req.setSupplierName(supplierName);

        List<BusinessAccountingRequest.AccountingRequestItem> items = new ArrayList<>();
        // 预付：账户正数记贷方（资金流出），负数记借方（资金退回）
        BigDecimal allocated = addSignedAccountLines(items, accounts, false);
        addBankFallback(items, net.subtract(allocated));
        // 净额为正：借预付账款；净额为负（退回）：贷预付账款
        addCounterLine(items, "预付账款",
                subjectMapService.codeOf(AccountingSubjectRole.PREPAYMENT),
                net, supplierName, true);
        req.setItems(items);
        return businessAccountingService.createVoucherFromBusiness(req);
    }

    private BusinessAccountingRequest buildRequest(String sourceType, Long sourceId, String sourceNo,
                                                   String summary, BigDecimal amount, LocalDate voucherDate) {
        BusinessAccountingRequest req = new BusinessAccountingRequest();
        req.setSourceType(sourceType);
        req.setSourceId(sourceId);
        req.setSourceNo(sourceNo);
        req.setAmount(amount);
        req.setSummary(summary);
        // 补记历史单据必须用业务日期，不能用今天
        req.setVoucherDate(voucherDate != null ? voucherDate : LocalDate.now());
        return req;
    }

    /** 账户明细净额；没有明细时回退到单据表头金额。 */
    private BigDecimal netOf(List<AccountLine> accounts, BigDecimal fallback) {
        if (accounts == null || accounts.isEmpty()) {
            return nvl(fallback);
        }
        return accounts.stream()
                .map(line -> nvl(line.amount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 账户行按符号拆借贷，返回账户行净额。
     *
     * <p>{@code positiveOnDebit=true}：正数记借方（收款/预收的资金流入），负数记贷方（退款）；
     * {@code false}：正数记贷方（付款/预付的资金流出），负数记借方（退回）。</p>
     */
    private BigDecimal addSignedAccountLines(List<BusinessAccountingRequest.AccountingRequestItem> items,
                                             List<AccountLine> accounts, boolean positiveOnDebit) {
        if (accounts == null || accounts.isEmpty()) {
            return BigDecimal.ZERO;
        }
        // 同一账户可能拆成多行（如 101 与 -10 冲减），先按科目净额合并，凭证更干净。
        Map<String, BigDecimal> netBySubject = new LinkedHashMap<>();
        Map<String, String> nameBySubject = new LinkedHashMap<>();
        for (AccountLine line : accounts) {
            BigDecimal amt = nvl(line.amount());
            if (amt.signum() == 0) {
                continue;
            }
            String name = line.accountName() != null && !line.accountName().isBlank()
                    ? line.accountName() : "资金账户";
            String subjectCode = resolveAccountSubject(line);
            netBySubject.merge(subjectCode, amt, BigDecimal::add);
            nameBySubject.putIfAbsent(subjectCode, name);
        }
        BigDecimal net = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> e : netBySubject.entrySet()) {
            BigDecimal amt = e.getValue();
            if (amt.signum() == 0) {
                continue;
            }
            String subjectCode = e.getKey();
            String name = nameBySubject.get(subjectCode);
            if (amt.signum() > 0) {
                items.add(positiveOnDebit
                        ? entry(name, subjectCode, amt, BigDecimal.ZERO, null)
                        : entry(name, subjectCode, BigDecimal.ZERO, amt, null));
            } else {
                BigDecimal abs = amt.negate();
                items.add(positiveOnDebit
                        ? entry(name, subjectCode, BigDecimal.ZERO, abs, null)
                        : entry(name, subjectCode, abs, BigDecimal.ZERO, null));
            }
            net = net.add(amt);
        }
        return net;
    }

    /** 明细缺失或与表头净额有差额时，用默认银行存款科目补平。 */
    private void addBankFallback(List<BusinessAccountingRequest.AccountingRequestItem> items, BigDecimal diff) {
        if (diff.signum() > 0) {
            items.add(entry("银行存款", subjectMapService.codeOf(AccountingSubjectRole.BANK_DEPOSIT),
                    diff, BigDecimal.ZERO, null));
        } else if (diff.signum() < 0) {
            items.add(entry("银行存款", subjectMapService.codeOf(AccountingSubjectRole.BANK_DEPOSIT),
                    BigDecimal.ZERO, diff.negate(), null));
        }
    }

    /**
     * 往来/预收预付对侧科目：净额为正按 {@code debitWhenPositive} 决定借或贷；
     * 净额为负则反向。净额为 0 时不生成对侧分录（纯账户互转）。
     */
    private void addCounterLine(List<BusinessAccountingRequest.AccountingRequestItem> items,
                                String summary, String subjectCode, BigDecimal net,
                                String auxUnit, boolean debitWhenPositive) {
        if (net.signum() == 0) {
            return;
        }
        BigDecimal abs = net.abs();
        boolean debit = (net.signum() > 0) == debitWhenPositive;
        items.add(debit
                ? entry(summary, subjectCode, abs, BigDecimal.ZERO, auxUnit)
                : entry(summary, subjectCode, BigDecimal.ZERO, abs, auxUnit));
    }

    /** 资金账户科目：优先使用明细自带的科目编码，其次按账户名匹配。 */
    private String resolveAccountSubject(AccountLine line) {
        if (line.subjectCode() != null && !line.subjectCode().isBlank()) {
            return line.subjectCode();
        }
        return resolveAccountSubject(line.accountName());
    }

    private static BigDecimal nvl(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    /** 账户名 → 科目代码：按科目名称精确匹配；匹配不到回退默认银行存款科目。 */
    private String resolveAccountSubject(String accountName) {
        if (accountName != null && !accountName.isBlank()) {
            List<AccountSubject> subjects = accountSubjectMapper.selectList(
                    new LambdaQueryWrapper<AccountSubject>()
                            .eq(AccountSubject::getSubjectName, accountName.trim())
                            .eq(AccountSubject::getDeletedFlag, 0)
                            .last("LIMIT 1"));
            if (!subjects.isEmpty()) {
                log.debug("资金账户 {} → 科目 {}", accountName, subjects.get(0).getSubjectCode());
                return subjects.get(0).getSubjectCode();
            }
            log.warn("资金账户「{}」没有同名会计科目，回退默认银行存款科目", accountName);
        }
        return subjectMapService.codeOf(AccountingSubjectRole.BANK_DEPOSIT);
    }

    private BusinessAccountingRequest.AccountingRequestItem entry(String summary, String subjectCode,
                                                                 BigDecimal debit, BigDecimal credit,
                                                                 String auxUnit) {
        BusinessAccountingRequest.AccountingRequestItem item = new BusinessAccountingRequest.AccountingRequestItem();
        item.setSummary(summary);
        item.setSubjectCode(subjectCode);
        item.setDebitAmount(debit);
        item.setCreditAmount(credit);
        item.setAuxUnit(auxUnit);
        return item;
    }

    /**
     * 付款时创建付款凭证并核销应付账款
     * Dr. Accounts Payable (应付账款)
     * Cr. Bank Deposit (银行存款)
     *
     * <p>本方法把「建凭证」与「核销一张应付」耦合在一起，只适用于<b>一张单据对应一张应付</b>的场景。
     * 往来对冲是「一张对冲单、两张凭证（应收/应付方向各一张）、按明细核销多张」，
     * 不能走这里（否则每核销一条就重复建一张凭证），应改用
     * {@link #createPaymentVoucher} + {@link #writeOffPayable} 的组合，详见 OffsetServiceImpl。</p>
     *
     * @param paymentId     付款单ID
     * @param paymentNo     付款单编号
     * @param supplierId    供应商ID
     * @param supplierName  供应商名称
     * @param amount        付款金额
     * @param payableId     应付款ID (用于核销)
     */
    public void postPaymentVoucher(Long paymentId, String paymentNo, String supplierId,
                                   String supplierName, BigDecimal amount, Long payableId) {
        createPaymentVoucher(paymentId, paymentNo, supplierId, supplierName, amount);
        // 核销该应付（独立事务）
        if (payableId != null) {
            writeOffPayable(payableId, amount);
        }
    }

    /**
     * 仅创建付款凭证（不核销应付）。
     * Dr. 应付账款 (2202) / Cr. 银行存款 (1002)
     *
     * <p>与 {@link #postPaymentVoucher} 拆开的原因见该方法注释：往来对冲需要
     * 「一张对冲单只建一张凭证 + 按明细逐条核销多张应付」，二者不能同进同出。</p>
     *
     * @return 已创建的凭证
     */
    public VoucherDTO createPaymentVoucher(Long paymentId, String paymentNo, String supplierId,
                                           String supplierName, BigDecimal amount) {
        log.info("创建付款凭证: paymentNo={}, amount={}", paymentNo, amount);

        BusinessAccountingRequest voucherRequest = new BusinessAccountingRequest();
        voucherRequest.setSourceType("PAYMENT");
        voucherRequest.setSourceId(paymentId);
        voucherRequest.setSourceNo(paymentNo);
        voucherRequest.setSupplierId(supplierId);
        voucherRequest.setSupplierName(supplierName);
        voucherRequest.setAmount(amount);
        voucherRequest.setSummary("付款 - " + paymentNo);
        voucherRequest.setVoucherDate(LocalDate.now());

        // Accounting entries: Dr. AP, Cr. Bank Deposit
        BusinessAccountingRequest.AccountingRequestItem debitEntry = new BusinessAccountingRequest.AccountingRequestItem();
        debitEntry.setSummary("支付应付账款");
        debitEntry.setSubjectCode(subjectMapService.codeOf(AccountingSubjectRole.ACCOUNTS_PAYABLE));  // 应付账款
        debitEntry.setDebitAmount(amount);
        debitEntry.setCreditAmount(BigDecimal.ZERO);
        debitEntry.setAuxUnit(supplierName);  // 核算项-供应商（辅助核算余额表按往来单位归集）

        BusinessAccountingRequest.AccountingRequestItem creditEntry = new BusinessAccountingRequest.AccountingRequestItem();
        creditEntry.setSummary("银行存款");
        creditEntry.setSubjectCode(subjectMapService.codeOf(AccountingSubjectRole.BANK_DEPOSIT));  // 银行存款
        creditEntry.setDebitAmount(BigDecimal.ZERO);
        creditEntry.setCreditAmount(amount);

        voucherRequest.setItems(List.of(debitEntry, creditEntry));

        VoucherDTO voucherResult = businessAccountingService.createVoucherFromBusiness(voucherRequest);
        log.info("付款凭证创建成功: voucherNo={}", voucherResult.getVoucherNo());
        return voucherResult;
    }

    /**
     * 核销单张应付账款（独立事务）。
     * 供往来对冲按明细逐条核销使用。
     */
    public void writeOffPayable(Long payableId, BigDecimal amount) {
        writeOffTxTemplate.executeWithoutResult(tx -> payableService.writeOff(payableId, amount));
        log.info("应付核销成功: payableId={}, amount={}", payableId, amount);
    }

    /**
     * 收款时创建收款凭证并核销应收账款
     * Dr. Bank Deposit (银行存款)
     * Cr. Accounts Receivable (应收账款)
     *
     * <p>同 {@link #postPaymentVoucher}：与核销耦合，仅适用于一单对一张应收。
     * 往来对冲请用 {@link #createReceiptVoucher} + {@link #writeOffReceivable}。</p>
     *
     * @param receiptId     收款单ID
     * @param receiptNo     收款单编号
     * @param customerId    客户ID
     * @param customerName  客户名称
     * @param amount        收款金额
     * @param receivableId  应收款ID (用于核销)
     */
    public void postReceiptVoucher(Long receiptId, String receiptNo, String customerId,
                                   String customerName, BigDecimal amount, Long receivableId) {
        createReceiptVoucher(receiptId, receiptNo, customerId, customerName, amount);
        // 核销该应收（独立事务）
        if (receivableId != null) {
            writeOffReceivable(receivableId, amount);
        }
    }

    /**
     * 仅创建收款凭证（不核销应收）。
     * Dr. 银行存款 (1002) / Cr. 应收账款 (1122)
     *
     * <p>与 {@link #postReceiptVoucher} 拆开的原因见其注释：往来对冲需要
     * 「一张对冲单只建一张凭证 + 按明细逐条核销多张应收」，二者不能同进同出。</p>
     *
     * @return 已创建的凭证
     */
    public VoucherDTO createReceiptVoucher(Long receiptId, String receiptNo, String customerId,
                                           String customerName, BigDecimal amount) {
        log.info("创建收款凭证: receiptNo={}, amount={}", receiptNo, amount);

        BusinessAccountingRequest voucherRequest = new BusinessAccountingRequest();
        voucherRequest.setSourceType("RECEIPT");
        voucherRequest.setSourceId(receiptId);
        voucherRequest.setSourceNo(receiptNo);
        voucherRequest.setCustomerId(customerId);
        voucherRequest.setCustomerName(customerName);
        voucherRequest.setAmount(amount);
        voucherRequest.setSummary("收款 - " + receiptNo);
        voucherRequest.setVoucherDate(LocalDate.now());

        // Accounting entries: Dr. Bank Deposit, Cr. AR
        BusinessAccountingRequest.AccountingRequestItem debitEntry = new BusinessAccountingRequest.AccountingRequestItem();
        debitEntry.setSummary("银行存款");
        debitEntry.setSubjectCode(subjectMapService.codeOf(AccountingSubjectRole.BANK_DEPOSIT));  // 银行存款
        debitEntry.setDebitAmount(amount);
        debitEntry.setCreditAmount(BigDecimal.ZERO);

        BusinessAccountingRequest.AccountingRequestItem creditEntry = new BusinessAccountingRequest.AccountingRequestItem();
        creditEntry.setSummary("收回账款");
        creditEntry.setSubjectCode(subjectMapService.codeOf(AccountingSubjectRole.ACCOUNTS_RECEIVABLE));  // 应收账款
        creditEntry.setDebitAmount(BigDecimal.ZERO);
        creditEntry.setCreditAmount(amount);
        creditEntry.setAuxUnit(customerName);  // 核算项-客户（辅助核算余额表按往来单位归集）

        voucherRequest.setItems(List.of(debitEntry, creditEntry));

        VoucherDTO voucherResult = businessAccountingService.createVoucherFromBusiness(voucherRequest);
        log.info("收款凭证创建成功: voucherNo={}", voucherResult.getVoucherNo());
        return voucherResult;
    }

    /**
     * 核销单张应收账款（独立事务）。
     * 供往来对冲按明细逐条核销使用。
     */
    public void writeOffReceivable(Long receivableId, BigDecimal amount) {
        writeOffTxTemplate.executeWithoutResult(tx -> receivableService.writeOff(receivableId, amount));
        log.info("应收核销成功: receivableId={}, amount={}", receivableId, amount);
    }

    /**
     * 预收款单记账时创建预收款凭证（预收专用，不得复用 {@link #postReceiptVoucher}）。
     *
     * <p>预收是<b>负债</b>（2203 预收账款），不是收回欠款：其对应科目与「收回应收账款」
     * 完全不同。历史上预收复用了 {@code postReceiptVoucher} ⇒ 贷方被硬编码记成
     * {@code 1122 应收账款}，会把负债冲成资产、虚减应收（审计 A5）。故单列此方法：</p>
     * <p>Dr. 银行存款 (1002) / Cr. 预收账款 (2203)</p>
     *
     * <p>⚠️ 预收<b>不核销应收</b>：预收是客户先付、企业尚未履约的负债，业务上不存在
     * 「收回已欠货款」这回事；若在此调用 {@code receivableService.writeOff} 会凭空冲销
     * 一张（可能属于别的订单的）应收。核销只应发生在正式收款/预收转正环节。</p>
     *
     * @param receiptId    预收款单ID
     * @param receiptNo    预收款单编号
     * @param customerId   客户ID
     * @param customerName 客户名称
     * @param amount       本次预收金额
     */
    public void postPreReceiptVoucher(Long receiptId, String receiptNo, String customerId,
                                      String customerName, BigDecimal amount) {
        log.info("创建预收款凭证: receiptNo={}, amount={}", receiptNo, amount);

        BusinessAccountingRequest voucherRequest = new BusinessAccountingRequest();
        voucherRequest.setSourceType("PRE_RECEIPT");
        voucherRequest.setSourceId(receiptId);
        voucherRequest.setSourceNo(receiptNo);
        voucherRequest.setCustomerId(customerId);
        voucherRequest.setCustomerName(customerName);
        voucherRequest.setAmount(amount);
        voucherRequest.setSummary("预收款 - " + receiptNo);
        voucherRequest.setVoucherDate(LocalDate.now());

        // Accounting entries: Dr. Bank Deposit, Cr. Prepayment Received (预收账款)
        BusinessAccountingRequest.AccountingRequestItem debitEntry = new BusinessAccountingRequest.AccountingRequestItem();
        debitEntry.setSummary("银行存款");
        debitEntry.setSubjectCode(subjectMapService.codeOf(AccountingSubjectRole.BANK_DEPOSIT));  // 银行存款
        debitEntry.setDebitAmount(amount);
        debitEntry.setCreditAmount(BigDecimal.ZERO);

        BusinessAccountingRequest.AccountingRequestItem creditEntry = new BusinessAccountingRequest.AccountingRequestItem();
        creditEntry.setSummary("预收账款");
        creditEntry.setSubjectCode(subjectMapService.codeOf(AccountingSubjectRole.ADVANCE_RECEIPT));  // 预收账款（负债，非应收账款）
        creditEntry.setDebitAmount(BigDecimal.ZERO);
        creditEntry.setCreditAmount(amount);
        creditEntry.setAuxUnit(customerName);  // 核算项-客户（辅助核算余额表按往来单位归集）

        voucherRequest.setItems(List.of(debitEntry, creditEntry));

        VoucherDTO voucherResult = businessAccountingService.createVoucherFromBusiness(voucherRequest);
        log.info("预收款凭证创建成功: voucherNo={}", voucherResult.getVoucherNo());
        // 预收为负债，不核销应收：核销逻辑刻意不在此实现，见方法注释。
    }

    /**
     * 预付款单记账时创建预付款凭证
     * Dr. Prepayment (预付账款 1123)
     * Cr. Bank Deposit (银行存款 1002)
     *
     * @param paymentId    预付款单ID
     * @param paymentNo    预付款单编号
     * @param supplierId   供应商ID
     * @param supplierName 供应商名称
     * @param amount       预付金额
     */
    public void postPrePaymentVoucher(Long paymentId, String paymentNo, String supplierId,
                                      String supplierName, BigDecimal amount) {
        log.info("创建预付款凭证: paymentNo={}, amount={}", paymentNo, amount);

        BusinessAccountingRequest voucherRequest = new BusinessAccountingRequest();
        voucherRequest.setSourceType("PRE_PAYMENT");
        voucherRequest.setSourceId(paymentId);
        voucherRequest.setSourceNo(paymentNo);
        voucherRequest.setSupplierId(supplierId);
        voucherRequest.setSupplierName(supplierName);
        voucherRequest.setAmount(amount);
        voucherRequest.setSummary("预付款 - " + paymentNo);
        voucherRequest.setVoucherDate(LocalDate.now());

        // Accounting entries: Dr. Prepayment, Cr. Bank Deposit
        BusinessAccountingRequest.AccountingRequestItem debitEntry = new BusinessAccountingRequest.AccountingRequestItem();
        debitEntry.setSummary("预付账款");
        debitEntry.setSubjectCode(subjectMapService.codeOf(AccountingSubjectRole.PREPAYMENT));  // 预付账款
        debitEntry.setDebitAmount(amount);
        debitEntry.setCreditAmount(BigDecimal.ZERO);
        debitEntry.setAuxUnit(supplierName);  // 核算项-供应商（辅助核算余额表按往来单位归集）

        BusinessAccountingRequest.AccountingRequestItem creditEntry = new BusinessAccountingRequest.AccountingRequestItem();
        creditEntry.setSummary("银行存款");
        creditEntry.setSubjectCode(subjectMapService.codeOf(AccountingSubjectRole.BANK_DEPOSIT));  // 银行存款
        creditEntry.setDebitAmount(BigDecimal.ZERO);
        creditEntry.setCreditAmount(amount);

        voucherRequest.setItems(List.of(debitEntry, creditEntry));

        VoucherDTO voucherResult = businessAccountingService.createVoucherFromBusiness(voucherRequest);
        log.info("预付款凭证创建成功: voucherNo={}", voucherResult.getVoucherNo());
    }
}
