package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 跨租户共享的商品范围（{@code tenant_link_product}）。
 *
 * <p>只有拥有方显式加入的商品，才能被对方读取库存/价格；未列入的一律不可见。</p>
 */
@Data
@TableName("tenant_link_product")
public class TenantLinkProduct implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantLinkId;

    /** 商品归属租户（拥有方） */
    private Long ownerTenantId;

    private Long productId;

    private Integer deleted;

    private LocalDateTime createTime;
}
