package cn.aiedge.erp.b2b.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 客户会话的请求 / 响应模型。
 *
 * <p>买家侧不接受 buyerId / tenantId；身份一律取会话（shop_user + 当前店铺租户）。</p>
 */
public final class MallChatDtos {

    private MallChatDtos() {
    }

    /** 发送消息（买家与客服共用；客服侧忽略 clientMsgId）。 */
    @Data
    public static class SendRequest {
        private String content;
        /** 买家端幂等键（可选）；同一会话内重复提交只入一条 */
        private String clientMsgId;
    }

    /** AI 应答节奏配置。 */
    @Data
    public static class RuleRequest {
        private Boolean enabled;
        private String workStart;
        private String workEnd;
        private Integer workDelaySeconds;
        private Integer offDelaySeconds;
        private Integer humanWaitSeconds;
        private String offHoursNotice;
    }

    @Data
    public static class MessageVO {
        private Long id;
        private String direction;
        private String senderType;
        private String senderName;
        private String content;
        private Boolean read;
        private LocalDateTime createdAt;
    }

    @Data
    public static class ConversationVO {
        private Long id;
        private Long buyerId;
        private String buyerName;
        private String status;
        private Long assignedUserId;
        private String lastMessagePreview;
        private LocalDateTime lastMessageAt;
        private Integer buyerUnread;
        private Integer staffUnread;
    }
}
