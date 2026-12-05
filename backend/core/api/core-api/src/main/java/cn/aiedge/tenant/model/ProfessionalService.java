package cn.aiedge.tenant.model;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 专业服务目录（上门实施 / 年度顾问等），平台可维护价格与上下架。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("sys_professional_service")
public class ProfessionalService extends BaseEntity {

    private String serviceCode;

    private String serviceName;

    private String description;

    /** 价格（分） */
    private Long price;

    /** 服务天数（年度顾问填 365） */
    private Integer durationDays;

    /** ON_SITE / ANNUAL */
    private String serviceType;

    /** 1=上架 0=下架 */
    private Integer status;

    private Integer sortOrder;
}
