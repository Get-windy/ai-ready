package cn.aiedge.erp.sale.retail.service;

import cn.aiedge.erp.sale.retail.dto.RetailPromoAvailability;
import cn.aiedge.erp.sale.retail.dto.RetailPromotionContext;
import cn.aiedge.erp.sale.retail.dto.RetailPromotionResult;

/**
 * 零售优惠服务（零售收银优惠的**服务端唯一真源**）。
 *
 * <p>职责：把前端表达的「意向」（用哪张券 / 参与哪个活动 / 想打折多少）解析为
 * 服务端判定的优惠明细与合计。三类优惠：</p>
 * <ol>
 *   <li><b>促销活动</b>：交营销促销引擎，按活动生效 + 范围 + 优先级 + 叠加/互斥 + 封顶自动匹配，
 *       前端不能指定金额；</li>
 *   <li><b>优惠券</b>：交营销促销引擎校验状态 / 有效期 / 门槛 / 归属 / 通道，并做**券互斥**判定；</li>
 *   <li><b>手动折扣</b>：走权限码 + 折扣率上限；超过免审批上限则置「待审批」。</li>
 * </ol>
 *
 * <p>叠加/互斥、门槛、上限全部在本服务（及被它委托的促销引擎）集中判定，
 * 前端只传意向、不传结果。券若有任何一张未生效，**明确报错**而非静默剔除。</p>
 */
public interface RetailPromotionService {

    /**
     * 计算一次零售结算的全部优惠。
     *
     * @param context 结算上下文（明细单价须为服务端权威价）
     * @return 服务端判定的优惠结果
     * @throws cn.aiedge.common.exception.BusinessException 券未生效 / 券互斥 / 手动折扣超上限等
     */
    RetailPromotionResult apply(RetailPromotionContext context);

    /**
     * 查询当前明细「可用」的促销活动与优惠券（只读试算，不落库、不核销、不累加活动次数）。
     *
     * <p><b>判据与 {@link #apply} 完全同源</b>：活动与券的有效期、归属、门槛、通道、互斥判定
     * 一律交给同一个营销促销引擎（{@code PromotionEngine.preview}），本方法不另写一套判断——
     * 否则查询侧与结算侧口径会分裂。因此同一张过期/已用/未达门槛的券，两侧结论必然一致。</p>
     *
     * @param context 查询上下文（客户 + 明细 + 门店/日期；明细单价会被服务端权威价覆盖）
     * @return 可用活动与券列表（各带 id/名称/门槛/可减金额/来源说明）
     * @throws cn.aiedge.common.exception.BusinessException 促销引擎试算失败（不返回「无优惠」误导收银）
     */
    RetailPromoAvailability queryAvailable(RetailPromotionContext context);
}
