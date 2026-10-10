package cn.aiedge.erp.pricing.engine;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;

/**
 * 结构化定价规则的求值上下文（B-1）。
 *
 * <p>由 {@link PricingRuleContextFactory} 在取价链路中装配：商品属性取自商品档案，
 * 客户等级取自客户档案（{@code biz_party.party_level}），金额由「数量 × 基准价」推导。
 * 属性缺失即为 {@code null}，对应范围类型/条件一律<b>不匹配</b>（fail-closed）。</p>
 *
 * @param tenantId       租户 id（规则缓存分片键之一）
 * @param bizType        业务类型：SALE / RETAIL / PURCHASE
 * @param productId      商品 id
 * @param customerId     客户 id（散客可为 null）
 * @param customerGrade  客户等级名称（客户档案 party_level）
 * @param customerGroup  客户分组（当前档案无此属性，预留）
 * @param categoryId     商品分类 id
 * @param brand          品牌
 * @param channel        渠道（当前档案无此属性，预留）
 * @param region         区域（客户档案 region）
 * @param quantity       数量
 * @param amount         金额（= 数量 × 基准价；基准价为空时为空）
 * @param bizDate        业务日期（用于 DATE / WEEKDAY 条件）
 */
public record PricingRuleContext(
        Long tenantId,
        String bizType,
        Long productId,
        Long customerId,
        String customerGrade,
        String customerGroup,
        Long categoryId,
        String brand,
        String channel,
        String region,
        BigDecimal quantity,
        BigDecimal amount,
        LocalDate bizDate) {

    /** 星期（1=周一 … 7=周日）；业务日期为空时返回 -1 表示不可比。 */
    public int weekday() {
        if (bizDate == null) {
            return -1;
        }
        DayOfWeek dow = bizDate.getDayOfWeek();
        return dow.getValue();
    }
}
