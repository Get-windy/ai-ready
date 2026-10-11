package cn.aiedge.org.service;

import java.math.BigDecimal;

/**
 * 法人间内部交易结算价（B7-3）。
 *
 * <p>法人 A 调货给法人 B = A 视同销售、B 视同采购，**A 按自己的策略定价**。
 * 本服务只负责「按调出法人的策略算出单价」，**不查商品、不查库存** ——
 * 成本单价与市场单价由调用方（调拨/销售写路径）传入，避免本服务跨模块取数。</p>
 *
 * <p><b>口径</b>（设计书〇.5，所有者已拍）：默认 <b>成本价</b>，可配
 * 成本加成 / 市场价 / 手工指定。</p>
 */
public interface InternalSettlementPriceService {

    /**
     * 按调出法人的策略算内部结算单价。
     *
     * @param sellerOrgId     调出法人组织 id（{@code sys_org.id}；为 null 时按默认口径 COST）
     * @param costUnitPrice   调出方的**成本单价**（可为 null；缺失时无法按成本口径定价）
     * @param marketUnitPrice 该商品对外的**市场单价**（可为 null；仅 MARKET 策略使用）
     * @return 结算单价（保留 2 位小数）；策略为 **MANUAL 或所需单价缺失**时返回 {@code null}，
     *         表示「由单据上人工填写」，**不瞎造一个价**
     */
    BigDecimal resolveUnitPrice(Long sellerOrgId, BigDecimal costUnitPrice, BigDecimal marketUnitPrice);
}
