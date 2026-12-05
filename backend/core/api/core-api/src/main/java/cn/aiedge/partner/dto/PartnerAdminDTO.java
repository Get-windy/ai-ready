package cn.aiedge.partner.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 平台侧伙伴管理请求体。
 */
public final class PartnerAdminDTO {

    private PartnerAdminDTO() {
    }

    public record CreatePartner(
            @JsonProperty("partnerCode") String partnerCode,
            @JsonProperty("partnerName") String partnerName,
            @JsonProperty("partnerLevel") String partnerLevel,
            @JsonProperty("contactPerson") String contactPerson,
            @JsonProperty("contactPhone") String contactPhone,
            @JsonProperty("contactEmail") String contactEmail,
            @JsonProperty("contractStart") LocalDate contractStart,
            @JsonProperty("contractEnd") LocalDate contractEnd,
            @JsonProperty("settlementCycle") String settlementCycle,
            @JsonProperty("taxRate") BigDecimal taxRate,
            @JsonProperty("minSettlementAmount") Long minSettlementAmount,
            @JsonProperty("commissionBaseMode") String commissionBaseMode,
            @JsonProperty("bankName") String bankName,
            @JsonProperty("bankAccount") String bankAccount,
            @JsonProperty("bankHolder") String bankHolder,
            @JsonProperty("remark") String remark,
            // 同时创建伙伴负责人账号
            @JsonProperty("ownerUsername") String ownerUsername,
            @JsonProperty("ownerPassword") String ownerPassword,
            @JsonProperty("ownerDisplayName") String ownerDisplayName,
            @JsonProperty("ownerPhone") String ownerPhone
    ) {
    }

    public record UpdatePartner(
            @JsonProperty("partnerName") String partnerName,
            @JsonProperty("partnerLevel") String partnerLevel,
            @JsonProperty("cooperationStatus") Integer cooperationStatus,
            @JsonProperty("contactPerson") String contactPerson,
            @JsonProperty("contactPhone") String contactPhone,
            @JsonProperty("contactEmail") String contactEmail,
            @JsonProperty("contractStart") LocalDate contractStart,
            @JsonProperty("contractEnd") LocalDate contractEnd,
            @JsonProperty("settlementCycle") String settlementCycle,
            @JsonProperty("taxRate") BigDecimal taxRate,
            @JsonProperty("minSettlementAmount") Long minSettlementAmount,
            @JsonProperty("commissionBaseMode") String commissionBaseMode,
            @JsonProperty("bankName") String bankName,
            @JsonProperty("bankAccount") String bankAccount,
            @JsonProperty("bankHolder") String bankHolder,
            @JsonProperty("remark") String remark
    ) {
    }

    public record CreateAccount(
            @JsonProperty("username") String username,
            @JsonProperty("password") String password,
            @JsonProperty("displayName") String displayName,
            @JsonProperty("roleCode") String roleCode,
            @JsonProperty("phone") String phone,
            @JsonProperty("email") String email
    ) {
    }

    public record SaveRule(
            @JsonProperty("firstYearRate") BigDecimal firstYearRate,
            @JsonProperty("renewalRate") BigDecimal renewalRate,
            @JsonProperty("effectiveFrom") LocalDate effectiveFrom,
            @JsonProperty("effectiveTo") LocalDate effectiveTo,
            @JsonProperty("remark") String remark
    ) {
    }

    public record BindTenant(
            @JsonProperty("tenantId") Long tenantId,
            @JsonProperty("partnerId") Long partnerId,
            @JsonProperty("force") Boolean force,
            @JsonProperty("remark") String remark
    ) {
    }

    public record CreateReferralCode(
            @JsonProperty("code") String code,
            @JsonProperty("name") String name,
            @JsonProperty("expireTime") LocalDateTime expireTime,
            @JsonProperty("remark") String remark
    ) {
    }
}
