package cn.aiedge.partner.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 租户 ↔ 伙伴绑定：一个租户同时只归属一个伙伴。
 *
 * <p>{@code tenant_id} 是<b>数据归属列</b>（这条绑定属于哪个客户），
 * 不是会话过滤列 —— 本表已登记在租户插件忽略清单，查询必须显式带 partner_id。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("partner_tenant_binding")
public class PartnerTenantBinding extends PartnerBaseEntity {

    public static final String SOURCE_CODE = "CODE";
    public static final String SOURCE_LINK = "LINK";
    public static final String SOURCE_MANUAL = "MANUAL";

    private Long partnerId;

    private Long tenantId;

    /** CODE / LINK / MANUAL */
    private String source;

    private LocalDateTime boundTime;

    private Integer locked;

    private String remark;
}
