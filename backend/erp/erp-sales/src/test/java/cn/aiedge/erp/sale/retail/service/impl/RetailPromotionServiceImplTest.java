package cn.aiedge.erp.sale.retail.service.impl;

import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.marketing.entity.LoyaltyCoupon;
import cn.aiedge.erp.marketing.entity.PromoActivity;
import cn.aiedge.erp.marketing.mapper.CouponTemplateMapper;
import cn.aiedge.erp.marketing.mapper.LoyaltyCouponMapper;
import cn.aiedge.erp.marketing.mapper.PromoActivityMapper;
import cn.aiedge.erp.marketing.promotion.PromotionEngineImpl;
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

    private RetailDiscountPolicy policy;
    private RetailPromotionServiceImpl service;

    @BeforeEach
    void setUp() {
        policy = new RetailDiscountPolicy();
        PromotionEngineImpl engine = new PromotionEngineImpl(promoActivityMapper, loyaltyCouponMapper, couponTemplateMapper);
        service = new RetailPromotionServiceImpl(engine, policy, securityContext);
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

    // ═══════════════ 测试夹具 ═══════════════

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
