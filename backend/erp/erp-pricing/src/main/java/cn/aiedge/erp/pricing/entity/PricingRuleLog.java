package cn.aiedge.erp.pricing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 定价规则命中审计（{@code pricing_rule_log}，B-1，可采样）。
 *
 * <p>按 {@code erp.pricing.rule-engine.log-sample-rate} 采样落库，<b>默认 0（关闭）</b>：
 * 取价在销售热路径上，逐行写审计会放大写压力；需要溯源时再开启。</p>
 */
@Data
@Accessors(chain = true)
@TableName("pricing_rule_log")
public class PricingRuleLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long ruleId;

    private String ruleCode;

    private Long productId;

    private Long customerId;

    private String bizType;

    private BigDecimal quantity;

    /** 基准价快照（业务默认商品价口径） */
    private BigDecimal basePrice;

    /** 规则计算后的单价快照 */
    private BigDecimal finalPrice;

    private String actionType;

    private BigDecimal actionValue;

    /** HIT / MISS */
    private String hitResult;

    private String sourceText;

    private LocalDateTime createTime;
}
