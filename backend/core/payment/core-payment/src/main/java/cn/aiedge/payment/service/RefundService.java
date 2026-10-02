package cn.aiedge.payment.service;

import cn.aiedge.common.result.PageResult;
import cn.aiedge.payment.entity.RefundRequest;
import cn.aiedge.payment.entity.RefundRecord;

import java.math.BigDecimal;

/**
 * 退款服务接口
 */
public interface RefundService {

    /**
     * 创建退款请求
     * @param paymentId 支付请求ID
     * @param amount 退款金额
     * @param reason 退款原因
     * @return 退款请求
     */
    RefundRequest createRefund(Long paymentId, BigDecimal amount, String reason);

    /**
     * 由业务单据发起退款（无支付请求记录的场景，如商城订单的线下退款登记）。
     *
     * <p>为什么要这条通道：{@link #createRefund} 要求 paymentId，而业务侧（商城订单）在当前
     * 支付链路下**没有支付请求记录**（core-payment 的 createPayment 与各渠道实现均为桩），
     * 因此历史实现退化为「只改订单状态 + 把退款金额写进 remark」，退款在《退款管理》里查不到。
     * 本方法落一条带业务来源（bizType / bizId / bizNo）的退款请求，使退款可查、可对账。</p>
     *
     * <p>幂等保护：同一 (bizType, bizId) 下存在**未拒绝**的退款申请时抛业务异常，
     * 与迁移 V11.576.0 的部分唯一索引 {@code uk_refund_request_biz} 形成双重防线。</p>
     *
     * @param bizType 业务来源类型（如 {@code MALL_ORDER}）
     * @param bizId   业务来源单据ID
     * @param bizNo   业务来源单号（快照，可为空）
     * @param amount  退款金额（必须大于 0）
     * @param reason  退款原因
     */
    RefundRequest createRefundForBusiness(String bizType, Long bizId, String bizNo, BigDecimal amount, String reason);

    /**
     * 分页查询退款请求
     *
     * @param refundNo  退款单号 / 支付请求ID（模糊，可空）
     * @param startTime 退款（申请）日期起（可空）
     * @param endTime   退款（申请）日期止（可空）
     * @param channel   渠道（按支付记录渠道过滤，可空）
     */
    PageResult<RefundRequest> pageRefundRequest(Integer pageNum, Integer pageSize, Integer status, String refundNo,
                                                String startTime, String endTime, String channel);

    /**
     * 退款请求统计（后端聚合：待审批/已批准/已拒绝 笔数 + 退款金额合计）
     *
     * @return {total, pendingCount, approvedCount, rejectedCount, totalAmount}
     */
    java.util.Map<String, Object> statRefundRequest(String channel);

    /**
     * 查询退款请求详情
     */
    RefundRequest getRefundRequest(Long id);

    /**
     * 审批退款
     * @param id 退款请求ID
     * @param approved 是否批准
     * @param remark 审批备注
     */
    void approveRefund(Long id, boolean approved, String remark);


    /**
     * 分页查询退款记录
     */
    PageResult<RefundRecord> pageRefundRecord(Integer pageNum, Integer pageSize, String channel);
}