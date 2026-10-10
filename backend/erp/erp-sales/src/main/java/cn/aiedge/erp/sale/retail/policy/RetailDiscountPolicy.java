package cn.aiedge.erp.sale.retail.policy;

import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 零售优惠策略（服务端集中判定的口径载体）。
 *
 * <p>这些阈值**只在服务端使用**，前端不得据此自行放行或扣减。默认值刻意放宽以
 * 保持既有收银行为不变，需要收紧时由运维/管理员在配置中心覆盖：</p>
 * <ul>
 *   <li>{@code erp.retail.manual-discount.require-permission} 默认 false：手动折扣是否强制校验
 *       {@code sale:discount:edit} 权限码。开启前须先把该权限码授予收银角色，否则会被一律拒。</li>
 *   <li>{@code erp.retail.manual-discount.approval-threshold-rate} 默认 1.00：手动折扣率超过它
 *       即置「待审批」，结算被拦。</li>
 *   <li>{@code erp.retail.manual-discount.max-rate} 默认 1.00：手动折扣率硬上限，超过直接拒绝。</li>
 *   <li>{@code erp.retail.coupon.max-per-order} 默认 1：同一单允许使用的券张数上限（券互斥）。</li>
 * </ul>
 */
@Getter
@Component
public class RetailDiscountPolicy {

    /** 是否强制校验手动折扣权限码 */
    @Value("${erp.retail.manual-discount.require-permission:false}")
    private boolean requirePermission = false;

    /** 手动折扣免审批上限（占商品总额比例，0.10 = 10%） */
    @Value("${erp.retail.manual-discount.approval-threshold-rate:1.00}")
    private BigDecimal approvalThresholdRate = new BigDecimal("1.00");

    /** 手动折扣硬上限（占商品总额比例），超过直接拒绝 */
    @Value("${erp.retail.manual-discount.max-rate:1.00}")
    private BigDecimal maxRate = new BigDecimal("1.00");

    /** 同一单允许使用的券张数上限（券互斥口径） */
    @Value("${erp.retail.coupon.max-per-order:1}")
    private int maxCouponsPerOrder = 1;
}
