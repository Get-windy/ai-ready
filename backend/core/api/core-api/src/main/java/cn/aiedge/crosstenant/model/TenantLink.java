package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 租户间共享协议（{@code tenant_link}，迁移 {@code V11.712.0}）。
 *
 * <p>一对租户一行（ID 排序后存 low/high）。只有双方都同意（status=ACTIVE）才生效；
 * 任一方撤销立即失效。</p>
 */
@Data
@TableName("tenant_link")
public class TenantLink implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_REVOKED = "REVOKED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long lowTenantId;

    private Long highTenantId;

    /** 本次提案由谁发起 */
    private Long initiatorTenantId;

    private String status;

    private Boolean shareOrders;

    private Boolean shareReconciliation;

    private Boolean shareInventory;

    private Boolean sharePrices;

    /** 商品信息（代卖/铺货时对方可读取商品主数据） */
    private Boolean shareProducts;

    /** 检测报告/资质共享 */
    private Boolean shareCertificates;

    /** 上下游协同管道（通用沟通，不预定义业务流程） */
    private Boolean shareChannel;

    /** 下行业务：订单分发/授权目录 */
    private Boolean shareRoute;

    /** 串货识别与告警（只留证） */
    private Boolean shareDiversion;

    /** 订单共享的起始日期（含） */
    private java.time.LocalDate orderSince;

    /** 订单共享的状态白名单（逗号分隔状态码） */
    private String orderStatuses;

    private Boolean initiatorAgreed;

    private Boolean partnerAgreed;

    private Long proposedBy;

    private Long agreedBy;

    private LocalDateTime agreedAt;

    private String remark;

    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
