package cn.aiedge.erp.pricing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 定价规则结构化条件行（{@code pricing_rule_condition}，B-1）。
 *
 * <p>同一规则多行 **AND** 语义：全部条件都满足才命中；规则无本表行 = 无条件。
 * 只支持结构化字段/运算符，<b>不引入表达式求值</b>（表达式方案 B-2 延后）。</p>
 */
@Data
@Accessors(chain = true)
@TableName("pricing_rule_condition")
public class PricingRuleCondition {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 所属规则 id */
    private Long ruleId;

    /** QTY / AMOUNT / DATE / WEEKDAY */
    private String field;

    /** >= / <= / > / < / = / IN / BETWEEN */
    private String operator;

    /** 比较值（IN 为逗号分隔；BETWEEN 为下界） */
    private String value;

    /** BETWEEN 上界，其它运算符为空 */
    private String value2;

    @TableLogic
    private Integer deleted;

    private LocalDateTime createTime;
}
