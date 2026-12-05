package cn.aiedge.partner.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 伙伴季度考核。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("partner_assessment")
public class PartnerAssessment extends PartnerBaseEntity {

    public static final String RESULT_PENDING = "PENDING";
    public static final String RESULT_PASS = "PASS";
    public static final String RESULT_WATCH = "WATCH";
    public static final String RESULT_TERMINATE = "TERMINATE";

    private Long partnerId;

    /** 例如 2026Q4 */
    private String period;

    private LocalDate periodStart;

    private LocalDate periodEnd;

    private Integer targetTenants;

    private Integer actualTenants;

    /** 分 */
    private Long targetRevenue;

    private Long actualRevenue;

    private BigDecimal score;

    /** PENDING / PASS / WATCH / TERMINATE */
    private String result;

    private String remark;
}
