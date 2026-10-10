package cn.aiedge.erp.pricing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 定价规则适用范围（{@code pricing_rule_target}，B-1）。
 *
 * <p>同一规则多行 **OR** 语义：任一行命中即视为目标匹配；规则无本表行 = 通用规则。</p>
 */
@Data
@Accessors(chain = true)
@TableName("pricing_rule_target")
public class PricingRuleTarget {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 所属规则 id */
    private Long ruleId;

    /** CUSTOMER / CUSTOMER_GRADE / CUSTOMER_GROUP / PRODUCT / PRODUCT_CATEGORY / BRAND / CHANNEL / REGION */
    private String targetType;

    /** 范围取值（id 或名称，按类型解释） */
    private String targetValue;

    @TableLogic
    private Integer deleted;

    private LocalDateTime createTime;
}
