package cn.aiedge.erp.sale.retail.service.impl;

import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.marketing.entity.CouponTemplate;
import cn.aiedge.erp.marketing.entity.LoyaltyCoupon;
import cn.aiedge.erp.marketing.entity.PromoActivity;
import cn.aiedge.erp.marketing.mapper.CouponTemplateMapper;
import cn.aiedge.erp.marketing.mapper.LoyaltyCouponMapper;
import cn.aiedge.erp.marketing.mapper.PromoActivityMapper;
import cn.aiedge.erp.marketing.promotion.PromotionEngineImpl;
import cn.aiedge.erp.marketing.service.CouponTemplateService;
import cn.aiedge.erp.marketing.service.LoyaltyCouponService;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.sale.retail.dto.RetailAvailableCoupon;
import cn.aiedge.erp.sale.retail.dto.RetailPromoAvailability;
import cn.aiedge.erp.sale.retail.dto.RetailPromoLine;
import cn.aiedge.erp.sale.retail.dto.RetailPromotionContext;
import cn.aiedge.erp.sale.retail.dto.RetailPromotionResult;
import cn.aiedge.erp.sale.retail.policy.RetailDiscountPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * D2：零售优惠服务端化的核心口径测试。
 *
 * <p>这里**不 mock 促销引擎**，而是注入真实的 {@link PromotionEngineImpl}（仅 mock 其 Mapper），
 * 因此「满减门槛是否含等于」「券已用/过期是否被拦」由真实业务逻辑判定，
 * 一旦阈值比较符或券校验被改坏，下面的断言就会变红。</p>
 */
@ExtendWith(MockitoExtension.class)
class RetailPromotionServiceImplTest {

    @Mock
    private PromoActivityMapper promoActivityMapper;
    @Mock
    private LoyaltyCouponMapper loyaltyCouponMapper;
    @Mock
    private CouponTemplateMapper couponTemplateMapper;
    @Mock
    private SecurityContext securityContext;
    @Mock
    private PricingService pricingService;
    @Mock
    private LoyaltyCouponService loyaltyCouponService;
    @Mock
    private CouponTemplateService couponTemplateService;

    private RetailDiscountPolicy policy;
    private RetailPromotionServiceImpl service;

    @BeforeEach
    void setUp() {
        policy = new RetailDiscountPolicy();
        PromotionEngineImpl engine = new PromotionEngineImpl(promoActivityMapper, loyaltyCouponMapper, couponTemplateMapper);
        service = new RetailPromotionServiceImpl(engine, policy, securityContext,
                pricingService, loyaltyCouponService, couponTemplateService, promoActivityMapper);
    }

    // ═══════════════ 满减门槛边界 ═══════════════

    @Test
    @DisplayName("满减：订单金额刚好达到门槛（100）→ 命中减 10")
    void fullReductionAtThresholdShouldApply() {
        when(promoActivityMapper.selectList(any())).thenReturn(List.of(orderFullReduction("满100减10", "100", "10")));

        RetailPromotionResult r = service.apply(ctxWithLine("100", null, null));

        assertThat(r.getPromoDiscount()).isEqualByComparingTo("10.00");
        assertThat(r.getAppliedPromotionIds()).containsExactly(1L);
        assertThat(r.getDetails()).isNotEmpty();
    }

    @Test
    @DisplayName("满减：差一分未达标（99.99）→ 不命中、优惠为 0 且给出跳过原因")
    void fullReductionBelowThresholdShouldNotApply() {
        when(promoActivityMapper.selectList(any())).thenReturn(List.of(orderFullReduction("满100减10", "100", "10")));

        RetailPromotionResult r = service.apply(ctxWithLine("99.99", null, null));

        assertThat(r.getPromoDiscount()).isEqualByComparingTo("0.00");
        assertThat(r.getAppliedPromotionIds()).isEmpty();
        assertThat(r.getSkipped()).anyMatch(s -> s.contains("未达门槛"));
    }

    // ═══════════════ 券 ═══════════════

    @Test
    @DisplayName("券互斥：一单提交 2 张券（上限 1）→ 明确报错，不静默剔除")
    void multipleCouponsShouldBeRejected() {
        RetailPromotionContext ctx = ctxWithLine("100", null, null);
        ctx.setCouponIds(List.of(1L, 2L));

        assertThatThrownBy(() -> service.apply(ctx))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("最多使用 1 张");
    }

    @Test
    @DisplayName("券已用：状态 USED → 本单拒绝（明确报错），不得照常核销")
    void usedCouponShouldBeRejected() {
        LoyaltyCoupon used = coupon(1L, "USED", "15", null);
        when(loyaltyCouponMapper.selectById(1L)).thenReturn(used);
        RetailPromotionContext ctx = ctxWithLine("100", null, null);
        ctx.setCouponIds(List.of(1L));

        assertThatThrownBy(() -> service.apply(ctx))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未生效");
    }

    @Test
    @DisplayName("券过期：有效期已过 → 本单拒绝并回传过期原因")
    void expiredCouponShouldBeRejected() {
        LoyaltyCoupon expired = coupon(1L, "UNUSED", "15", LocalDateTime.now().minusDays(1));
        when(loyaltyCouponMapper.selectById(1L)).thenReturn(expired);
        RetailPromotionContext ctx = ctxWithLine("100", null, null);
        ctx.setCouponIds(List.of(1L));

        assertThatThrownBy(() -> service.apply(ctx))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("过期");
    }

    @Test
    @DisplayName("券可用（正面）：未使用、未过期、归属本人 → 抵扣面值 15")
    void validCouponShouldApply() {
        LoyaltyCoupon ok = coupon(1L, "UNUSED", "15", null);
        ok.setPartnerId(100L);
        when(loyaltyCouponMapper.selectById(1L)).thenReturn(ok);

        RetailPromotionContext ctx = ctxWithLine("100", null, 100L);
        ctx.setCouponIds(List.of(1L));

        RetailPromotionResult r = service.apply(ctx);

        assertThat(r.getCouponDiscount()).isEqualByComparingTo("15.00");
        assertThat(r.getAppliedCouponIds()).containsExactly(1L);
    }

    // ═══════════════ 手动折扣：权限 + 上限 + 审批 ═══════════════

    @Test
    @DisplayName("手动折扣：25 元 / 100 元（25%）超过硬上限 20% → 明确拒绝")
    void manualDiscountOverMaxRateShouldBeRejected() {
        ReflectionTestUtils.setField(policy, "maxRate", new BigDecimal("0.20"));
        ReflectionTestUtils.setField(policy, "approvalThresholdRate", new BigDecimal("0.10"));

        RetailPromotionContext ctx = ctxWithLine("100", new BigDecimal("25"), null);

        assertThatThrownBy(() -> service.apply(ctx))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("超过上限");
    }

    @Test
    @DisplayName("手动折扣：15 元 / 100 元（15%）超过免审批上限 10% → 置待审、金额仍入账")
    void manualDiscountOverApprovalThresholdShouldPending() {
        ReflectionTestUtils.setField(policy, "maxRate", new BigDecimal("0.20"));
        ReflectionTestUtils.setField(policy, "approvalThresholdRate", new BigDecimal("0.10"));

        RetailPromotionResult r = service.apply(ctxWithLine("100", new BigDecimal("15"), null));

        assertThat(r.isManualDiscountRequiresApproval()).isTrue();
        assertThat(r.getApprovalReason()).contains("需审批");
        assertThat(r.getDirectDiscount()).isEqualByComparingTo("15.00");
    }

    @Test
    @DisplayName("手动折扣：5 元 / 100 元（5%）在免审批上限内 → 直接生效、不置待审")
    void manualDiscountWithinThresholdShouldApplyDirectly() {
        ReflectionTestUtils.setField(policy, "maxRate", new BigDecimal("0.20"));
        ReflectionTestUtils.setField(policy, "approvalThresholdRate", new BigDecimal("0.10"));

        RetailPromotionResult r = service.apply(ctxWithLine("100", new BigDecimal("5"), null));

        assertThat(r.isManualDiscountRequiresApproval()).isFalse();
        assertThat(r.getDirectDiscount()).isEqualByComparingTo("5.00");
    }

    @Test
    @DisplayName("手动折扣权限：开启强制校验且无权限 → 拒绝")
    void manualDiscountWithoutPermissionShouldBeRejected() {
        ReflectionTestUtils.setField(policy, "requirePermission", true);
        when(securityContext.hasPermission(eq("sale:discount:edit"))).thenReturn(false);

        RetailPromotionContext ctx = ctxWithLine("100", new BigDecimal("5"), null);

        assertThatThrownBy(() -> service.apply(ctx))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无手动折扣权限");
    }

    // ═══════════════ 可用优惠查询：与结算同源 ═══════════════
    //
    // 下面每组都同时跑「查询侧 queryAvailable」与「结算侧 apply」，断言两者对**同一张券/同一个活动**
    // 得出同一结论。这样一旦有人把券校验从引擎里挪走或另写一套，查询侧与结算侧就会有一个变红。

    @Test
    @DisplayName("同源：同一张过期券在查询侧与结算侧都不通过（原因取自引擎原文）")
    void expiredCouponShouldFailOnBothSides() {
        LoyaltyCoupon expired = coupon(1L, "UNUSED", "15", LocalDateTime.now().minusDays(1));
        expired.setPartnerId(100L);
        // 查询侧候选来自「已选券」的按 id 回查；结算侧引擎也按 id 回查
        when(loyaltyCouponService.getById(1L)).thenReturn(expired);
        when(loyaltyCouponMapper.selectById(1L)).thenReturn(expired);

        RetailPromotionContext ctx = ctxWithLine("100", null, 100L);
        ctx.setCouponIds(List.of(1L));

        RetailAvailableCoupon c = firstCoupon(service.queryAvailable(ctx), 1L);
        assertThat(c.isUsable()).isFalse();
        assertThat(c.getReason()).contains("过期");  // 「已过期」是引擎 validateCoupon 给出的原文

        assertThatThrownBy(() -> service.apply(ctx))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("过期");
    }

    @Test
    @DisplayName("同源：同一张已用券在查询侧标记不可用、结算侧明确拒绝")
    void usedCouponShouldFailOnBothSides() {
        LoyaltyCoupon used = coupon(3L, "USED", "15", null);
        used.setPartnerId(100L);
        when(loyaltyCouponService.getById(3L)).thenReturn(used);
        when(loyaltyCouponMapper.selectById(3L)).thenReturn(used);

        RetailPromotionContext ctx = ctxWithLine("100", null, 100L);
        ctx.setCouponIds(List.of(3L));

        RetailAvailableCoupon c = firstCoupon(service.queryAvailable(ctx), 3L);
        assertThat(c.isUsable()).isFalse();
        assertThat(c.getReason()).contains("状态不可用");

        assertThatThrownBy(() -> service.apply(ctx))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未生效");
    }

    @Test
    @DisplayName("同源：同一张券查询侧可减 15，与结算侧券优惠完全一致（且带门槛文案）")
    void usableCouponAmountShouldMatchSettlement() {
        LoyaltyCoupon ok = coupon(1L, "UNUSED", "15", null);
        ok.setPartnerId(100L);
        when(loyaltyCouponService.listAvailable(100L)).thenReturn(List.of(ok));
        when(loyaltyCouponMapper.selectById(1L)).thenReturn(ok);

        RetailPromotionContext ctx = ctxWithLine("100", null, 100L);
        ctx.setCouponIds(List.of(1L));

        RetailAvailableCoupon c = firstCoupon(service.queryAvailable(ctx), 1L);
        assertThat(c.isUsable()).isTrue();
        assertThat(c.getThresholdAmount()).isEqualByComparingTo("0");
        assertThat(c.getReason()).contains("无门槛");

        RetailPromotionResult settled = service.apply(ctx);
        assertThat(settled.getCouponDiscount()).isEqualByComparingTo("15.00");
        assertThat(c.getDiscountAmount()).isEqualByComparingTo(settled.getCouponDiscount());
    }

    @Test
    @DisplayName("同源：未达门槛的券查询侧不可用（原因含门槛）、结算侧一并拒绝")
    void belowThresholdCouponShouldFailOnBothSides() {
        CouponTemplate tpl = new CouponTemplate();
        tpl.setId(9L);
        tpl.setCouponName("满 200 减 20");
        tpl.setCouponType("FULL_CUT");
        tpl.setUseRule("FULL_200");
        tpl.setOfflineEnabled(1);
        tpl.setStatus("NORMAL");

        LoyaltyCoupon below = coupon(2L, "UNUSED", "20", null);
        below.setPartnerId(100L);
        below.setTemplateId(9L);
        when(loyaltyCouponService.listAvailable(100L)).thenReturn(List.of(below));
        when(loyaltyCouponMapper.selectById(2L)).thenReturn(below);
        // 查询侧展示门槛读 service；判定同一门槛读引擎自己的 mapper —— 两处都指向同一模板
        when(couponTemplateService.getById(9L)).thenReturn(tpl);
        when(couponTemplateMapper.selectById(9L)).thenReturn(tpl);

        RetailPromotionContext ctx = ctxWithLine("100", null, 100L);
        ctx.setCouponIds(List.of(2L));

        RetailAvailableCoupon c = firstCoupon(service.queryAvailable(ctx), 2L);
        assertThat(c.isUsable()).isFalse();
        assertThat(c.getThresholdAmount()).isEqualByComparingTo("200");  // 展示门槛
        assertThat(c.getReason()).contains("未达使用门槛");              // 判定原因来自引擎

        assertThatThrownBy(() -> service.apply(ctx))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未达使用门槛");
    }

    @Test
    @DisplayName("同源：当前明细命中的活动，查询侧金额与结算侧促销优惠一致")
    void matchedPromotionAmountShouldMatchSettlement() {
        PromoActivity act = orderFullReduction("满100减10", "100", "10");
        when(promoActivityMapper.selectList(any())).thenReturn(List.of(act));
        when(promoActivityMapper.selectById(1L)).thenReturn(act);

        RetailPromotionContext ctx = ctxWithLine("100", null, null);

        RetailPromoAvailability av = service.queryAvailable(ctx);
        assertThat(av.getPromotions()).hasSize(1);
        assertThat(av.getPromotions().get(0).getPromotionId()).isEqualTo(1L);
        assertThat(av.getPromotions().get(0).getPromoMode()).isEqualTo("满减");
        assertThat(av.getPromotions().get(0).getThresholdAmount()).isEqualByComparingTo("100");
        assertThat(av.getPromotions().get(0).getDiscountAmount()).isEqualByComparingTo("10.00");
        assertThat(av.getSummary()).contains("命中活动 1 项");

        RetailPromotionResult settled = service.apply(ctx);
        assertThat(av.getPromotions().get(0).getDiscountAmount())
                .isEqualByComparingTo(settled.getPromoDiscount());
    }

    @Test
    @DisplayName("查询：无明细时不抛错，返回空结果并提示先录商品")
    void queryWithNoLinesShouldReturnEmptyWithoutError() {
        RetailPromoAvailability av = service.queryAvailable(new RetailPromotionContext());

        assertThat(av.getPromotions()).isEmpty();
        assertThat(av.getCoupons()).isEmpty();
        assertThat(av.getSummary()).contains("商品明细");
        assertThat(av.getMaxCouponsPerOrder()).isEqualTo(1);
    }

    // ═══════════════ 测试夹具 ═══════════════

    /** 从查询结果里取出指定券（不存在则断言失败） */
    private RetailAvailableCoupon firstCoupon(RetailPromoAvailability av, Long couponId) {
        return av.getCoupons().stream()
                .filter(c -> couponId.equals(c.getCouponId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("可用优惠查询结果中缺少券 #" + couponId));
    }

    private PromoActivity orderFullReduction(String name, String minAmount, String reduction) {
        PromoActivity act = new PromoActivity();
        act.setId(1L);
        act.setName(name);
        act.setType("ORDER");
        act.setStatus("published");
        act.setPromoMode("满减");
        act.setMinAmount(new BigDecimal(minAmount));
        act.setReductionAmount(new BigDecimal(reduction));
        act.setStackPolicy("STACK");
        act.setPromoScope("线上线下");
        return act;
    }

    private LoyaltyCoupon coupon(Long id, String status, String faceValue, LocalDateTime expiration) {
        LoyaltyCoupon c = new LoyaltyCoupon();
        c.setId(id);
        c.setCode("CPN-" + id);
        c.setStatus(status);
        c.setFaceValue(new BigDecimal(faceValue));
        c.setExpirationDate(expiration);
        return c;
    }

    /** 构造单行上下文：数量 1，单价 100（或订单金额由 unitPrice 决定） */
    private RetailPromotionContext ctxWithLine(String unitPrice, BigDecimal directIntent, Long customerId) {
        RetailPromotionContext ctx = new RetailPromotionContext();
        ctx.setTenantId(1L);
        ctx.setCustomerId(customerId);
        ctx.setChannel("OFFLINE");
        ctx.setDirectDiscountIntent(directIntent);
        ctx.setLines(List.of(new RetailPromoLine()
                .setLineNo(1)
                .setProductId(10L)
                .setQuantity(BigDecimal.ONE)
                .setUnitPrice(new BigDecimal(unitPrice))));
        return ctx;
    }
}
