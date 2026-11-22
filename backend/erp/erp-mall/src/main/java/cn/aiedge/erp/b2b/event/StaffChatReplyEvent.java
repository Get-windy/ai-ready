package cn.aiedge.erp.b2b.event;

/**
 * 人工客服在会话里回复了客户。
 *
 * <p>监听方据此让 AI 退场：关闭该会话尚未完成的委托，避免「人已答复、AI 又回一遍」。
 * 事件只带标识，不传业务对象，避免跨模块共享实体。</p>
 */
public record StaffChatReplyEvent(Long tenantId, Long conversationId, String handoffNo) {
}
