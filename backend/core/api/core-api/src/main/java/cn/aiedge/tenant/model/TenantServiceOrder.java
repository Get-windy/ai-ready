package cn.aiedge.tenant.model;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 租户专业服务购买/平台授予订单。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("tenant_service_order")
public class TenantServiceOrder extends BaseEntity {

    private String orderNo;

    private Long serviceId;

    private String serviceCode;

    private String serviceName;

    /** 价格（分） */
    private Long price;

    /** OFFLINE / ONLINE / GRANT */
    private String payMode;

    private String channel;

    private Long paymentRequestId;

    /** 0待支付 1已确认 2已取消 3已拒绝 4退款中 5已退款 */
    private Integer status;

    private String contactName;

    private String contactPhone;

    private LocalDate scheduledDate;

    private String remark;

    private Long requestedBy;

    private Long confirmedBy;

    private LocalDateTime confirmedTime;

    @TableField(exist = false)
    private String payUrl;
}
