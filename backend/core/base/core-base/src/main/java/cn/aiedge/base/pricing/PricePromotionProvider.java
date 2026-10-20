package cn.aiedge.base.pricing;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 单商品促销价 SPI（由营销模块实现）。
 *
 * <p>价格模块（erp-stock）与营销模块（erp-marketing）互不依赖：价格侧通过
 * Spring {@code ObjectProvider} 可选注入本接口，营销模块未部署时自动跳过。
 * 取价链把促销价与客户/等级规则价比较，取对客户更低的那个（不叠加，避免双重优惠）。</p>
 */
public interface PricePromotionProvider {

    /**
     * 计算单个商品行的促销后单价。
     *
     * @param baseUnitPrice 当前取价链已算出的单价（促销比较基准）
     * @param customerId    客户 id，可为空
     * @param productId     商品 id
     * @param categoryId    商品分类 id，可为空（按分类限定的活动需要）
     * @param quantity      购买数量
     * @param bizDate       业务日期，为空时取当天
     * @return 促销后单价；无活动命中或计算失败返回 {@code null}
     */
    BigDecimal promoUnitPrice(BigDecimal baseUnitPrice,
                              Long customerId,
                              Long productId,
                              Long categoryId,
                              BigDecimal quantity,
                              LocalDate bizDate);
}
