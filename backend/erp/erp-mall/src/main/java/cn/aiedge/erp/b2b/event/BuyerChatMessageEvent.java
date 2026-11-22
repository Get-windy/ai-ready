package cn.aiedge.erp.b2b.event;

import java.time.LocalDateTime;

/**
 * 买家在商城会话里发来一条消息。
 *
 * <p>由商城模块发布、由集成模块监听（core-api 依赖 erp-mall，反向不依赖），
 * 监听方据此登记委托；{@code availableAt} 已按 AI 应答节奏算好：
 * 上班延迟、下班延迟、人工刚回复的等待，都在发布前定稿。</p>
 */
public record BuyerChatMessageEvent(
        Long tenantId,
        Long buyerId,
        Long partyId,
        String buyerName,
        Long conversationId,
        Long chatMessageId,
        String content,
        LocalDateTime availableAt,
        LocalDateTime deadlineAt
) {
}
