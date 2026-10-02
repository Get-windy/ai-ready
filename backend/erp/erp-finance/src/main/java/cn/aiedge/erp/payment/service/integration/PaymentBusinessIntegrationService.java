package cn.aiedge.erp.payment.service.integration;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.finance.mapper.PayableMapper;
import cn.aiedge.erp.finance.mapper.ReceivableMapper;
import cn.aiedge.erp.finance.model.entity.Payable;
import cn.aiedge.erp.finance.model.entity.Receivable;
import cn.aiedge.erp.payment.entity.Payment;
import cn.aiedge.erp.payment.entity.Receipt;
import cn.aiedge.erp.payment.service.CapitalFlowService;
import cn.aiedge.erp.payment.service.PaymentService;
import cn.aiedge.erp.payment.service.ReceiptService;
import cn.aiedge.erp.payment.service.WriteOffService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 业务模块集成服务
 * 为销售、采购、费用、资产等业务模块提供收付款创建入口
 *
 * 集成链路全景：
 *
 * 收款单（资金流入）：
 *   销售回款     ← 销售发票确认时调用 createReceiptFromSale()
 *   采购退货退款  ← 采购退货出库时调用 createReceiptFromPurchaseReturn()
 *   资产处置收款  ← 资产处置确认时调用 createReceiptFromAssetDisposal()
 *   员工退还      ← 员工报销预支>实际时调用 createReceiptFromEmployeeRefund()
 *   预收转正      ← 预收款条件达成时调用 offsetPreReceiptToReceipt()
 *   定金转正      ← 客户定金条件达成时调用 offsetDepositToReceipt()
 *
 * 付款单（资金流出）：
 *   采购付款      ← 采购发票确认时调用 createPaymentFromPurchase()
 *   销售退货退款   ← 销售退货入库时调用 createPaymentFromSaleReturn()
 *   费用报销支付   ← 费用审批通过时调用 createPaymentFromExpense()
 *   资产购置付款   ← 资产购置入库时调用 createPaymentFromAssetPurchase()
 *   预付转正      ← 预付款条件达成时调用 offsetPrePaymentToPayment()
 *   定金支付      ← 供应商定金条件达成时调用 offsetDepositToPayment()
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentBusinessIntegrationService {

    private final ReceiptService receiptService;
    private final PaymentService paymentService;
    private final CapitalFlowService capitalFlowService;
    private final WriteOffService writeOffService;
    private final PaymentAccountingService paymentAccountingService;

    /** 应收/应付查询（核销目标解析用；数据读写仍留在财务模块内部）。 */
    private final ReceivableMapper receivableMapper;
    private final PayableMapper payableMapper;

    /**
     * 业务单据 → 应收/应付来源 的解析端口；实现由业务模块提供（销售侧解析销售订单→出库单）。
     * 用 {@link ObjectProvider} 容忍「实现不存在」（模块未部署/未接入）⇒ 解析为空、不核销。
     */
    private final ObjectProvider<BusinessArapSourceResolver> arapSourceResolvers;

    // ==================== 收款单集成 ====================

    /**
     * 1. 销售回款 - 销售发票确认时调用
     * 创建收款单（草稿）并生成应收记录
     */
    @Transactional(rollbackFor = Exception.class)
    public Receipt createReceiptFromSale(Long orderId, String orderNo, Long customerId,
                                          String customerName, BigDecimal amount) {
        log.info("业财集成-销售回款: orderNo={}, customerId={}, amount={}", orderNo, customerId, amount);

        Receipt receipt = buildReceipt(orderId, orderNo, customerId, customerName, amount, "SALE_ORDER");
        receipt = receiptService.createReceipt(receipt, null);

        // A类（已接线）：销售回款的应收由销售侧按「SALE_SHIPMENT + 出库单ID」建立，
        // 而此处拿到的是销售订单ID ⇒ 经解析端口 orderId→出库单→应收，唯一命中才核销；
        // 未出库/未建应收/命中多张时返回 null（保持不核销）并 debug，不阻断单据。
        Long receivableId = resolveReceivableId("SALE_ORDER", orderId);

        // 通知财务模块创建应收账款
        try {
            paymentAccountingService.postReceiptVoucher(
                    receipt.getId(), receipt.getReceiptNo(),
                    String.valueOf(customerId), customerName, amount, receivableId);
        } catch (Exception e) {
            // 记账失败必须让单据整体回滚，不允许「单据已建、应收/应付与凭证缺失」的中间态
            // （对齐 SAP FI/MM 的同一 LUW 语义）。原实现仅 log.warn，调用方看到的仍是成功。
            log.error("财务模块应收创建失败，回滚本次集成: receiptNo={}", receipt.getReceiptNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        return receipt;
    }

    /**
     * 2. 采购退货退款 - 采购退货出库时调用
     * 供应商应退款给我们的钱 → 我方收款
     */
    @Transactional(rollbackFor = Exception.class)
    public Receipt createReceiptFromPurchaseReturn(Long returnId, String returnNo, Long supplierId,
                                                    String supplierName, BigDecimal amount) {
        log.info("业财集成-采购退货退款: returnNo={}, supplierId={}, amount={}", returnNo, supplierId, amount);

        Receipt receipt = buildReceipt(returnId, returnNo, supplierId, supplierName, amount, "PURCHASE_RETURN");
        receipt = receiptService.createReceipt(receipt, null);

        try {
            // B类（保持 null）：采购退货已由采购侧按 PURCHASE_RETURN 冲减应付（负数应付），
            // 本单只是「供应商退现金」的收款，不对应任何应收 ⇒ 无核销对象，刻意不核销。
            paymentAccountingService.postReceiptVoucher(
                    receipt.getId(), receipt.getReceiptNo(),
                    String.valueOf(supplierId), supplierName, amount, null);
        } catch (Exception e) {
            // 记账失败必须让单据整体回滚，不允许「单据已建、应收/应付与凭证缺失」的中间态
            // （对齐 SAP FI/MM 的同一 LUW 语义）。原实现仅 log.warn，调用方看到的仍是成功。
            log.error("财务模块应收创建失败，回滚本次集成: receiptNo={}", receipt.getReceiptNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        return receipt;
    }

    /**
     * 3. 资产处置收款 - 资产处置确认时调用
     */
    @Transactional(rollbackFor = Exception.class)
    public Receipt createReceiptFromAssetDisposal(Long disposalId, String disposalNo, Long customerId,
                                                   String customerName, BigDecimal amount) {
        log.info("业财集成-资产处置收款: disposalNo={}, amount={}", disposalNo, amount);

        Receipt receipt = buildReceipt(disposalId, disposalNo, customerId, customerName, amount, "ASSET_DISPOSAL");
        receipt = receiptService.createReceipt(receipt, null);

        try {
            // B类（保持 null）：资产处置收款未走 createReceivableFromBusiness，不存在对应应收
            // ⇒ 无核销对象，刻意不核销。
            paymentAccountingService.postReceiptVoucher(
                    receipt.getId(), receipt.getReceiptNo(),
                    String.valueOf(customerId), customerName, amount, null);
        } catch (Exception e) {
            // 记账失败必须让单据整体回滚，不允许「单据已建、应收/应付与凭证缺失」的中间态
            // （对齐 SAP FI/MM 的同一 LUW 语义）。原实现仅 log.warn，调用方看到的仍是成功。
            log.error("财务模块应收创建失败，回滚本次集成: receiptNo={}", receipt.getReceiptNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        return receipt;
    }

    /**
     * 4. 员工退还 - 员工报销预支大于实际时调用
     */
    @Transactional(rollbackFor = Exception.class)
    public Receipt createReceiptFromEmployeeRefund(Long expenseId, String expenseNo, Long employeeId,
                                                    String employeeName, BigDecimal amount) {
        log.info("业财集成-员工退还: expenseNo={}, employeeId={}, amount={}", expenseNo, employeeId, amount);

        Receipt receipt = buildReceipt(expenseId, expenseNo, employeeId, employeeName, amount, "EMPLOYEE_REFUND");
        receipt = receiptService.createReceipt(receipt, null);

        try {
            // B类（保持 null）：员工退还是预支冲回，未建立任何应收（甚至无客户主体）
            // ⇒ 无核销对象，刻意不核销。
            paymentAccountingService.postReceiptVoucher(
                    receipt.getId(), receipt.getReceiptNo(),
                    String.valueOf(employeeId), employeeName, amount, null);
        } catch (Exception e) {
            // 记账失败必须让单据整体回滚，不允许「单据已建、应收/应付与凭证缺失」的中间态
            // （对齐 SAP FI/MM 的同一 LUW 语义）。原实现仅 log.warn，调用方看到的仍是成功。
            log.error("财务模块应收创建失败，回滚本次集成: receiptNo={}", receipt.getReceiptNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        return receipt;
    }

    // ==================== 付款单集成 ====================

    /**
     * 5. 采购付款 - 采购发票确认时调用
     */
    @Transactional(rollbackFor = Exception.class)
    public Payment createPaymentFromPurchase(Long orderId, String orderNo, Long supplierId,
                                              String supplierName, BigDecimal amount) {
        log.info("业财集成-采购付款: orderNo={}, supplierId={}, amount={}", orderNo, supplierId, amount);

        Payment payment = buildPayment(orderId, orderNo, supplierId, supplierName, amount, "PURCHASE_ORDER");
        payment = paymentService.createPayment(payment, null);

        // A类（已接线，当前依赖实现缺失 ⇒ 暂不核销）：采购付款的应付由采购侧按
        // 「PURCHASE_RECEIPT + 收货单ID」建立，而此处拿到的是采购订单ID ⇒ 经解析端口
        // orderId→收货单→应付，唯一命中才核销。erp-purchase 尚未提供该端口实现
        // （本次改动范围不含采购模块）⇒ resolvePayableId 返回 null、保持不核销并 debug；
        // 实现方接入后本行自动生效，无需再改财务侧代码。
        Long payableId = resolvePayableId("PURCHASE_ORDER", orderId);

        try {
            paymentAccountingService.postPaymentVoucher(
                    payment.getId(), payment.getPaymentNo(),
                    String.valueOf(supplierId), supplierName, amount, payableId);
        } catch (Exception e) {
            // 记账失败必须让单据整体回滚，不允许「单据已建、应收/应付与凭证缺失」的中间态
            // （对齐 SAP FI/MM 的同一 LUW 语义）。原实现仅 log.warn，调用方看到的仍是成功。
            log.error("财务模块应付创建失败，回滚本次集成: paymentNo={}", payment.getPaymentNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        return payment;
    }

    /**
     * 6. 销售退货退款 - 销售退货入库时调用（退款给客户）
     */
    @Transactional(rollbackFor = Exception.class)
    public Payment createPaymentFromSaleReturn(Long returnId, String returnNo, Long customerId,
                                                String customerName, BigDecimal amount) {
        log.info("业财集成-销售退货退款: returnNo={}, customerId={}, amount={}", returnNo, customerId, amount);

        Payment payment = buildPayment(returnId, returnNo, customerId, customerName, amount, "SALE_RETURN");
        payment = paymentService.createPayment(payment, null);

        try {
            // B类（保持 null）：销售退货只按 SALE_RETURN_* 冲减收入/应收（红字凭证），
            // 不产生应付 ⇒ 无核销对象，刻意不核销。
            paymentAccountingService.postPaymentVoucher(
                    payment.getId(), payment.getPaymentNo(),
                    String.valueOf(customerId), customerName, amount, null);
        } catch (Exception e) {
            // 记账失败必须让单据整体回滚，不允许「单据已建、应收/应付与凭证缺失」的中间态
            // （对齐 SAP FI/MM 的同一 LUW 语义）。原实现仅 log.warn，调用方看到的仍是成功。
            log.error("财务模块应付创建失败，回滚本次集成: paymentNo={}", payment.getPaymentNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        return payment;
    }

    /**
     * 7. 费用报销支付 - 费用审批通过时调用
     */
    @Transactional(rollbackFor = Exception.class)
    public Payment createPaymentFromExpense(Long expenseId, String expenseNo, Long employeeId,
                                             String employeeName, BigDecimal amount) {
        log.info("业财集成-费用报销: expenseNo={}, amount={}", expenseNo, amount);

        Payment payment = buildPayment(expenseId, expenseNo, employeeId, employeeName, amount, "EXPENSE");
        payment = paymentService.createPayment(payment, null);

        try {
            // B类（保持 null）：费用支付未走 createPayableFromBusiness，不产生应付
            // ⇒ 无核销对象，刻意不核销。
            paymentAccountingService.postPaymentVoucher(
                    payment.getId(), payment.getPaymentNo(),
                    String.valueOf(employeeId), employeeName, amount, null);
        } catch (Exception e) {
            // 记账失败必须让单据整体回滚，不允许「单据已建、应收/应付与凭证缺失」的中间态
            // （对齐 SAP FI/MM 的同一 LUW 语义）。原实现仅 log.warn，调用方看到的仍是成功。
            log.error("财务模块应付创建失败，回滚本次集成: paymentNo={}", payment.getPaymentNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        return payment;
    }

    /**
     * 8. 资产购置付款 - 资产购置入库时调用
     */
    @Transactional(rollbackFor = Exception.class)
    public Payment createPaymentFromAssetPurchase(Long assetId, String assetNo, Long supplierId,
                                                   String supplierName, BigDecimal amount) {
        log.info("业财集成-资产购置: assetNo={}, supplierId={}, amount={}", assetNo, supplierId, amount);

        Payment payment = buildPayment(assetId, assetNo, supplierId, supplierName, amount, "ASSET_PURCHASE");
        payment = paymentService.createPayment(payment, null);

        try {
            // B类（保持 null）：资产购置付款未走 createPayableFromBusiness，不产生应付
            // ⇒ 无核销对象，刻意不核销。
            paymentAccountingService.postPaymentVoucher(
                    payment.getId(), payment.getPaymentNo(),
                    String.valueOf(supplierId), supplierName, amount, null);
        } catch (Exception e) {
            // 记账失败必须让单据整体回滚，不允许「单据已建、应收/应付与凭证缺失」的中间态
            // （对齐 SAP FI/MM 的同一 LUW 语义）。原实现仅 log.warn，调用方看到的仍是成功。
            log.error("财务模块应付创建失败，回滚本次集成: paymentNo={}", payment.getPaymentNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        return payment;
    }

    // ==================== 预收/预付转正集成 ====================

    /**
     * 预收款转正式收款单
     * 条件达成后将预收款转为正式收款单并核销
     */
    @Transactional(rollbackFor = Exception.class)
    public Receipt offsetPreReceiptToReceipt(Long preReceiptId, String preReceiptNo,
                                              Long customerId, String customerName,
                                              BigDecimal amount) {
        log.info("业财集成-预收转正: preReceiptNo={}, amount={}", preReceiptNo, amount);

        Receipt receipt = new Receipt();
        receipt.setOrderId(preReceiptId);
        receipt.setOrderNo(preReceiptNo);
        receipt.setCustomerId(customerId);
        receipt.setCustomerName(customerName);
        receipt.setReceiptAmount(amount);
        receipt.setReceiptDate(LocalDate.now());
        receipt.setReceiptType(1);
        receipt.setSourceType("PRE_RECEIPT");
        receipt.setSourceId(preReceiptId);
        receipt.setSourceNo(preReceiptNo);
        receipt.setPreReceiptId(preReceiptId);

        receipt = receiptService.createReceipt(receipt, null);

        // 记录资金流水
        capitalFlowService.recordReceiptFlow(receipt);

        return receipt;
    }

    /**
     * 预付款转正式付款单
     */
    @Transactional(rollbackFor = Exception.class)
    public Payment offsetPrePaymentToPayment(Long prePaymentId, String prePaymentNo,
                                              Long supplierId, String supplierName,
                                              BigDecimal amount) {
        log.info("业财集成-预付转正: prePaymentNo={}, amount={}", prePaymentNo, amount);

        Payment payment = new Payment();
        payment.setOrderId(prePaymentId);
        payment.setOrderNo(prePaymentNo);
        payment.setSupplierId(supplierId);
        payment.setSupplierName(supplierName);
        payment.setPaymentAmount(amount);
        payment.setPaymentDate(LocalDate.now());
        payment.setPaymentType(1);
        payment.setSourceType("PRE_PAYMENT");
        payment.setSourceId(prePaymentId);
        payment.setSourceNo(prePaymentNo);
        payment.setPrePaymentId(prePaymentId);

        payment = paymentService.createPayment(payment, null);

        capitalFlowService.recordPaymentFlow(payment);

        return payment;
    }

    // ==================== 核销目标解析 ====================

    /**
     * 解析业务单据对应的<b>应收</b>ID，供 {@code postReceiptVoucher} 末参使用。
     *
     * <p>链路：业务单据ID →（{@link BusinessArapSourceResolver}，业务模块实现）→ 可能的应收来源
     * {sourceType, sourceId} →（{@link ReceivableMapper#findBySourceTypeAndSourceId}）→ 应收ID。</p>
     *
     * <p><b>只在目标唯一时才返回</b>：来源为空（尚未建应收 / 端口无实现）或命中应收数 ≠ 1
     * （一张订单多次出库、部分未记账等）一律返回 {@code null} 并打 debug 日志，由调用点保持
     * 「不核销」。<b>绝不猜一张核销</b> —— 核销到错误单据比不核销更糟；也绝不抛异常，
     * 「尚未建应收」是正常状态，不应阻断单据。</p>
     */
    private Long resolveReceivableId(String businessSourceType, Long businessId) {
        List<BusinessArapSourceResolver.ArapSource> sources = arapSourceResolvers.stream()
                .filter(r -> r.supports(businessSourceType))
                .flatMap(r -> r.resolveReceivableSources(businessId).stream())
                .toList();
        if (sources.isEmpty()) {
            log.debug("未解析到应收来源，本单暂不核销应收: businessSourceType={}, businessId={}",
                    businessSourceType, businessId);
            return null;
        }
        List<Long> receivableIds = sources.stream()
                .map(s -> receivableMapper.findBySourceTypeAndSourceId(s.sourceType(), s.sourceId()))
                .flatMap(Optional::stream)
                .map(Receivable::getId)
                .toList();
        if (receivableIds.size() != 1) {
            log.debug("应收尚未建立或不唯一，本单暂不核销应收: businessSourceType={}, businessId={}, 命中应收数={}",
                    businessSourceType, businessId, receivableIds.size());
            return null;
        }
        return receivableIds.get(0);
    }

    /**
     * 解析业务单据对应的<b>应付</b>ID，语义与 {@link #resolveReceivableId} 完全对称
     * （目标不唯一或尚未建应付即返回 {@code null}，不猜、不抛）。
     */
    private Long resolvePayableId(String businessSourceType, Long businessId) {
        List<BusinessArapSourceResolver.ArapSource> sources = arapSourceResolvers.stream()
                .filter(r -> r.supports(businessSourceType))
                .flatMap(r -> r.resolvePayableSources(businessId).stream())
                .toList();
        if (sources.isEmpty()) {
            log.debug("未解析到应付来源，本单暂不核销应付: businessSourceType={}, businessId={}",
                    businessSourceType, businessId);
            return null;
        }
        List<Long> payableIds = sources.stream()
                .map(s -> payableMapper.findBySourceTypeAndSourceId(s.sourceType(), s.sourceId()))
                .flatMap(Optional::stream)
                .map(Payable::getId)
                .toList();
        if (payableIds.size() != 1) {
            log.debug("应付尚未建立或不唯一，本单暂不核销应付: businessSourceType={}, businessId={}, 命中应付数={}",
                    businessSourceType, businessId, payableIds.size());
            return null;
        }
        return payableIds.get(0);
    }

    // ==================== 内部构建方法 ====================

    private Receipt buildReceipt(Long sourceId, String sourceNo, Long partyId,
                                  String partyName, BigDecimal amount, String sourceType) {
        Receipt receipt = new Receipt();
        receipt.setOrderId(sourceId);
        receipt.setOrderNo(sourceNo);
        // 根据sourceType判断是客户还是供应商
        if ("PURCHASE_RETURN".equals(sourceType)) {
            // 采购退货 - 供应商退钱给我们，收款方是供应商
            receipt.setCustomerId(partyId);
            receipt.setCustomerName(partyName);
        } else {
            receipt.setCustomerId(partyId);
            receipt.setCustomerName(partyName);
        }
        receipt.setReceiptAmount(amount);
        receipt.setReceiptDate(LocalDate.now());
        receipt.setReceiptType(1);
        receipt.setSourceType(sourceType);
        receipt.setSourceId(sourceId);
        receipt.setSourceNo(sourceNo);
        return receipt;
    }

    private Payment buildPayment(Long sourceId, String sourceNo, Long partyId,
                                  String partyName, BigDecimal amount, String sourceType) {
        Payment payment = new Payment();
        payment.setOrderId(sourceId);
        payment.setOrderNo(sourceNo);
        payment.setSupplierId(partyId);
        payment.setSupplierName(partyName);
        payment.setPaymentAmount(amount);
        payment.setPaymentDate(LocalDate.now());
        payment.setPaymentType(1);
        payment.setSourceType(sourceType);
        payment.setSourceId(sourceId);
        payment.setSourceNo(sourceNo);
        return payment;
    }
}
