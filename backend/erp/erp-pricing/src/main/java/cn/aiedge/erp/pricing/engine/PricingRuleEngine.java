package cn.aiedge.erp.pricing.engine;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 结构化定价规则引擎（B-1）。
 *
 * <p>纯规则求值：<b>不引入表达式/脚本</b>，只做「范围 + 条件 + 动作」的结构化匹配。
 * 由唯一取价入口 {@code PricingService.resolve()} 在「价格记忆/客户规则价」之后、
 * 「业务默认商品价」之前调用。</p>
 */
public interface PricingRuleEngine {

    /** 该租户该业务类型是否存在启用规则（用于避免无规则时的额外商品查询）。 */
    boolean hasRules(Long tenantId, String bizType);

    /**
     * 求值：命中则返回最终单价，未命中返回空。
     *
     * @param ctx       求值上下文
     * @param basePrice 基准价（业务默认商品价），可为 null
     * @param now       判定有效期窗口的当前时间
     */
    Optional<PricingRuleHit> evaluate(PricingRuleContext ctx, BigDecimal basePrice, LocalDateTime now);

    /**
     * 取价预览：返回完整命中链（含未命中原因与落败原因），仅用于规则调试/运维排查。
     *
     * <p>与 {@link #evaluate} 使用<b>同一套</b>匹配与排序口径，保证预览结果与真实取价一致；
     * 差别只在于它把全部候选都返回、并附带解释文案。不写命中审计。</p>
     *
     * @param ctx       求值上下文
     * @param basePrice 基准价（业务默认商品价），可为 null
     * @param now       判定有效期窗口的当前时间
     */
    PricingRulePreview preview(PricingRuleContext ctx, BigDecimal basePrice, LocalDateTime now);
}
