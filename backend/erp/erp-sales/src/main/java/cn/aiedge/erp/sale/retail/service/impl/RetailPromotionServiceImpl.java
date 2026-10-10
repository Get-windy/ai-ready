package cn.aiedge.erp.sale.retail.service.impl;

import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.marketing.entity.CouponTemplate;
import cn.aiedge.erp.marketing.entity.LoyaltyCoupon;
import cn.aiedge.erp.marketing.entity.PromoActivity;
import cn.aiedge.erp.marketing.mapper.PromoActivityMapper;
import cn.aiedge.erp.marketing.promotion.CartLine;
import cn.aiedge.erp.marketing.promotion.PromotionAllocation;
import cn.aiedge.erp.marketing.promotion.PromotionEngine;
import cn.aiedge.erp.marketing.promotion.PromotionRequest;
import cn.aiedge.erp.marketing.promotion.PromotionResult;
import cn.aiedge.erp.marketing.service.CouponTemplateService;
import cn.aiedge.erp.marketing.service.LoyaltyCouponService;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.sale.retail.dto.RetailAvailableCoupon;
import cn.aiedge.erp.sale.retail.dto.RetailAvailablePromotion;
import cn.aiedge.erp.sale.retail.dto.RetailDiscountDetail;
import cn.aiedge.erp.sale.retail.dto.RetailPromoAvailability;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
    /** 服务端唯一取价入口（可用优惠查询须与结算用同一权威价，否则门槛判定会漂移） */
    private final PricingService pricingService;
    /** 客户名下券候选池（只读查询，可用性判定仍由促销引擎完成） */
    private final LoyaltyCouponService loyaltyCouponService;
    /** 券模板（展示券名/类型/门槛文案；门槛是否满足由促销引擎判定） */
    private final CouponTemplateService couponTemplateService;
    /** 活动配置（回显活动名称/模式/门槛；不参与判定） */
    private final PromoActivityMapper promoActivityMapper;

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

    // ═══════════ 可用优惠查询（只读，与结算同源） ═══════════

    @Override
    public RetailPromoAvailability queryAvailable(RetailPromotionContext ctx) {
        RetailPromoAvailability out = new RetailPromoAvailability()
                .setMaxCouponsPerOrder(policy.getMaxCouponsPerOrder());
        if (ctx == null || ctx.getLines() == null || ctx.getLines().isEmpty()) {
            out.setSummary("请先录入商品明细，再查询可用优惠");
            return out;
        }

        // 与结算同口径：先用定价服务解析权威单价，再交给同一个促销引擎试算
        RetailPromotionContext priced = withServerPrices(ctx);

        // ── 1. 促销活动：不带券试算一次，取引擎在当前明细下自动命中的活动 ──
        PromotionResult base;
        try {
            base = promotionEngine.preview(toEngineRequest(priced, List.of()));
        } catch (RuntimeException e) {
            // 查询失败必须显式报错，绝不返回「无优惠」误导收银员按原价收银
            throw BusinessException.badRequest("可用优惠查询失败：" + e.getMessage());
        }
        out.getNotes().addAll(base.getNotes());
        out.getSkipped().addAll(base.getSkipped());
        out.setPromotions(toAvailablePromotions(base));

        // ── 2. 券：候选 = 客户名下 UNUSED 券 ∪ 本次已选券 ──
        //    已选券即使已用/过期也纳入，以便给出明确原因而不是静默消失
        List<Long> selected = distinct(ctx.getCouponIds());
        Map<Long, LoyaltyCoupon> candidates = new LinkedHashMap<>();
        if (ctx.getCustomerId() != null) {
            for (LoyaltyCoupon c : safeCoupons(loyaltyCouponService.listAvailable(ctx.getCustomerId()))) {
                if (c != null && c.getId() != null) {
                    candidates.putIfAbsent(c.getId(), c);
                }
            }
        }
        for (Long id : selected) {
            if (id == null || candidates.containsKey(id)) {
                continue;
            }
            LoyaltyCoupon c = loyaltyCouponService.getById(id);
            if (c != null) {
                candidates.putIfAbsent(id, c);
            }
        }
        if (selected.size() > policy.getMaxCouponsPerOrder()) {
            out.getSkipped().add("同一零售单最多使用 " + policy.getMaxCouponsPerOrder()
                    + " 张优惠券（券互斥），本次已选 " + selected.size() + " 张");
        }

        Map<Long, CouponTemplate> templateCache = new LinkedHashMap<>();
        for (LoyaltyCoupon c : candidates.values()) {
            out.getCoupons().add(evaluateCoupon(priced, c, templateCache));
        }

        long usableCount = out.getCoupons().stream().filter(RetailAvailableCoupon::isUsable).count();
        if (out.getPromotions().isEmpty() && usableCount == 0) {
            out.setSummary("当前明细暂无可用优惠");
        } else {
            out.setSummary("命中活动 " + out.getPromotions().size() + " 项、可用券 " + usableCount
                    + " 张（金额为试算值，以结算重算为准）");
        }
        return out;
    }

    /**
     * 逐张券单独试算：把该券作为唯一意向交给**同一个**促销引擎，回读引擎结论。
     *
     * <p>与默认「一单一张券」的结算路径完全一致（结算也是对同一张券 + 同一批明细调一次引擎），
     * 故可用性/金额必然同源。若策略将来放宽 {@code maxCouponsPerOrder}，多张券的叠加仍以结算为准。</p>
     */
    private RetailAvailableCoupon evaluateCoupon(RetailPromotionContext ctx, LoyaltyCoupon coupon,
                                                 Map<Long, CouponTemplate> templateCache) {
        RetailAvailableCoupon out = new RetailAvailableCoupon()
                .setCouponId(coupon.getId())
                .setCouponCode(coupon.getCode())
                .setExpirationDate(coupon.getExpirationDate())
                .setDiscountAmount(BigDecimal.ZERO);

        CouponTemplate tpl = null;
        if (coupon.getTemplateId() != null) {
            tpl = templateCache.computeIfAbsent(coupon.getTemplateId(), couponTemplateService::getById);
        }
        if (tpl != null) {
            out.setCouponName(tpl.getCouponName()).setCouponType(tpl.getCouponType())
                    .setThresholdAmount(displayThreshold(tpl.getUseRule()));
        } else {
            out.setThresholdAmount(BigDecimal.ZERO);
        }

        try {
            PromotionResult single = promotionEngine.preview(toEngineRequest(ctx, List.of(coupon.getId())));
            boolean applied = single.getAppliedCouponIds().contains(coupon.getId());
            out.setUsable(applied);
            if (applied) {
                BigDecimal amount = single.getAllocations().stream()
                        .filter(a -> Objects.equals(a.getCouponId(), coupon.getId()))
                        .map(a -> nz(a.getDiscountAmount()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                if (amount.signum() <= 0) {
                    amount = nz(single.getCouponDiscount());
                }
                out.setDiscountAmount(scale(amount));
                out.setReason(out.getThresholdAmount().signum() > 0
                        ? "满 " + out.getThresholdAmount().stripTrailingZeros().toPlainString() + " 元可用"
                        : "无门槛可用");
            } else {
                out.setReason(couponRejectReason(single, coupon));
            }
        } catch (RuntimeException e) {
            // 引擎异常 = 无法确认该券可用：按不可用返回并给出明确原因，绝不静默当作可用
            out.setUsable(false).setReason("校验失败：" + e.getMessage());
        }
        return out;
    }

    /** 从引擎跳过原因中原样取回与本次券相关的一条（前端不得改写引擎口径） */
    private String couponRejectReason(PromotionResult engine, LoyaltyCoupon coupon) {
        if (engine.getSkipped().isEmpty()) {
            return "券不可用于本单";
        }
        String code = coupon.getCode();
        return engine.getSkipped().stream()
                .filter(s -> code != null && s.contains(code))
                .findFirst()
                .orElse(engine.getSkipped().get(0));
    }

    /** 活动回显：按引擎已命中的活动 id 聚合分摊额，并补充名称/模式/门槛（不参与判定） */
    private List<RetailAvailablePromotion> toAvailablePromotions(PromotionResult engine) {
        List<Long> ids = engine.getAppliedPromotionIds();
        List<RetailAvailablePromotion> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            Long id = ids.get(i);
            BigDecimal amount = engine.getAllocations().stream()
                    .filter(a -> Objects.equals(a.getPromotionId(), id))
                    .map(a -> nz(a.getDiscountAmount()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            RetailAvailablePromotion p = new RetailAvailablePromotion()
                    .setPromotionId(id)
                    .setThresholdAmount(BigDecimal.ZERO)
                    .setDiscountAmount(scale(amount));
            engine.getAllocations().stream()
                    .filter(a -> Objects.equals(a.getPromotionId(), id))
                    .findFirst()
                    .ifPresent(a -> p.setPromotionName(a.getPromotionName()).setPromoMode(a.getPromoMode()));
            PromoActivity act = promoActivityMapper.selectById(id);
            if (act != null) {
                if (p.getPromotionName() == null) p.setPromotionName(act.getName());
                if (p.getPromoMode() == null) p.setPromoMode(act.getPromoMode());
                p.setThresholdAmount(scale(nz(act.getMinAmount())));
            }
            if (i < engine.getNotes().size()) {
                p.setSourceText(engine.getNotes().get(i));
            }
            out.add(p);
        }
        return out;
    }

    /** 重建上下文：逐行用定价服务解析权威单价（解析不到则保留原值，与结算同一回退口径） */
    private RetailPromotionContext withServerPrices(RetailPromotionContext ctx) {
        RetailPromotionContext priced = new RetailPromotionContext();
        priced.setTenantId(ctx.getTenantId());
        priced.setOrderId(ctx.getOrderId());
        priced.setCustomerId(ctx.getCustomerId());
        priced.setWarehouseId(ctx.getWarehouseId());
        priced.setRegion(ctx.getRegion());
        priced.setOrderDate(ctx.getOrderDate());
        priced.setChannel(ctx.getChannel());
        priced.setCouponIds(ctx.getCouponIds());
        priced.setIntendedPromotionIds(ctx.getIntendedPromotionIds());
        priced.setDirectDiscountIntent(ctx.getDirectDiscountIntent());

        List<RetailPromoLine> lines = new ArrayList<>();
        int fallbackNo = 1;
        for (RetailPromoLine l : ctx.getLines()) {
            BigDecimal price = l.getUnitPrice();
            if (l.getProductId() != null) {
                try {
                    PricingResult pr = pricingService.resolve(l.getProductId(), ctx.getCustomerId(),
                            "RETAIL", l.getQuantity(), null);
                    if (pr != null && pr.resolved()) {
                        price = pr.price();
                    }
                } catch (Exception e) {
                    log.warn("可用优惠查询取价失败，保留前端单价: productId={}, error={}",
                            l.getProductId(), e.getMessage());
                }
            }
            lines.add(new RetailPromoLine()
                    .setLineNo(l.getLineNo() != null ? l.getLineNo() : fallbackNo)
                    .setProductId(l.getProductId())
                    .setProductName(l.getProductName())
                    .setQuantity(l.getQuantity())
                    .setUnitPrice(price));
            fallbackNo++;
        }
        priced.setLines(lines);
        return priced;
    }

    /** 使用规则 → 门槛金额（**仅用于展示**；门槛是否满足一律由促销引擎判定） */
    private static BigDecimal displayThreshold(String useRule) {
        if (useRule == null || useRule.isBlank() || "UNLIMITED".equals(useRule)) {
            return BigDecimal.ZERO;
        }
        String num = useRule.startsWith("FULL_") ? useRule.substring(5) : useRule;
        try {
            return new BigDecimal(num).setScale(2, RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static List<LoyaltyCoupon> safeCoupons(List<LoyaltyCoupon> v) {
        return v == null ? List.of() : v;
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
