package cn.aiedge.erp.invoice.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.erp.invoice.model.entity.Invoice;
import cn.aiedge.erp.invoice.model.entity.InvoiceApplication;
import cn.aiedge.erp.invoice.model.enums.InvoiceStatus;
import cn.aiedge.erp.invoice.model.enums.InvoiceType;
import cn.aiedge.erp.invoice.model.enums.PaymentStatus;
import cn.aiedge.erp.invoice.repository.InvoiceRepository;
import cn.aiedge.erp.invoice.service.InvoiceService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 发票服务实现类
 */
@Service
@Transactional(rollbackFor = Exception.class)
public class InvoiceServiceImpl implements InvoiceService {

    @Autowired
    private InvoiceRepository invoiceRepository;

    @Autowired
    private BizNumberGeneratorService bizNumberGeneratorService;

    @Autowired
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @Override
    public Optional<Invoice> getInvoiceById(Long id) {
        return findOwnedInvoice(id);
    }

    /** 按 ID 读发票时补租户归属校验；无租户上下文或跨租户一律返回空。 */
    private Optional<Invoice> findOwnedInvoice(Long id) {
        Optional<Invoice> optional = invoiceRepository.findById(id);
        if (optional.isEmpty()) {
            return optional;
        }
        String tenantId = currentTenantIdString();
        if (tenantId == null || !tenantId.equals(optional.get().getTenantId())) {
            return Optional.empty();
        }
        return optional;
    }

    @Override
    public Invoice updateInvoice(Long invoiceId, Invoice payload) {
        Invoice existing = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> BusinessException.notFound("发票不存在: " + invoiceId));

        // 状态守卫（原先完全没有）：已付款/部分付款的发票金额与抬头已经进了往来对账；
        // 已作废/已取消/已冲红的发票是终态。两者都不允许再改。
        assertNotTerminal(existing, "修改");
        if (existing.getPaymentStatus() != null
                && (existing.getPaymentStatus().isPaid() || existing.getPaymentStatus().isPartiallyPaid())) {
            throw BusinessException.badRequest("已付款或部分付款的发票不能修改，当前付款状态: "
                    + existing.getPaymentStatus().getDescription());
        }

        // 部分更新语义：只覆盖请求里**显式携带（非 null）**的字段，未传字段保持原值。
        // 走 Jackson 合并而非逐字段赋值，避免字段数量增长时漏搬（本实体 60+ 字段）。
        java.util.Map<String, Object> patch =
                objectMapper.convertValue(payload, new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() {});
        patch.values().removeIf(java.util.Objects::isNull);
        patch.remove("id");
        try {
            objectMapper.updateValue(existing, patch);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            // updateValue 声明的受检异常：字段值类型不匹配时抛出，转成业务可读的 400
            throw new IllegalArgumentException("发票字段更新失败: " + e.getOriginalMessage(), e);
        }

        return invoiceRepository.save(existing);
    }

    @Override
    public Optional<Invoice> getInvoiceByNumber(String invoiceNumber) {
        String tenantId = currentTenantIdString();
        return tenantId == null ? Optional.empty()
                : invoiceRepository.findByInvoiceNumberAndTenantId(invoiceNumber, tenantId);
    }

    @Override
    public List<Invoice> getAllInvoices() {
        String tenantId = currentTenantIdString();
        return tenantId == null ? List.of() : invoiceRepository.findByTenantId(tenantId);
    }

    @Override
    public Page<Invoice> getInvoices(Pageable pageable) {
        String tenantId = currentTenantIdString();
        return tenantId == null ? Page.empty(pageable)
                : invoiceRepository.findByTenantId(tenantId, pageable);
    }

    /** 发票 tenant_id 为 VARCHAR；无租户上下文时 fail-closed */
    private String currentTenantIdString() {
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        return tenantId == null ? null : String.valueOf(tenantId);
    }

    /**
     * 将发票类型枚举数组转为 name 字符串列表（对应 invoice_type 列存储值）。
     */
    private List<String> enumNames(InvoiceType[] types) {
        List<String> result = new java.util.ArrayList<>(types.length);
        for (InvoiceType t : types) {
            result.add(t.name());
        }
        return result;
    }

    @Override
    public Page<Invoice> getInvoicesByDirection(String direction, String invoiceNumber, String partnerName,
                                                String issuedByName, LocalDate startDate, LocalDate endDate,
                                                Pageable pageable) {
        // 以枚举 name（对应 invoice_type 列的存储值，EnumType.STRING）构造过滤列表，
        // 避免 Hibernate 6 对 `IN :list` 枚举集合的参数类型推断问题。
        List<String> types;
        if ("sales".equalsIgnoreCase(direction)) {
            types = enumNames(InvoiceType.getSalesTypes());
        } else if ("purchase".equalsIgnoreCase(direction)) {
            types = enumNames(InvoiceType.getPurchaseTypes());
        } else {
            types = enumNames(InvoiceType.values());
        }
        // 日期为空时用哨兵日期，避免 JPQL 中 `:date IS NULL OR` 与时间参数组合在 Hibernate 6 下类型推断报错。
        LocalDate effectiveStart = startDate != null ? startDate : LocalDate.of(1900, 1, 1);
        LocalDate effectiveEnd = endDate != null ? endDate : LocalDate.of(9999, 12, 31);
        // 发票表 tenant_id 为 VARCHAR；无租户上下文时 fail-closed，宁可不返回也不跨租户
        Long currentTenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (currentTenantId == null) {
            return Page.empty(pageable);
        }
        return invoiceRepository.findByTypesAndFilters(types,
                invoiceNumber == null ? "" : invoiceNumber,
                partnerName == null ? "" : partnerName,
                issuedByName == null ? "" : issuedByName,
                effectiveStart, effectiveEnd,
                String.valueOf(currentTenantId), pageable);
    }

    @Override
    public List<Invoice> getInvoicesByStatus(InvoiceStatus status) {
        String tenantId = currentTenantIdString();
        return tenantId == null ? List.of()
                : invoiceRepository.findByInvoiceStatusAndTenantId(status, tenantId);
    }

    @Override
    public List<Invoice> getInvoicesByPaymentStatus(PaymentStatus paymentStatus) {
        String tenantId = currentTenantIdString();
        return tenantId == null ? List.of()
                : invoiceRepository.findByPaymentStatusAndTenantId(paymentStatus, tenantId);
    }

    @Override
    public List<Invoice> getInvoicesByCustomerId(Long customerId) {
        String tenantId = currentTenantIdString();
        return tenantId == null ? List.of()
                : invoiceRepository.findByCustomerIdAndTenantId(customerId, tenantId);
    }

    @Override
    public List<Invoice> getInvoicesBySupplierId(Long supplierId) {
        String tenantId = currentTenantIdString();
        return tenantId == null ? List.of()
                : invoiceRepository.findBySupplierIdAndTenantId(supplierId, tenantId);
    }

    @Override
    public List<Invoice> getInvoicesByDateRange(LocalDate startDate, LocalDate endDate) {
        return invoiceRepository.findByInvoiceDateBetween(startDate, endDate);
    }

    @Override
    public List<Invoice> getInvoicesByAmountRange(BigDecimal minAmount, BigDecimal maxAmount) {
        return invoiceRepository.findByAmountRange(minAmount, maxAmount);
    }

    @Override
    public Invoice createInvoiceFromApplication(InvoiceApplication application, Long issuedBy, String issuedByName) {
        // 创建发票对象
        Invoice invoice = new Invoice();
        
        // 复制申请信息到发票
        invoice.setApplicationId(application.getId());
        invoice.setInvoiceType(application.getInvoiceType());
        invoice.setCustomerId(application.getCustomerId());
        invoice.setCustomerName(application.getCustomerName());
        invoice.setCustomerTaxNumber(application.getCustomerTaxNumber());
        invoice.setCustomerAddress(application.getCustomerAddress());
        invoice.setCustomerPhone(application.getCustomerPhone());
        invoice.setCustomerBankAccount(application.getCustomerBankAccount());
        invoice.setSupplierId(application.getSupplierId());
        invoice.setSupplierName(application.getSupplierName());
        invoice.setSupplierTaxNumber(application.getSupplierTaxNumber());
        invoice.setSupplierAddress(application.getSupplierAddress());
        invoice.setSupplierPhone(application.getSupplierPhone());
        invoice.setSupplierBankAccount(application.getSupplierBankAccount());
        invoice.setSubtotalAmount(application.getSubtotalAmount());
        invoice.setTaxAmount(application.getTaxAmount());
        invoice.setDiscountAmount(application.getDiscountAmount());
        invoice.setShippingAmount(application.getShippingAmount());
        invoice.setOtherAmount(application.getOtherAmount());
        invoice.setTotalAmount(application.getTotalAmount());
        invoice.setInvoiceDate(LocalDate.now());
        invoice.setDueDate(application.getExpectedPaymentDate() != null ? 
                          application.getExpectedPaymentDate() : LocalDate.now().plusDays(30));
        invoice.setIssuedBy(issuedBy);
        invoice.setIssuedByName(issuedByName);
        invoice.setIssuedAt(java.time.LocalDateTime.now());
        invoice.setInvoiceStatus(InvoiceStatus.GENERATED);
        invoice.setPaymentStatus(PaymentStatus.PENDING);
        
        // 生成发票号码
        invoice.setInvoiceNumber(generateInvoiceNumber());
        
        // 保存发票
        return invoiceRepository.save(invoice);
    }

    @Override
    public boolean updateInvoiceStatus(Long invoiceId, InvoiceStatus newStatus, String notes) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            invoice.setInvoiceStatus(newStatus);
            if (notes != null && !notes.trim().isEmpty()) {
                invoice.setNotes(notes);
            }
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public boolean updatePaymentStatus(Long invoiceId, PaymentStatus newStatus, String notes) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            invoice.setPaymentStatus(newStatus);
            if (notes != null && !notes.trim().isEmpty()) {
                invoice.setNotes(notes);
            }
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public boolean recordPayment(Long invoiceId, BigDecimal amount, String paymentReference, String notes) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            invoice.recordPayment(amount);
            if (paymentReference != null && !paymentReference.trim().isEmpty()) {
                invoice.setNotes(invoice.getNotes() + "\n付款参考号: " + paymentReference);
            }
            if (notes != null && !notes.trim().isEmpty()) {
                invoice.setNotes(invoice.getNotes() + "\n" + notes);
            }
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public boolean recordPartialRefund(Long invoiceId, BigDecimal amount, String refundReference, String reason) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            // 记录部分退款逻辑
            invoice.setPaymentStatus(PaymentStatus.PARTIALLY_REFUNDED);
            if (refundReference != null && !refundReference.trim().isEmpty()) {
                invoice.setNotes(invoice.getNotes() + "\n退款参考号: " + refundReference);
            }
            if (reason != null && !reason.trim().isEmpty()) {
                invoice.setNotes(invoice.getNotes() + "\n退款原因: " + reason);
            }
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public boolean recordFullRefund(Long invoiceId, String refundReference, String reason) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            invoice.setPaymentStatus(PaymentStatus.REFUNDED);
            if (refundReference != null && !refundReference.trim().isEmpty()) {
                invoice.setNotes(invoice.getNotes() + "\n退款参考号: " + refundReference);
            }
            if (reason != null && !reason.trim().isEmpty()) {
                invoice.setNotes(invoice.getNotes() + "\n退款原因: " + reason);
            }
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public boolean voidInvoice(Long invoiceId, String reason, Long voidedBy) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            // 状态守卫（原先完全没有）：已作废/已冲红不能再作废；已付款要走冲红(credit)而不是作废
            assertNotTerminal(invoice, "作废");
            if (invoice.getPaymentStatus() != null
                    && (invoice.getPaymentStatus().isPaid() || invoice.getPaymentStatus().isPartiallyPaid())) {
                throw BusinessException.badRequest("已付款或部分付款的发票不能作废，请改用冲红，当前付款状态: "
                        + invoice.getPaymentStatus().getDescription());
            }
            invoice.setInvoiceStatus(InvoiceStatus.VOIDED);
            invoice.setNotes("作废原因: " + reason);
            invoice.setDeletedBy(voidedBy.toString());
            invoice.setDeletedAt(java.time.LocalDateTime.now());
            invoice.setDeleted(true);
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public Invoice creditInvoice(Long invoiceId, String reason, Long creditedBy) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice originalInvoice = optionalInvoice.get();
            // 冲红守卫（原先完全没有）：已冲红/已作废/已取消是终态。
            // 已冲红的发票再冲一次会重复生成红字发票（同一张原票冲两遍），金额重复挂账。
            assertNotTerminal(originalInvoice, "冲红");
            
            // 创建冲红发票
            Invoice creditInvoice = new Invoice();
            creditInvoice.setOriginalInvoiceId(originalInvoice.getId());
            creditInvoice.setInvoiceType(originalInvoice.getInvoiceType());
            creditInvoice.setCustomerId(originalInvoice.getCustomerId());
            creditInvoice.setCustomerName(originalInvoice.getCustomerName());
            creditInvoice.setCustomerTaxNumber(originalInvoice.getCustomerTaxNumber());
            creditInvoice.setCustomerAddress(originalInvoice.getCustomerAddress());
            creditInvoice.setCustomerPhone(originalInvoice.getCustomerPhone());
            creditInvoice.setCustomerBankAccount(originalInvoice.getCustomerBankAccount());
            creditInvoice.setSupplierId(originalInvoice.getSupplierId());
            creditInvoice.setSupplierName(originalInvoice.getSupplierName());
            creditInvoice.setSupplierTaxNumber(originalInvoice.getSupplierTaxNumber());
            creditInvoice.setSupplierAddress(originalInvoice.getSupplierAddress());
            creditInvoice.setSupplierPhone(originalInvoice.getSupplierPhone());
            creditInvoice.setSupplierBankAccount(originalInvoice.getSupplierBankAccount());
            creditInvoice.setSubtotalAmount(originalInvoice.getSubtotalAmount().negate());
            creditInvoice.setTaxAmount(originalInvoice.getTaxAmount().negate());
            creditInvoice.setDiscountAmount(originalInvoice.getDiscountAmount() != null ? 
                                          originalInvoice.getDiscountAmount().negate() : BigDecimal.ZERO);
            creditInvoice.setShippingAmount(originalInvoice.getShippingAmount() != null ? 
                                          originalInvoice.getShippingAmount().negate() : BigDecimal.ZERO);
            creditInvoice.setOtherAmount(originalInvoice.getOtherAmount() != null ? 
                                       originalInvoice.getOtherAmount().negate() : BigDecimal.ZERO);
            creditInvoice.setTotalAmount(originalInvoice.getTotalAmount().negate());
            creditInvoice.setInvoiceDate(LocalDate.now());
            creditInvoice.setDueDate(originalInvoice.getDueDate());
            creditInvoice.setIssuedBy(creditedBy);
            creditInvoice.setIssuedByName("系统");
            creditInvoice.setIssuedAt(java.time.LocalDateTime.now());
            creditInvoice.setInvoiceStatus(InvoiceStatus.CREDITED);
            creditInvoice.setPaymentStatus(PaymentStatus.PAID);
            creditInvoice.setIsCreditNote(true);
            creditInvoice.setCreditReason(reason);
            creditInvoice.setInvoiceNumber(generateInvoiceNumber());
            
            // 保存冲红发票
            Invoice savedCreditInvoice = invoiceRepository.save(creditInvoice);
            
            // 更新原发票状态
            originalInvoice.setInvoiceStatus(InvoiceStatus.CREDITED);
            originalInvoice.setNotes("已冲红，冲红发票ID: " + savedCreditInvoice.getId());
            invoiceRepository.save(originalInvoice);
            
            return savedCreditInvoice;
        }
        return null;
    }

    @Override
    public boolean sendInvoice(Long invoiceId, String sendMethod, Long sentBy) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            if (invoice.canSend()) {
                invoice.setSendMethod(sendMethod);
                invoice.setSentBy(sentBy);
                invoice.setSentAt(java.time.LocalDateTime.now());
                invoice.setSendStatus("SENT");
                invoice.setInvoiceStatus(InvoiceStatus.SENT);
                invoiceRepository.save(invoice);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean resendInvoice(Long invoiceId, String sendMethod, Long sentBy) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            invoice.setSendMethod(sendMethod);
            invoice.setSentBy(sentBy);
            invoice.setSentAt(java.time.LocalDateTime.now());
            invoice.setSendStatus("SENT");
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public byte[] downloadInvoiceDocument(Long invoiceId) {
        // 这里应该调用文档生成服务
        // 为了简化，返回空字节数组
        return new byte[0];
    }

    @Override
    public String generateInvoiceNumber() {
        // 格式: INV-YYYYMMDD-XXXXX (递增序列号)
        String number = bizNumberGeneratorService.nextInvoiceNo();
        return number.substring(0, 3) + "-" + number.substring(3, 11) + "-" + number.substring(11);
    }

    @Override
    public boolean validateInvoice(Invoice invoice) {
        return invoice.validate();
    }

    @Override
    public boolean checkInvoiceOverdue(Invoice invoice) {
        if (invoice.getDueDate() != null && invoice.getPaymentStatus() != PaymentStatus.PAID) {
            return LocalDate.now().isAfter(invoice.getDueDate());
        }
        return false;
    }

    @Override
    public BigDecimal calculateLateFee(Invoice invoice) {
        return calculateLateFee(invoice, new BigDecimal("0.0005")); // 默认日罚息率0.05%
    }

    @Override
    public BigDecimal calculateLateFee(Invoice invoice, BigDecimal dailyRate) {
        if (checkInvoiceOverdue(invoice)) {
            long overdueDays = java.time.temporal.ChronoUnit.DAYS.between(invoice.getDueDate(), LocalDate.now());
            BigDecimal lateFee = invoice.getUnpaidAmount()
                    .multiply(dailyRate)
                    .multiply(BigDecimal.valueOf(overdueDays));
            return lateFee.setScale(2, BigDecimal.ROUND_HALF_UP);
        }
        return BigDecimal.ZERO;
    }

    @Override
    public boolean updateOverdueStatus(Long invoiceId) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            if (checkInvoiceOverdue(invoice)) {
                invoice.setPaymentStatus(PaymentStatus.OVERDUE);
                invoice.setOverdueDays((int) java.time.temporal.ChronoUnit.DAYS.between(invoice.getDueDate(), LocalDate.now()));
                invoice.setLateFeeAmount(calculateLateFee(invoice));
                invoiceRepository.save(invoice);
                return true;
            }
        }
        return false;
    }

    @Override
    public int batchUpdateOverdueStatus() {
        return invoiceRepository.batchUpdateOverdueStatus();
    }

    @Override
    public String getInvoiceSummary(Long invoiceId) {
        Optional<Invoice> optionalInvoice = findOwnedInvoice(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            return String.format("发票[%s] - %s - 金额: ¥%.2f - 状态: %s",
                               invoice.getInvoiceNumber(),
                               invoice.getPartyDisplayName(),
                               invoice.getTotalAmount(),
                               invoice.getStatusDisplay());
        }
        return "发票不存在";
    }

    @Override
    public InvoiceStatistics getInvoiceStatistics(LocalDate startDate, LocalDate endDate) {
        List<Invoice> invoices;
        if (startDate == null && endDate == null) {
            invoices = getAllInvoices();
        } else {
            invoices = getInvoicesByDateRange(
                    startDate != null ? startDate : LocalDate.of(1970, 1, 1),
                    endDate != null ? endDate : LocalDate.now());
        }
        InvoiceStatistics statistics = new InvoiceStatistics();
        for (Invoice invoice : invoices) {
            statistics.addInvoice(invoice);
        }
        return statistics;
    }

    @Override
    public List<Invoice> searchInvoices(String keyword) {
        return invoiceRepository.searchInvoices(keyword);
    }

    @Override
    public byte[] exportInvoices(List<Long> invoiceIds, String format) {
        // 导出逻辑
        return new byte[0];
    }

    @Override
    public List<Invoice> batchGenerateInvoices(List<Long> applicationIds, Long issuedBy, String issuedByName) {
        // 批量生成发票逻辑
        return List.of();
    }

    @Override
    public boolean deleteInvoice(Long invoiceId, String deletedBy) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            invoice.softDelete(deletedBy);
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public boolean restoreInvoice(Long invoiceId) {
        Optional<Invoice> optionalInvoice = invoiceRepository.findById(invoiceId);
        if (optionalInvoice.isPresent()) {
            Invoice invoice = optionalInvoice.get();
            invoice.restore();
            invoiceRepository.save(invoice);
            return true;
        }
        return false;
    }

    @Override
    public boolean permanentlyDeleteInvoice(Long invoiceId) {
        invoiceRepository.deleteById(invoiceId);
        return true;
    }

    /** 终态（已取消/已冲红/已作废）发票不允许再做任何修改类动作 */
    private void assertNotTerminal(Invoice invoice, String action) {
        InvoiceStatus st = invoice.getInvoiceStatus();
        if (st == null) {
            return;
        }
        for (InvoiceStatus t : InvoiceStatus.getTerminalStatuses()) {
            if (t == st) {
                throw BusinessException.badRequest("发票当前状态不允许" + action + ": " + st.getChineseName());
            }
        }
    }
}
