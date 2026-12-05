package cn.aiedge.base.event;

import java.math.BigDecimal;

/**
 * 业务单据退款完成事件（线下退款经人工核销、审批通过即视为完成）。
 *
 * <p>由 core-payment 在退款完成时发布；业务模块（如伙伴佣金）监听后做冲回，
 * 避免 core-payment 反向依赖具体业务模块。</p>
 *
 * @param bizType 业务来源类型（如 TENANT_PLAN）
 * @param bizId   业务单据 ID
 * @param bizNo   业务单号快照
 * @param amount  退款金额（元）
 */
public record BusinessRefundCompletedEvent(String bizType, Long bizId, String bizNo, BigDecimal amount) {
}
