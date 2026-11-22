package cn.aiedge.crosstenant.dto;

import lombok.Data;

import java.time.LocalDate;

/** 供应链协同（检测报告 / 客诉）请求模型。 */
public final class CollabDtos {

    private CollabDtos() {
    }

    @Data
    public static class CertificateRequest {
        private Long productId;
        private String batchNo;
        private String certType;
        private String title;
        private String issuer;
        private String fileUrl;
        private LocalDate issueDate;
        private LocalDate expiryDate;
        private Boolean shareToPartners;
    }

    /** 协同管道消息：客诉只是 msgType 的一种，平台不预定义流程。 */
    @Data
    public static class ChannelMessageRequest {
        private Long partnerTenantId;
        /** TEXT / ORDER_ISSUE / QUALITY_ISSUE / CERTIFICATE / SYSTEM */
        private String msgType;
        private Long productId;
        private String orderNo;
        private String batchNo;
        private String content;
        private String attachmentUrl;
    }
}
