package cn.aiedge.erp.pricing.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 取价预览入参（B-1 设计书 §4.4）。
 *
 * <p>只做规则引擎的命中链解释，不写价格记忆、不落审计；入参与 {@code PricingService.resolve}
 * 对齐为「商品 + 客户 + 数量 + 业务类型」，基准价由服务端按业务类型从商品档案取。</p>
 */
@Data
public class PricingRulePreviewRequest {

    /** 商品 id（必填） */
    private Long productId;

    /** 客户 id（可为空，如散客） */
    private Long customerId;

    /** 业务类型：SALE（默认）/ RETAIL / PURCHASE */
    private String bizType;

    /** 数量（供 QTY/AMOUNT 条件与金额推导使用，可为空） */
    private BigDecimal quantity;
}
