package cn.aiedge.erp.b2b.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 商城客户会话（{@code mall_chat_conversation}，迁移 {@code V11.707.0}）。
 *
 * <p>一个买家在一家店只有一条会话（MVP）；买家提问、人工回复、AI 回复都落在这条线程里。</p>
 */
@Data
@TableName("mall_chat_conversation")
public class MallChatConversation implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    /** 买家 = shop_user.id */
    private Long buyerId;

    /** ERP 客户 = biz_party.id */
    private Long partyId;

    private String buyerName;

    /** OPEN / CLOSED */
    private String status;

    /** 当前接手的人工客服 = sys_user.id；AI 不占这个字段 */
    private Long assignedUserId;

    private LocalDateTime lastMessageAt;

    private String lastMessagePreview;

    /** 买家未读（店铺/AI 发出） */
    private Integer buyerUnread;

    /** 客服未读（买家发来） */
    private Integer staffUnread;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
