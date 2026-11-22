package cn.aiedge.erp.b2b.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 商城客户会话消息（{@code mall_chat_message}，迁移 {@code V11.707.0}）。
 *
 * <p>{@code sender_type} 只是审计与展示：BUYER / STAFF / AI / SYSTEM。
 * 人工与 AI 走同一张表、同一套投递规则，客户看到的是同一个窗口。</p>
 */
@Data
@TableName("mall_chat_message")
public class MallChatMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final String DIRECTION_IN = "IN";
    public static final String DIRECTION_OUT = "OUT";

    public static final String SENDER_BUYER = "BUYER";
    public static final String SENDER_STAFF = "STAFF";
    public static final String SENDER_AI = "AI";
    public static final String SENDER_SYSTEM = "SYSTEM";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private Long conversationId;

    private Long buyerId;

    /** IN 买家发来 / OUT 店铺发出 */
    private String direction;

    private String senderType;

    private Long senderId;

    private String senderName;

    private String content;

    /** 买家端幂等键 */
    private String clientMsgId;

    /** 接收方已读：OUT 看买家、IN 看客服 */
    private Integer readFlag;

    private LocalDateTime createdAt;
}
