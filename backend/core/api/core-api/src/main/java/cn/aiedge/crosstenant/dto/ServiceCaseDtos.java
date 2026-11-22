package cn.aiedge.crosstenant.dto;

import lombok.Data;

/** 客户服务协同案件的请求模型。 */
public final class ServiceCaseDtos {

    private ServiceCaseDtos() {
    }

    @Data
    public static class CreateRequest {
        private String title;
        private Long productId;
        private String orderNo;
        private String batchNo;
        private String customerName;
        private String customerPhone;
    }

    @Data
    public static class InviteRequest {
        private Long tenantId;
        /** DEALER / DISTRIBUTOR / MANUFACTURER / SUPPLIER / PARTNER */
        private String role;
    }

    @Data
    public static class MessageRequest {
        private String msgType;
        private String content;
        private String attachmentUrl;
    }
}
