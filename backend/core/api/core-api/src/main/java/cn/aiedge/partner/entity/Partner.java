package cn.aiedge.partner.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 推广公司（渠道伙伴）主档。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("partner")
public class Partner extends PartnerBaseEntity {

    public static final int STATUS_COOPERATING = 1;
    public static final int STATUS_TERMINATED = 0;
    public static final int STATUS_OBSERVING = 2;

    /** 佣金基数：含税实收（平台支出更高） */
    public static final String BASE_MODE_INCLUSIVE = "INCLUSIVE";
    /** 佣金基数：不含税实收（含税 ÷ (1 + 税率)） */
    public static final String BASE_MODE_EXCLUSIVE = "EXCLUSIVE";

    private String partnerCode;

    private String partnerName;

    /** A / B / C */
    private String partnerLevel;

    /** 1 合作中、0 已终止、2 观察期 */
    private Integer cooperationStatus;

    private String contactPerson;

    private String contactPhone;

    private String contactEmail;

    private LocalDate contractStart;

    private LocalDate contractEnd;

    /** MONTHLY / QUARTERLY */
    private String settlementCycle;

    private BigDecimal taxRate;

    /** 最低结算额（分） */
    private Long minSettlementAmount;

    /** 佣金基数口径：INCLUSIVE 含税实收 / EXCLUSIVE 不含税实收 */
    private String commissionBaseMode;

    private String bankName;

    private String bankAccount;

    private String bankHolder;

    private String remark;
}
