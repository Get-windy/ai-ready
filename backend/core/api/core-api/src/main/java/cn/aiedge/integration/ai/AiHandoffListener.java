package cn.aiedge.integration.ai;

import cn.aiedge.erp.b2b.event.BuyerChatMessageEvent;
import cn.aiedge.erp.b2b.event.StaffChatReplyEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 把商城的客户会话事件翻译成委托动作。
 *
 * <p>放在集成模块而不是商城模块：{@code core-api} 依赖 {@code erp-mall}，
 * 反向不依赖，事件是本模块唯一的「向上通知」手段，避免模块环。</p>
 *
 * <p>同步监听、参与调用方事务：登记委托失败会让买家消息回滚 ——
 * 宁可让买家重试，也不产生「消息进了、却永远不会被处理」的静默丢失。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiHandoffListener {

    private final AiHandoffService handoffService;

    @EventListener
    public void onBuyerMessage(BuyerChatMessageEvent event) {
        handoffService.enqueue(
                event.tenantId(),
                event.buyerId(),
                event.partyId(),
                event.buyerName(),
                String.valueOf(event.conversationId()),
                "chat:" + event.chatMessageId(),
                event.content(),
                "normal",
                null,
                event.deadlineAt(),
                event.availableAt());
        log.debug("已登记委托: conversation={}, message={}", event.conversationId(), event.chatMessageId());
    }

    @EventListener
    public void onStaffReply(StaffChatReplyEvent event) {
        int closed = handoffService.closeOpenForConversation(
                event.tenantId(), String.valueOf(event.conversationId()), "人工已回复");
        if (closed > 0) {
            log.info("人工已回复，关闭 {} 条待处理委托: conversation={}",
                    closed, event.conversationId());
        }
    }
}
