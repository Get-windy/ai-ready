package cn.aiedge.partner.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 伙伴结算单。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("partner_settlement")
public class PartnerSettlement extends PartnerBaseEntity {

    public static final int STATUS_PENDING = 0;
    public static final int STATUS_CONFIRMED = 1;
    public static final int STATUS_PAID = 2;

    private String settlementNo;

    private Long partnerId;

    private LocalDate periodStart;

    private LocalDate periodEnd;

    /** 结算总额（分） */
    private Long totalAmount;

    private Integer commissionCount;

    /** 0 待确认、1 已确认、2 已付款 */
    private Integer status;

    /** NONE / REQUESTED / RECEIVED */
    private String invoiceStatus;

    private LocalDateTime paymentTime;

    private String remark;
}
