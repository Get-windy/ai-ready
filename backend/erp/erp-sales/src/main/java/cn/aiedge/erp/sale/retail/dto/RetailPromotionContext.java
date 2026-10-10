package cn.aiedge.erp.sale.retail.dto;

import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 零售优惠计算上下文（服务端唯一真源的输入）。
 *
 * <p>口径：前端只能表达**意向**（用哪张券、参与哪个活动、想打折多少钱），
 * 具体命中、金额、叠加/互斥全部由服务端判定。前端传来的优惠金额本身不作为结果。</p>
 */
@Data
@Accessors(chain = true)
public class RetailPromotionContext {

    private Long tenantId;
    /** 改单时传当前单据 id（用于券的自身排除）；新建时为空 */
    private Long orderId;
    /** 客户（biz_party.id）；散客为空 */
    private Long customerId;
    /** 门店（零售单的仓库/门店 id） */
    private Long warehouseId;
    /** 区域，随单快照 */
    private String region;
    /** 结算日期（活动起止、券有效期判定用）；为空取当天 */
    private LocalDate orderDate;
    /** 结算渠道：零售 POS 固定 OFFLINE（线下） */
    private String channel = "OFFLINE";

    /** 明细行（单价为服务端权威价） */
    private List<RetailPromoLine> lines = new ArrayList<>();

    /** 前端券意向：本单想用的券 id 列表 */
    private List<Long> couponIds;
    /** 前端活动意向：本单想参与的活动 id 列表（仅登记，实际由引擎按优先级自动匹配） */
    private List<Long> intendedPromotionIds;
    /** 前端手动折扣意向（让价金额，元） */
    private BigDecimal directDiscountIntent;
}
