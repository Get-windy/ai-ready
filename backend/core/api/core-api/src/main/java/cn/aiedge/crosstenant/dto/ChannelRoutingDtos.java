package cn.aiedge.crosstenant.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 下行业务（区域/授权/路由）与串货管控的请求模型。 */
public final class ChannelRoutingDtos {

    private ChannelRoutingDtos() {
    }

    @Data
    public static class TerritoryRequest {
        private Long id;
        private String code;
        private String name;
        private Long parentId;
        private String regionNames;
        private Integer status;
    }

    @Data
    public static class AuthorizationRequest {
        private Long id;
        private Long dealerTenantId;
        private Long productId;
        private Long territoryId;
        private String territoryCode;
        private String pricePolicy;
        private LocalDate effectiveFrom;
        private LocalDate effectiveTo;
        private Integer status;
    }

    @Data
    public static class RouteRequest {
        private Long dealerTenantId;
        private String sourceOrderNo;
        private String customerName;
        private String customerPhone;
        private Long productId;
        private BigDecimal quantity;
        private BigDecimal amount;
        private String shipToRegion;
        private String territoryCode;
        private String reason;
    }

    /** 发现方向上游/厂家上报串货线索；平台只记录，不判定。 */
    @Data
    public static class DiversionReportRequest {
        /** 上报对象（上游/厂家） */
        private Long targetTenantId;
        /** 被疑串货的销售方 */
        private Long sellerTenantId;
        private Long productId;
        private String orderNo;
        private String shipToRegion;
        private String territoryCode;
        private String reporterNote;
        private String evidence;
    }

    /** 上游/厂家填写核查结论（平台不产生结论）。 */
    @Data
    public static class DiversionDetermineRequest {
        /** CONFIRMED / NOT_DIVERSION / INCONCLUSIVE */
        private String determination;
        private String note;
    }
}
