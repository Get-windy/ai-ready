package cn.aiedge.erp.b2b.model;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 商城订阅购买/续费订单。
 *
 * <p>线下模式：租户提交申请 → 平台确认收款后开通。
 * 在线模式：同时创建 {@code payment_request}，支付回调/对账任务确认后开通。
 * 退款通过 core-payment 的退款申请（MALL_SUBSCRIPTION）走人工审批。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("mall_purchase_order")
public class MallPurchaseOrder extends BaseEntity {

    private String orderNo;

    /** 本订单购买的 SKU 上限（1000 或 Integer.MAX_VALUE） */
    private Integer skuLimit;

    /** 年费（分） */
    private Long annualPrice;

    private Integer years;

    /** OFFLINE / ONLINE */
    private String payMode;

    /** 在线支付渠道：WECHAT / ALIPAY / ... */
    private String channel;

    private Long paymentRequestId;

    /** 0待支付 1已支付 2已取消 3已拒绝 4退款中 5已退款 */
    private Integer status;

    private Long requestedBy;

    private Long confirmedBy;

    private LocalDateTime confirmedTime;

    private String remark;

    /** 在线支付时当次返回的收银台地址（不落库） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private String payUrl;
}
