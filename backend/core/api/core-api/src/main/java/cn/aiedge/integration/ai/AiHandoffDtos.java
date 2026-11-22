package cn.aiedge.integration.ai;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * 委托队列与回信投递的请求模型。
 *
 * <p>字段名与 we-x 契约一致，使用 snake_case；响应由服务层组装为显式 Map，
 * 避免把内部实体字段（buyer_id 等）意外下发。</p>
 */
public final class AiHandoffDtos {

    private AiHandoffDtos() {
    }

    /** {@code POST /handoffs/{id}/ack}：租约秒数，缺省 120，夹在 30~600。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AckRequest(Integer leaseSeconds) {
    }

    /** {@code POST /handoffs/{id}/result}：REPLIED（已回复）或 CLOSED（已关闭）。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ResultRequest(String status, String note) {
    }

    /** {@code POST /replies}：链路 C，回信由 AI-Ready 对客发送。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReplyRequest(
            String handoffNo,
            String conversationId,
            Long customerId,
            String content,
            String wexReplyId,
            String decidedBy,
            String decidedAt
    ) {
    }
}
