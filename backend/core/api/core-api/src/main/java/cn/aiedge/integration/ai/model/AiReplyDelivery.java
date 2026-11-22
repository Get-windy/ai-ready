package cn.aiedge.integration.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 回信投递记录（{@code ai_reply_delivery}，迁移 {@code V11.706.0}）。
 *
 * <p>{@code wex_reply_id} 与租户一起构成唯一键：同一回复重复提交只投递一次，
 * 返回首次投递结果（验收场景 4）。</p>
 */
@Data
@TableName("ai_reply_delivery")
public class AiReplyDelivery implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    /** 幂等键：we-x 侧回复 ID */
    private String wexReplyId;

    private String handoffNo;

    private String conversationId;

    private Long customerId;

    /** 投递对象 = shop_user.id */
    private Long buyerId;

    private String content;

    /** 人工确认人 */
    private String decidedBy;

    /** 投递后的商城消息 ID（mall_buyer_message.id） */
    private String messageId;

    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime sentAt;
}
