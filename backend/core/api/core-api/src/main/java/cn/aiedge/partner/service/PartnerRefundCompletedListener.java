package cn.aiedge.partner.service;

import cn.aiedge.base.event.BusinessRefundCompletedEvent;
import cn.aiedge.tenant.mapper.TenantPlanOrderMapper;
import cn.aiedge.tenant.model.TenantPlanOrder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 业务退款完成 → 伙伴佣金冲回。
 *
 * <p>退款一律走人工核销（{@code RefundServiceImpl#approveRefund}），审批通过即视为完成，
 * core-payment 发布 {@link BusinessRefundCompletedEvent}。本监听器把套餐订单置「已退款」
 * 并冲回对应佣金。佣金失败不能影响退款本身，因此整体 try-catch 并记 error 日志。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PartnerRefundCompletedListener {

    private static final String BIZ_TYPE = "TENANT_PLAN";

    private final TenantPlanOrderMapper planOrderMapper;
    private final PartnerCommissionService commissionService;

    @EventListener
    public void onRefundCompleted(BusinessRefundCompletedEvent event) {
        if (event == null || !BIZ_TYPE.equalsIgnoreCase(event.bizType()) || event.bizId() == null) {
            return;
        }
        try {
            TenantPlanOrder order = planOrderMapper.selectByIdIgnoreTenant(event.bizId());
            if (order == null) {
                log.warn("退款完成事件未找到套餐订单: orderId={}", event.bizId());
                return;
            }
            if (order.getStatus() == null || order.getStatus() != 5) {
                String remark = (order.getRemark() == null ? "" : order.getRemark() + "；")
                        + "退款完成：" + (event.bizNo() == null ? order.getOrderNo() : event.bizNo());
                planOrderMapper.updateStatusIgnoreTenant(order.getId(), 5, remark);
            }
            commissionService.reverseForOrder(order.getId(),
                    "租户套餐退款冲回：" + (event.bizNo() == null ? order.getOrderNo() : event.bizNo()));
        } catch (Exception e) {
            log.error("伙伴佣金退款冲回失败: orderId={}, bizNo={}", event.bizId(), event.bizNo(), e);
        }
    }
}
