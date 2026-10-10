package cn.aiedge.erp.sale.retail.dto;

import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 零售优惠计算结果（服务端权威口径）。
 *
 * <p>三类优惠的金额**一律以本对象为准**，前端传入的 directDiscount / couponDiscount /
 * promoDiscount 只作意向，不一致时以本对象覆盖并记录差异。</p>
 */
@Data
@Accessors(chain = true)
public class RetailPromotionResult {

    /** 促销活动优惠合计（服务端自动匹配满减/折扣/特价） */
    private BigDecimal promoDiscount = BigDecimal.ZERO;
    /** 优惠券抵扣合计（服务端校验有效性/门槛/互斥后的结果） */
    private BigDecimal couponDiscount = BigDecimal.ZERO;
    /** 手动折扣（让价）金额 */
    private BigDecimal directDiscount = BigDecimal.ZERO;

    /** 命中并已采纳的活动 id */
    private List<Long> appliedPromotionIds = new ArrayList<>();
    /** 命中并已采纳、待核销的券 id */
    private List<Long> appliedCouponIds = new ArrayList<>();
    /** 优惠明细（溯源快照，一项优惠 × 一个商品行 = 一条） */
    private List<RetailDiscountDetail> details = new ArrayList<>();
    /** 已生效说明 */
    private List<String> notes = new ArrayList<>();
    /** 被跳过/未生效原因（排障与提示） */
    private List<String> skipped = new ArrayList<>();

    /** 手动折扣是否需要审批（超过免审批上限且未超硬上限时为 true） */
    private boolean manualDiscountRequiresApproval;
    /** 需审批原因 */
    private String approvalReason;

    /** 优惠合计 = 促销 + 券 + 手动折扣 */
    public BigDecimal totalDiscount() {
        return nz(promoDiscount).add(nz(couponDiscount)).add(nz(directDiscount));
    }

    public static RetailPromotionResult empty() {
        return new RetailPromotionResult();
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
