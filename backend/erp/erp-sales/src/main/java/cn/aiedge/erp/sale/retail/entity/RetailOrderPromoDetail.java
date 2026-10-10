package cn.aiedge.erp.sale.retail.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 零售单优惠明细（服务端优惠快照）：一条优惠 × 一个商品行 = 一行。
 *
 * <p>用途：① 让「本次命中了哪条规则、优惠多少、何时」可回溯，供收银小票与对账；
 * ② 为零售毛利/促销效果分析提供分摊数据源。</p>
 *
 * <p>与销售域的 {@code erp_sale_order_promo_detail} 结构对等，但独立成表 ——
 * 零售单与销售订单是两套主从表，不共用子表避免串单。</p>
 */
@Data
@Accessors(chain = true)
@TableName("erp_retail_order_promo_detail")
public class RetailOrderPromoDetail {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long tenantId;

    private Long orderId;
    private String orderNo;

    /** 规则类别：PROMOTION 促销活动 / COUPON 优惠券 / MANUAL 手动折扣 */
    private String ruleType;
    /** 规则 id：活动 id 或券 id；手动折扣为空 */
    private Long ruleId;
    /** 规则名称：活动名 / 券码 / 手动折扣 */
    private String ruleName;
    /** 促销模式（满减/打折/特价/优惠券…） */
    private String promoMode;
    /** ORDER 整单级 / ITEM 商品行级 */
    private String scopeType;

    private Integer lineNo;
    private Long productId;
    /** 该优惠在该行分摊到的优惠额 */
    private BigDecimal discountAmount;

    private Long couponId;
    private String couponCode;
    /** 命中/计算说明（溯源文案） */
    private String sourceText;
    private String remark;

    @TableLogic
    private Integer deleted;
    private LocalDateTime createTime;
}
