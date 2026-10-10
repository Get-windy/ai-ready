package cn.aiedge.erp.pricing.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 结构化定价规则主表（{@code pricing_rule}，B-1）。
 *
 * <p>本表迁移后**初始为空**；表为空时规则引擎对现价零影响。现有折扣（客户等级折扣 /
 * 业务默认价）**不**在本批迁移为规则，需单独评审后再迁。</p>
 */
@Data
@Accessors(chain = true)
@TableName("pricing_rule")
public class PricingRule {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 规则编码（租户内唯一，未删行） */
    private String code;

    /** 规则名称（命中来源展示文案） */
    private String name;

    /** 业务类型：SALE / RETAIL / PURCHASE */
    private String bizType;

    /** 同级优先级，越大越优先 */
    private Integer priority;

    /** 生效起始时间（含） */
    private LocalDateTime effectiveFrom;

    /** 生效截止时间（含） */
    private LocalDateTime effectiveTo;

    /** 命中即短路：1 命中后不再看其它规则 */
    private Integer stopOnMatch;

    /** 动作类型：FIXED_PRICE / DISCOUNT_RATE / DISCOUNT_AMOUNT / MARKUP / ROUND */
    private String actionType;

    /** 动作参数（见迁移脚本列注释） */
    private BigDecimal actionValue;

    /** 状态：1 启用 / 0 停用 */
    private Integer status;

    /** 并列兜底排序号，越小越优先 */
    private Integer sortNo;

    private String remark;

    @TableLogic
    private Integer deleted;

    private Long createBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    private Long updateBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
