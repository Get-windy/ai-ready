package cn.aiedge.erp.payment.service;

import cn.aiedge.erp.payment.entity.Payment;
import cn.aiedge.erp.payment.entity.PaymentItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;

import java.math.BigDecimal;
import java.util.List;

public interface PaymentService extends IService<Payment> {

    Payment getByPaymentNo(String paymentNo);

    /**
     * 付款单多条件分页（按单据 tab）
     */
    Page<Payment> pageList(String keyword, Long supplierId, Long orderId, Integer status, String sourceType,
                           String startDate, String endDate, String supplierName, String handlerName,
                           String departmentName, String creatorName, String bookkeeperName, String remark,
                           String statuses, String paymentNo, String orderNo, String deliveryNo,
                           String paymentAccount1, String paymentAccount2,
                           int pageNum, int pageSize);

    /**
     * 付款明细分页（按明细 tab）
     */
    Page<cn.aiedge.erp.payment.dto.PaymentItemDetailVO> pageDetail(Long paymentId, Long supplierId, String keyword,
                                                                   Integer status, String tradeUnit, String sourceHandler,
                                                                   String settlementNo, String startDate, String endDate,
                                                                   int pageNum, int pageSize);

    /**
     * 生成付款单号（FKD- 前缀）
     */
    String nextNo();

    List<Payment> exportList(String keyword, Long supplierId, Long orderId, Integer status);

    List<Payment> listBySupplierId(Long supplierId);

    List<Payment> listByOrderId(Long orderId);

    String generatePaymentNo();

    Payment createPayment(Payment payment, List<PaymentItem> items);

    Payment createFromOrder(Long orderId);

    Payment createFromInvoice(Long invoiceId);

    Payment updatePayment(Long paymentId, Payment payment, List<PaymentItem> items);

    Payment submitForApproval(Long paymentId);

    Payment approve(Long paymentId, Long approverId, String note);

    Payment reject(Long paymentId, String reason);

    Payment startVerify(Long paymentId);

    PaymentItem verifyItem(Long itemId, BigDecimal verifyAmount);

    Payment completeVerify(Long paymentId);

    Payment complete(Long paymentId);

    Payment cancel(Long paymentId, String reason);

    void calculateTotals(Long paymentId);

    /**
     * 核销付款单
     * @param paymentId 付款单ID
     * @param amount 核销金额
     */
    Payment writeOff(Long paymentId, BigDecimal amount);

    List<PaymentItem> getItems(Long paymentId);

    PaymentItem addItem(Long paymentId, PaymentItem item);

    void removeItem(Long itemId);

    /**
     * 批量删除付款单（逐个校验状态：仅草稿可删，并级联软删明细，同一事务）。
     * Controller 原先直接 removeBatchByIds，已审批/已核销单据也能被删且明细不级联。
     *
     * @return 是否有单据被删除（空集合返回 false，与 MyBatis-Plus 原行为一致）
     */
    boolean deletePayments(java.util.List<Long> ids);
}