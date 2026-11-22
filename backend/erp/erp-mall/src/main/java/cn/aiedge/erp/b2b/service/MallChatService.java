package cn.aiedge.erp.b2b.service;

import cn.aiedge.erp.b2b.dto.MallChatDtos;
import cn.aiedge.erp.b2b.dto.PageResult;

/**
 * 商城客户会话：买家、人工客服、AI 三方共处同一窗口。
 *
 * <p>买家消息会按 AI 应答节奏登记委托；人工回复会让 AI 退场；
 * AI 回复通过独立集成接口进入同一消息流 —— 三者权限与投递口径一致。</p>
 */
public interface MallChatService {

    // ───────── 买家侧（身份 = 当前 shop_user 会话） ─────────

    /** 当前买家的会话（没有则返回 null，由首次发送创建）。 */
    MallChatDtos.ConversationVO buyerConversation();

    /** 买家未读数（客服/AI 尚未被看到的消息数）。 */
    long buyerUnread();

    PageResult<MallChatDtos.MessageVO> buyerMessages(Long beforeId, int pageSize);

    /** 买家发送；同一 clientMsgId 幂等。 */
    MallChatDtos.MessageVO buyerSend(MallChatDtos.SendRequest request);

    void buyerMarkRead();

    // ───────── 客服侧（身份 = 当前 sys_user 会话） ─────────

    PageResult<MallChatDtos.ConversationVO> staffConversations(int pageNum, int pageSize,
                                                               String keyword, boolean unreadOnly);

    /** 客服侧总未读（工作台角标）。 */
    long staffUnreadTotal();

    PageResult<MallChatDtos.MessageVO> staffMessages(Long conversationId, Long beforeId, int pageSize);

    /** 人工回复：落同一条消息流，并通知集成侧让 AI 退场。 */
    MallChatDtos.MessageVO staffSend(Long conversationId, MallChatDtos.SendRequest request);

    void staffMarkRead(Long conversationId);

    MallChatDtos.RuleRequest staffRule();

    void saveRule(MallChatDtos.RuleRequest request);

    // ───────── 集成侧（AI 同事） ─────────

    /**
     * 以店铺身份发出一条消息（AI 回复）。
     *
     * @return 新消息 ID
     */
    Long appendOutbound(Long tenantId, Long buyerId, String senderType, Long senderId,
                        String senderName, String content);
}
