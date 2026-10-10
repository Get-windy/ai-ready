package cn.aiedge.erp.sale.retail.service;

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
}
