package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 订单路由单（{@code order_route}）：源订单留在源租户账本，经销商履约是另一条事实。 */
@Data
@TableName("order_route")
public class OrderRoute {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_DELIVERED = "DELIVERED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sourceTenantId;
    private Long dealerTenantId;
    private String sourceOrderNo;
    private String customerName;
    private String customerPhone;
    private Long productId;
    private BigDecimal quantity;
    private BigDecimal amount;
    private String shipToRegion;
    private String territoryCode;
    private String status;
    private String reason;
    /** 经销商接受后生成的草稿订单号 */
    private String resultOrderNo;
    private Long createdBy;
    private LocalDateTime acceptedAt;
    private LocalDateTime deliveredAt;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
