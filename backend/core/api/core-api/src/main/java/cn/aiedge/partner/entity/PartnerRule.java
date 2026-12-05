package cn.aiedge.partner.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 伙伴佣金比例规则。
 *
 * <p>首年默认 50%、续费默认 10%；按 {@code effectiveFrom} 取订单确认时点生效的一条。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("partner_rule")
public class PartnerRule extends PartnerBaseEntity {

    private Long partnerId;

    private BigDecimal firstYearRate;

    private BigDecimal renewalRate;

    private LocalDate effectiveFrom;

    private LocalDate effectiveTo;

    private Integer status;

    private String remark;
}
