package cn.aiedge.partner.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 伙伴专属推广码 / 链接。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("partner_referral_code")
public class PartnerReferralCode extends PartnerBaseEntity {

    private Long partnerId;

    private String code;

    private String name;

    private Integer status;

    private LocalDateTime expireTime;

    private String remark;
}
