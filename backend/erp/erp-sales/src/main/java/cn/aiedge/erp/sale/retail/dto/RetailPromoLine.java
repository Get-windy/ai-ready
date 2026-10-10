package cn.aiedge.erp.sale.retail.dto;

import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;

/**
 * 零售促销计算输入：一行零售明细。
 *
 * <p>单价必须是**服务端权威价**（已由 {@code PricingService} 解析并覆盖前端传值），
 * 促销引擎据此比较特价与计算行金额；前端传入的单价不进入本对象。</p>
 */
@Data
@Accessors(chain = true)
public class RetailPromoLine {

    /** 行号（1 起，与 erp_retail_order_item.line_no 对齐） */
    private Integer lineNo;
    private Long productId;
    private String productName;
    private BigDecimal quantity;
    /** 服务端权威成交单价 */
    private BigDecimal unitPrice;

    /** 行金额 = 数量 × 单价（引擎内部计算，调用方无需填写） */
    public BigDecimal lineAmount() {
        if (quantity == null || unitPrice == null) {
            return BigDecimal.ZERO;
        }
        return quantity.multiply(unitPrice);
    }
}
