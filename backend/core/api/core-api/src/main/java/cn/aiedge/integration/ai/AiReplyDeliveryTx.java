package cn.aiedge.integration.ai;

import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.erp.b2b.service.MallChatService;
import cn.aiedge.integration.ai.mapper.AiHandoffMapper;
import cn.aiedge.integration.ai.mapper.AiReplyDeliveryMapper;
import cn.aiedge.integration.ai.model.AiHandoff;
import cn.aiedge.integration.ai.model.AiReplyDelivery;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 回信投递的事务边界：写投递记录 + 写客户会话消息 + 委托置为已回复，要么全成、要么全不成。
 *
 * <p><b>AI 与人工同一条消息流</b>：回信不是"另发一条通知"，而是以当前 AI 操作员账号身份
 * 进入买家会话窗口（{@code sender_type=AI}，发送人就是登录账号）。
 * 鉴权、幂等、可达性都与人工客服完全一致。</p>
 *
 * <p>拆成独立 Bean 而不是本类内部调用 {@code @Transactional} 方法：同类自调用不经过代理，
 * 注解会静默失效。幂等键冲突（{@code uk_ai_reply_delivery}）由外层
 * {@link AiReplyService} 捕获后返回首次投递结果。</p>
 */
@Service
@RequiredArgsConstructor
public class AiReplyDeliveryTx {

    private final AiReplyDeliveryMapper deliveryMapper;
    private final AiHandoffMapper handoffMapper;
    private final MallChatService mallChatService;
    private final SysUserMapper sysUserMapper;

    @Transactional(rollbackFor = Exception.class)
    public AiReplyDelivery deliver(AiReplyDelivery delivery) {
        deliveryMapper.insert(delivery);

        Long senderId = StpUtil.getLoginIdAsLong();
        Long messageId = mallChatService.appendOutbound(
                delivery.getTenantId(),
                delivery.getBuyerId(),
                "AI",
                senderId,
                senderName(senderId),
                delivery.getContent());
        if (messageId == null) {
            // 绝不把「没投递」记成已发送；抛错让整笔回滚
            throw new IntegrationApiException(IntegrationErrorCode.INTERNAL_ERROR,
                    "回信投递失败：无法写入客户会话");
        }

        LocalDateTime now = LocalDateTime.now();
        delivery.setMessageId(String.valueOf(messageId));
        delivery.setSentAt(now);
        delivery.setStatus("SENT");
        deliveryMapper.updateById(delivery);

        if (delivery.getHandoffNo() != null) {
            // 回信成功即「已回复」——状态事实由本方掌握，不等调用方二次回执
            handoffMapper.update(null, new LambdaUpdateWrapper<AiHandoff>()
                    .eq(AiHandoff::getTenantId, delivery.getTenantId())
                    .eq(AiHandoff::getHandoffNo, delivery.getHandoffNo())
                    .in(AiHandoff::getStatus, AiHandoff.STATUS_PENDING, AiHandoff.STATUS_PROCESSING)
                    .set(AiHandoff::getStatus, AiHandoff.STATUS_REPLIED)
                    .set(AiHandoff::getLeaseOwner, null)
                    .set(AiHandoff::getLeaseExpiresAt, null)
                    .set(AiHandoff::getUpdatedAt, now));
        }
        return delivery;
    }

    /** 发送人显示名 = AI 操作员账号本身，不做「AI 客服」之类的匿名化。 */
    private String senderName(Long userId) {
        SysUser user = sysUserMapper.selectByIdIgnoreTenant(userId);
        if (user == null) {
            return "客服";
        }
        if (StringUtils.hasText(user.getNickname())) {
            return user.getNickname();
        }
        return user.getUsername();
    }
}
