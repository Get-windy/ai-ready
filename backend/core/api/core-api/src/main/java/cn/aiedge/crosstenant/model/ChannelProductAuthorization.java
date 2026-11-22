package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 厂家 → 经销商 的商品/区域授权（{@code channel_product_authorization}）。 */
@Data
@TableName("channel_product_authorization")
public class ChannelProductAuthorization {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long tenantId;
    private Long dealerTenantId;
    private Long productId;
    private Long territoryId;
    private String territoryCode;
    private String pricePolicy;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    private Integer status;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
