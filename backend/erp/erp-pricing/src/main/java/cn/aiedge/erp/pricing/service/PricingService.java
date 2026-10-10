package cn.aiedge.erp.pricing.service;

import cn.aiedge.erp.pricing.dto.PricingResult;

import java.math.BigDecimal;

/**
 * 服务端唯一取价入口（审计 D1）。
 *
 * <p>本接口是业务流（销售订单/销售出库/预订货/零售 POS）获取**服务端权威价**的唯一通道：
 * 金额计算一律以本接口返回的价格为准，前端传入的 {@code priceLevel1..8} / {@code unitPrice}
 * 一律降级为「参考/展示」字段，不得作为金额依据。</p>
 *
 * <p>取价优先级（自高到低）：</p>
 * <ol>
 *   <li>最近交易价（erp_price_memory）</li>
 *   <li>客户指定价 / 客户级别指定价 / 客户级别折扣（真实规则数据，复用
 *       {@code ProductPriceService.resolvePrice}）</li>
 *   <li>结构化定价规则引擎（B-1，成熟顺序「手工/合同价 &gt; 规则引擎 &gt; 默认价 &gt; 成本兜底」；
 *       受 {@code erp.pricing.rule-engine.enabled} 开关控制，默认 ON；规则表为空时无影响）</li>
 *   <li>业务类型默认商品价：SALE→标准售价、RETAIL→零售价、PURCHASE→预设进价</li>
 *   <li>成本价兜底</li>
 * </ol>
 *
 * <p>口径说明：第 1、2 步目前**仅对 SALE（销售订单/预订货/出库）启用**；RETAIL（门店 POS）
 * 沿用其既有口径「商品零售价」，与 POS 前端按客户等级一律取 retailPrice 的行为一致，
 * 不因引入本服务而改变门店成交价。PURCHASE 仅用预设进价/成本价。</p>
 *
 * <p>为什么默认商品价按业务类型区分、而不是直接用「商品单位价」：门店 POS 前端展示与落库的
 * 零售价口径为 {@code erp_product.retail_price}，与 {@code erp_product_unit.retail_price}
 * 存在少量历史差异；直接取后者会**静默改变**这些商品的实际成交价。故默认价沿用各业务现有
 * 口径（销售=标准售价、零售=零售价），只有命中「客户/级别规则」时才由规则覆盖。</p>
 */
public interface PricingService {

    /**
     * 解析服务端权威单价。
     *
     * @param productId  商品 ID（必填，为空时返回 resolved=false）
     * @param customerId 客户 ID（可为 null，如 POS 散客）
     * @param bizType    业务类型：SALE（默认）/ RETAIL / PURCHASE
     * @param quantity   数量（供规则/阶梯价使用，可为 null）
     * @param unitId     商品单位 ID（可为 null，命中客户/级别规则时用于取基础价）
     * @return 取价结果，{@link PricingResult#resolved()} 为 false 时调用方不得据此改价
     */
    PricingResult resolve(Long productId, Long customerId, String bizType, BigDecimal quantity, Long unitId);
}
