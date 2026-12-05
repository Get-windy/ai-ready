package cn.aiedge.erp.b2b.model;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 商城订阅（SKU 额度 + 年费 + 到期时间）。
 *
 * <p>企业版不落付费逻辑：planType=ENTERPRISE、skuLimit=Integer.MAX_VALUE、expireTime=null。
 * 基础版/专业版默认 FREE（100 SKU、1 年、freeYearsUsed=1），每年可免费续订，
 * 累计最多 3 年；之后购买 paid 套餐。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("mall_subscription")
public class MallSubscription extends BaseEntity {

    /** FREE / PAID / ENTERPRISE */
    private String planType;

    /** SKU 上限；企业版为 Integer.MAX_VALUE */
    private Integer skuLimit;

    /** 年费（分）；0=免费 */
    private Long annualPrice;

    private LocalDateTime startTime;

    /** 到期时间；企业版为 null（永久） */
    private LocalDateTime expireTime;

    /** 已使用的免费年数（首年=1），最多 3 */
    private Integer freeYearsUsed;

    /** 1=启用 */
    private Integer status;

    /** 最近一次到期提醒日期（防重复提醒） */
    private LocalDate lastReminderDate;
}
