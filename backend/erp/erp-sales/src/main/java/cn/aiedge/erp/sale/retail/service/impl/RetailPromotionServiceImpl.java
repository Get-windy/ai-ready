package cn.aiedge.erp.sale.retail.service.impl;

import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.marketing.promotion.CartLine;
import cn.aiedge.erp.marketing.promotion.PromotionAllocation;
import cn.aiedge.erp.marketing.promotion.PromotionEngine;
import cn.aiedge.erp.marketing.promotion.PromotionRequest;
import cn.aiedge.erp.marketing.promotion.PromotionResult;
import cn.aiedge.erp.sale.retail.dto.RetailDiscountDetail;
import cn.aiedge.erp.sale.retail.dto.RetailPromoLine;
import cn.aiedge.erp.sale.retail.dto.RetailPromotionContext;
import cn.aiedge.erp.sale.retail.dto.RetailPromotionResult;
import cn.aiedge.erp.sale.retail.policy.RetailDiscountPolicy;
import cn.aiedge.erp.sale.retail.service.RetailPromotionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * {@link RetailPromotionService} 实现：撮合营销促销引擎 + 手动折扣策略，产出服务端唯一口径。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>促销活动与券的计算**委托** marketing 的 {@code PromotionEngine}（不重复造引擎，不新增促销表）；</li>
 *   <li>券互斥（一单最多 N 张）、手动折扣（权限/上限/审批）在**本服务**集中判定；</li>
 *   <li>券只要有未生效的，直接抛错，绝不静默剔除；</li>
 *   <li>促销引擎异常：无优惠意向时降级为「无优惠」并告警；有意向时必须报错，避免静默多收。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RetailPromotionServiceImpl implements RetailPromotionService {

    /** 手动折扣权限码（复用系统既有的「销售折扣修改」码，不新造权限） */
    public static final String MANUAL_DISCOUNT_PERMISSION = "sale:discount:edit";

    private static final String RULE_PROMOTION = "PROMOTION";
    private static final String RULE_COUPON = "COUPON";
    private static final String RULE_MANUAL = "MANUAL";
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final PromotionEngine promotionEngine;
    private final RetailDiscountPolicy policy;
    /** 权限判定走可注入组件（便于单测替换，不硬编码静态调用） */
    private final SecurityContext securityContext;

    @Override
    public RetailPromotionResult apply(RetailPromotionContext ctx) {
        // 无明细：无优惠可言
        if (ctx == null || ctx.getLines() == null || ctx.getLines().isEmpty()) {
            return RetailPromotionResult.empty();
        }
        BigDecimal orderAmount = ctx.getLines().stream()
                .map(RetailPromoLine::lineAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        RetailPromotionResult result = new RetailPromotionResult();

        // ── 1. 券互斥：服务端集中判定，一单至多 N 张 ──
        List<Long> couponIds = distinct(ctx.getCouponIds());
        if (couponIds.size() > policy.getMaxCouponsPerOrder()) {
            throw BusinessException.badRequest("同一零售单最多使用 " + policy.getMaxCouponsPerOrder()
                    + " 张优惠券（券互斥），本次提交 " + couponIds.size() + " 张");
        }

        // ── 2. 促销活动 + 券：委托营销促销引擎（服务端自动匹配 + 券有效性校验）──
        PromotionResult engine;
        try {
            engine = promotionEngine.evaluate(toEngineRequest(ctx, couponIds));
        } catch (RuntimeException e) {
            boolean hasIntent = !couponIds.isEmpty() || nz(ctx.getDirectDiscountIntent()).signum() > 0;
            if (hasIntent) {
                // 有意向却算不出来 → 明确报错，绝不静默把券/折扣丢掉后照常收银
                throw BusinessException.badRequest("优惠计算失败，本单未保存：" + e.getMessage());
            }
            // 无任何优惠意向：降级为无优惠（客户照原价付，不会多算优惠），仅告警
            log.error("零售促销引擎计算失败，本单按无优惠处理: tenantId={}", ctx.getTenantId(), e);
            return RetailPromotionResult.empty();
        }

        // 2.1 券必须全部被采纳，否则明确报错（不允许静默剔除）
        List<Long> rejected = couponIds.stream()
                .filter(id -> !engine.getAppliedCouponIds().contains(id))
                .toList();
        if (!rejected.isEmpty()) {
            String reason = engine.getSkipped().isEmpty()
                    ? "券不可用于本单" : String.join("；", engine.getSkipped());
            throw BusinessException.badRequest("优惠券未生效，本单未保存：" + reason);
        }

        result.setPromoDiscount(scale(engine.getPromoDiscount()));
        result.setCouponDiscount(scale(engine.getCouponDiscount()));
        result.getAppliedPromotionIds().addAll(engine.getAppliedPromotionIds());
        result.getAppliedCouponIds().addAll(engine.getAppliedCouponIds());
        result.getNotes().addAll(engine.getNotes());
        result.getSkipped().addAll(engine.getSkipped());
        for (PromotionAllocation a : engine.getAllocations()) {
            result.getDetails().add(toDetail(a));
        }

        // ── 3. 手动折扣：权限 + 上限 + 审批 ──
        applyManualDiscount(ctx, orderAmount, result);

        // ── 4. 合计封顶：三类优惠合计不得超过商品总额 ──
        BigDecimal total = result.totalDiscount();
        if (total.compareTo(orderAmount) > 0) {
            throw BusinessException.badRequest("优惠合计 " + total + " 超过商品金额 " + orderAmount + "，请调整优惠后重试");
        }
        return result;
    }

    // ═══════════ 手动折扣 ═══════════

    private void applyManualDiscount(RetailPromotionContext ctx, BigDecimal orderAmount, RetailPromotionResult result) {
        BigDecimal intent = nz(ctx.getDirectDiscountIntent()).setScale(2, RoundingMode.HALF_UP);
        if (intent.signum() <= 0) {
            return;
        }
        if (orderAmount.signum() <= 0) {
            throw BusinessException.badRequest("商品金额为 0，不允许手动折扣");
        }

        // 3.1 权限码
        if (policy.isRequirePermission() && !hasManualDiscountPermission()) {
            throw BusinessException.badRequest("无手动折扣权限（" + MANUAL_DISCOUNT_PERMISSION + "），请联系管理员授权");
        }

        // 3.2 硬上限（占商品总额比例）
        BigDecimal rate = intent.divide(orderAmount, 6, RoundingMode.HALF_UP);
        if (rate.compareTo(policy.getMaxRate()) > 0) {
            throw BusinessException.badRequest("手动折扣 " + intent.stripTrailingZeros().toPlainString()
                    + " 元（约占商品金额 " + pct(rate) + "）超过上限 "
                    + pct(policy.getMaxRate()) + "，请调整后重试");
        }

        // 3.3 超过免审批上限 → 置待审（金额仍按服务端结果入账，结算前需审批）
        boolean pending = rate.compareTo(policy.getApprovalThresholdRate()) > 0;
        if (pending) {
            result.setManualDiscountRequiresApproval(true);
            result.setApprovalReason("手动折扣 " + intent.stripTrailingZeros().toPlainString()
                    + " 元（约占商品金额 " + pct(rate) + "）超过免审批上限 "
                    + pct(policy.getApprovalThresholdRate()) + "，需审批后方可结算");
        }

        result.setDirectDiscount(intent);
        result.getDetails().add(new RetailDiscountDetail()
                .setRuleType(RULE_MANUAL)
                .setRuleName("手动折扣")
                .setPromoMode("让价")
                .setScopeType("ORDER")
                .setAmount(intent)
                .setSourceText(pending ? result.getApprovalReason() : "手动折扣（免审批上限内）"));
        result.getNotes().add("手动折扣 " + intent.stripTrailingZeros().toPlainString()
                + " 元" + (pending ? "（待审批）" : ""));
    }

    private boolean hasManualDiscountPermission() {
        try {
            return securityContext.hasPermission(MANUAL_DISCOUNT_PERMISSION);
        } catch (Exception e) {
            // 无会话/上下文异常一律视为无权限（收紧而非放宽）
            log.warn("手动折扣权限判定异常，按无权限处理: {}", e.getMessage());
            return false;
        }
    }

    // ═══════════ 引擎输入/输出转换 ═══════════

    private PromotionRequest toEngineRequest(RetailPromotionContext ctx, List<Long> couponIds) {
        PromotionRequest req = new PromotionRequest();
        req.setTenantId(ctx.getTenantId());
        req.setCustomerId(ctx.getCustomerId());
        req.setOrderDate(ctx.getOrderDate() != null ? ctx.getOrderDate() : LocalDate.now());
        req.setChannel(ctx.getChannel() != null ? ctx.getChannel() : "OFFLINE");
        req.setCouponIds(couponIds);
        // 改单时排除本单已核销的券占用（由调用方先回滚再重算）
        req.setExcludeOrderId(ctx.getOrderId());

        List<CartLine> lines = new ArrayList<>();
        for (RetailPromoLine l : ctx.getLines()) {
            CartLine line = new CartLine();
            line.setLineNo(l.getLineNo());
            line.setProductId(l.getProductId());
            line.setProductName(l.getProductName());
            line.setQuantity(l.getQuantity());
            line.setUnitPrice(l.getUnitPrice());
            lines.add(line);
        }
        req.setLines(lines);
        return req;
    }

    private RetailDiscountDetail toDetail(PromotionAllocation a) {
        boolean coupon = a.getCouponId() != null;
        return new RetailDiscountDetail()
                .setRuleType(coupon ? RULE_COUPON : RULE_PROMOTION)
                .setRuleId(coupon ? a.getCouponId() : a.getPromotionId())
                .setRuleName(coupon ? a.getCouponCode() : a.getPromotionName())
                .setPromoMode(a.getPromoMode())
                .setScopeType(a.getScopeType())
                .setLineNo(a.getLineNo())
                .setProductId(a.getProductId())
                .setAmount(scale(nz(a.getDiscountAmount())))
                .setCouponId(a.getCouponId())
                .setCouponCode(a.getCouponCode())
                .setSourceText(a.getRemark())
                .setRemark(a.getRemark());
    }

    // ═══════════ 工具 ═══════════

    /** 去重且保序（券 id 列表） */
    private static List<Long> distinct(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return new ArrayList<>(new LinkedHashSet<>(ids));
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static BigDecimal scale(BigDecimal v) {
        return nz(v).setScale(2, RoundingMode.HALF_UP);
    }

    private static String pct(BigDecimal rate) {
        return nz(rate).multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "%";
    }
}
