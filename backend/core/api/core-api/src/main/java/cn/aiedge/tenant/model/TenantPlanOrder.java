package cn.aiedge.tenant.model;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 租户档位购买/换挡订单（基础版 / 专业版 / 企业版）。
 *
 * <p>线下模式：租户提交申请 → 平台确认收款后改档位；
 * 在线模式：同时创建 core-payment 支付请求，支付成功由对账任务开通。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("tenant_plan_order")
public class TenantPlanOrder extends BaseEntity {

    private String orderNo;

    /** PLAN=档位购买/续费/换挡；SEAT=年中追加操作员席位 */
    private String orderType;

    private String fromLevel;

    private String toLevel;

    /** 订单总价（分） */
    private Long price;

    /** 是否首年价（1 是 / 0 续费价） */
    private Integer firstYear;

    /** 档位基础价（分） */
    private Long basePrice;

    /** 额外操作员数 */
    private Integer extraUsers;

    /** 套餐包含操作员数 */
    private Integer includedUsers;

    /** 额外操作员单价（分/人/年） */
    private Long extraUserPrice;

    private Integer years;

    /** 平台手动授予的月数（GRANT 单使用） */
    private Integer months;

    /** OFFLINE / ONLINE / GRANT */
    private String payMode;

    private String channel;

    private Long paymentRequestId;

    /** 0待支付 1已支付 2已取消 3已拒绝 4退款中 5已退款 */
    private Integer status;

    private Long requestedBy;

    private Long confirmedBy;

    private LocalDateTime confirmedTime;

    private String remark;

    /** 在线支付当次返回的收银台地址（不落库） */
    @TableField(exist = false)
    private String payUrl;
}
