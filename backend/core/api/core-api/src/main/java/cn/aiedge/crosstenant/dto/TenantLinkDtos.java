package cn.aiedge.crosstenant.dto;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 跨租户协议与只读查询的请求/响应模型（管理端，camelCase）。 */
public final class TenantLinkDtos {

    private TenantLinkDtos() {
    }

    @Data
    public static class ProposeRequest {
        private Long partnerTenantId;
        private Boolean shareOrders;
        private Boolean shareReconciliation;
        private Boolean shareInventory;
        private Boolean sharePrices;
        private Boolean shareProducts;
        private Boolean shareCertificates;
        private Boolean shareChannel;
        private Boolean shareRoute;
        private Boolean shareDiversion;
        /** 只共享该日期（含）之后的订单 */
        private LocalDate orderSince;
        /** 只共享这些状态码，如 [1,2,5] */
        private List<Integer> orderStatuses;
        /** 允许对方读取的、**本方拥有**的商品（库存/价格/商品信息/报告共享用） */
        private List<Long> productIds;
        private String remark;
    }

    @Data
    public static class ProductScopeRequest {
        private List<Long> productIds;
    }

    @Data
    public static class LinkVO {
        private Long id;
        private Long partnerTenantId;
        private String status;
        private Boolean shareOrders;
        private Boolean shareReconciliation;
        private Boolean shareInventory;
        private Boolean sharePrices;
        private Boolean shareProducts;
        private Boolean shareCertificates;
        private Boolean shareChannel;
        private Boolean shareRoute;
        private Boolean shareDiversion;
        private LocalDate orderSince;
        private String orderStatuses;
        private Long initiatorTenantId;
        private Boolean initiatorAgreed;
        private Boolean partnerAgreed;
        private Long agreedBy;
        private LocalDateTime agreedAt;
        private String remark;
        private LocalDateTime updateTime;
    }

    @Data
    public static class CrossQuery {
        private Long partnerTenantId;
        private List<Long> productIds;
        private Integer limit;
    }
}
