package cn.aiedge.erp.pricing.engine;

import java.math.BigDecimal;
import java.util.List;

/**
 * 取价预览的「命中链」（B-1 设计书 §4.4）：解释某次取价为什么得到这个价。
 *
 * <p>与 {@link PricingRuleHit} 的区别：命中结果只说「最后是谁」，本记录给出<b>全部候选</b>——
 * 哪条规则命中、哪条被有效期/范围/条件挡住、哪条虽命中却因具体度或取值策略落败。
 * 仅用于规则调试与运维排查，不写审计、不参与成交取价。</p>
 *
 * @param bizType        业务类型（归一化后）
 * @param productId      商品 id
 * @param customerId     客户 id（可为空）
 * @param quantity       数量（可为空）
 * @param basePrice      基准价（业务默认商品价；相对型动作的作用对象）
 * @param finalPrice     最终单价（无命中时为 null，表示回落默认价）
 * @param chosenRuleId   最终胜出规则 id（无命中时为 null）
 * @param chosenRuleCode 最终胜出规则编码
 * @param chosenRuleName 最终胜出规则名称
 * @param pickStrategy   取值策略（LOWEST 取最低价 / HIGHEST 取最高价）
 * @param note           总结文案
 * @param entries        命中链明细（按缓存顺序，含未命中项）
 */
public record PricingRulePreview(
        String bizType,
        Long productId,
        Long customerId,
        BigDecimal quantity,
        BigDecimal basePrice,
        BigDecimal finalPrice,
        Long chosenRuleId,
        String chosenRuleCode,
        String chosenRuleName,
        String pickStrategy,
        String note,
        List<Entry> entries) {

    /**
     * 单条规则在本次取价中的表现。
     *
     * @param windowActive    是否在生效期窗口内
     * @param targetMatched   适用范围是否匹配（无目标 = 通用，视为匹配）
     * @param conditionMatched 结构化条件是否全部满足（无条件 = 视为满足）
     * @param matched         是否构成有效命中（以上全通过、规则启用、且动作可算出正价）
     * @param price           该规则算出的单价（不可计算时为 null）
     * @param chosen          是否为最终胜出规则
     * @param note            说明文案（为何命中 / 为何被压过）
     */
    public record Entry(
            Long ruleId,
            String ruleCode,
            String ruleName,
            String actionType,
            BigDecimal actionValue,
            int specificity,
            Integer priority,
            Integer stopOnMatch,
            boolean windowActive,
            boolean targetMatched,
            boolean conditionMatched,
            boolean matched,
            BigDecimal price,
            boolean chosen,
            String note) {
    }
}
