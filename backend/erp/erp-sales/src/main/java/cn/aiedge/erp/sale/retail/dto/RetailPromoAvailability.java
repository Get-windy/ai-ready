package cn.aiedge.erp.sale.retail.dto;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.ArrayList;
import java.util.List;

/**
 * 可用优惠查询结果（只读试算，不落库、不核销、不累加活动次数）。
 *
 * <p>供 POS 收银台「选优惠」入口使用：促销活动由引擎自动匹配、只读展示；券由收银员勾选后
 * 作为**意向**（couponIds）提交，最终金额仍由结算时同一引擎重算——本结果不代表最终成交口径。</p>
 */
@Data
@Accessors(chain = true)
public class RetailPromoAvailability {

    /** 当前明细已命中的促销活动（引擎自动匹配，收银员无需选择） */
    private List<RetailAvailablePromotion> promotions = new ArrayList<>();
    /** 客户名下的券（UNUSED 候选池 ∪ 本次已选券），含可用与不可用及原因 */
    private List<RetailAvailableCoupon> coupons = new ArrayList<>();
    /** 引擎已生效说明 */
    private List<String> notes = new ArrayList<>();
    /** 被跳过/未生效原因（含门槛未达、互斥、范围不匹配等） */
    private List<String> skipped = new ArrayList<>();
    /** 同一单允许使用的券张数上限（券互斥口径，来自服务端策略） */
    private int maxCouponsPerOrder;
    /** 整体提示（无明细 / 无可用优惠等） */
    private String summary;
}
