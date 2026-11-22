package cn.aiedge.integration.ai;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.erp.b2b.mapper.ShopUserMapper;
import cn.aiedge.erp.b2b.model.ShopUser;
import cn.aiedge.integration.ai.mapper.AiHandoffMapper;
import cn.aiedge.integration.ai.mapper.AiReplyDeliveryMapper;
import cn.aiedge.integration.ai.model.AiHandoff;
import cn.aiedge.integration.ai.model.AiReplyDelivery;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 链路 C：we-x 的回信交回 AI-Ready，由本方通过商城通道发给对应买家。
 *
 * <p>投递对象一定从会话/委托数据解析，**不接受调用方自报 buyer_id**；
 * 非本租户的数据被租户插件与本服务的显式条件双重过滤。</p>
 *
 * <p>幂等：{@code wex_reply_id} 是幂等键。重复提交返回首次投递结果，
 * 不会给客户再发一条（含并发重复提交：唯一键冲突后回读已投递记录）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiReplyService {

    private final AiReplyDeliveryMapper deliveryMapper;
    private final AiHandoffMapper handoffMapper;
    private final ShopUserMapper shopUserMapper;
    private final AiReplyDeliveryTx deliveryTx;

    public Map<String, Object> send(AiHandoffDtos.ReplyRequest request) {
        Long tenantId = requireTenantId();
        validate(request);

        AiReplyDelivery delivered = findDelivered(tenantId, request.wexReplyId());
        if (delivered != null) {
            return toView(delivered, true);
        }

        Target target = resolveTarget(tenantId, request);

        AiReplyDelivery delivery = new AiReplyDelivery();
        delivery.setTenantId(tenantId);
        delivery.setWexReplyId(request.wexReplyId().trim());
        delivery.setHandoffNo(target.handoffNo());
        delivery.setConversationId(target.conversationId());
        delivery.setCustomerId(target.customerId());
        delivery.setBuyerId(target.buyerId());
        delivery.setContent(request.content());
        delivery.setDecidedBy(request.decidedBy());
        delivery.setStatus("PENDING");
        delivery.setCreatedAt(LocalDateTime.now());

        try {
            delivered = deliveryTx.deliver(delivery);
        } catch (DuplicateKeyException e) {
            // 并发重复提交：唯一键兜底，回读首次结果，不重复发送
            delivered = findDelivered(tenantId, request.wexReplyId());
            if (delivered == null) {
                throw e;
            }
            return toView(delivered, true);
        }
        return toView(delivered, false);
    }

    private void validate(AiHandoffDtos.ReplyRequest request) {
        if (request == null) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "请求体不能为空");
        }
        if (!StringUtils.hasText(request.wexReplyId())) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "wex_reply_id 不能为空（幂等键）");
        }
        if (!StringUtils.hasText(request.content())) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "content 不能为空");
        }
        if (!StringUtils.hasText(request.decidedBy())) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "decided_by 不能为空（对客发送必须可追溯）");
        }
        if (!StringUtils.hasText(request.handoffNo())
                && (!StringUtils.hasText(request.conversationId()) || request.customerId() == null)) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "缺少 handoff_no 时，conversation_id 与 customer_id 必须提供");
        }
    }

    private Target resolveTarget(Long tenantId, AiHandoffDtos.ReplyRequest request) {
        if (StringUtils.hasText(request.handoffNo())) {
            AiHandoff handoff = handoffMapper.selectOne(new LambdaQueryWrapper<AiHandoff>()
                    .eq(AiHandoff::getTenantId, tenantId)
                    .eq(AiHandoff::getHandoffNo, request.handoffNo().trim()));
            if (handoff == null) {
                throw new IntegrationApiException(IntegrationErrorCode.HANDOFF_NOT_FOUND,
                        "委托不存在：" + request.handoffNo());
            }
            if (StringUtils.hasText(request.conversationId())
                    && !Objects.equals(request.conversationId().trim(), handoff.getConversationId())) {
                throw new IntegrationApiException(IntegrationErrorCode.CONVERSATION_MISMATCH,
                        "conversation_id 与委托不匹配");
            }
            if (request.customerId() != null && handoff.getCustomerId() != null
                    && !Objects.equals(request.customerId(), handoff.getCustomerId())) {
                throw new IntegrationApiException(IntegrationErrorCode.CONVERSATION_MISMATCH,
                        "customer_id 与委托不匹配");
            }
            if (AiHandoff.STATUS_CLOSED.equals(handoff.getStatus())) {
                throw new IntegrationApiException(IntegrationErrorCode.HANDOFF_STATE_INVALID,
                        "委托已关闭，不能再回复：" + handoff.getHandoffNo());
            }
            if (handoff.getBuyerId() == null) {
                throw new IntegrationApiException(IntegrationErrorCode.CUSTOMER_NOT_FOUND,
                        "委托未关联买家，无法投递");
            }
            return new Target(handoff.getHandoffNo(), handoff.getConversationId(),
                    handoff.getCustomerId(), handoff.getBuyerId());
        }

        // 纯主动消息：按 ERP 客户找商城买家（shop_user.party_id = biz_party.id）
        ShopUser buyer = findBuyer(tenantId, request.customerId());
        if (buyer == null) {
            throw new IntegrationApiException(IntegrationErrorCode.CUSTOMER_NOT_FOUND,
                    "该客户没有可投递的商城买家账号：" + request.customerId());
        }
        return new Target(null, request.conversationId().trim(),
                request.customerId(), buyer.getId());
    }

    private ShopUser findBuyer(Long tenantId, Long customerId) {
        List<ShopUser> buyers = shopUserMapper.selectList(new LambdaQueryWrapper<ShopUser>()
                .eq(ShopUser::getTenantId, tenantId)
                .eq(ShopUser::getPartyId, customerId)
                .orderByDesc(ShopUser::getId));
        return buyers.isEmpty() ? null : buyers.get(0);
    }

    private AiReplyDelivery findDelivered(Long tenantId, String wexReplyId) {
        return deliveryMapper.selectOne(new LambdaQueryWrapper<AiReplyDelivery>()
                .eq(AiReplyDelivery::getTenantId, tenantId)
                .eq(AiReplyDelivery::getWexReplyId, wexReplyId.trim()));
    }

    private Map<String, Object> toView(AiReplyDelivery delivery, boolean duplicate) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sent", "SENT".equals(delivery.getStatus()));
        out.put("message_id", delivery.getMessageId());
        out.put("sent_at", delivery.getSentAt());
        out.put("duplicate", duplicate);
        return out;
    }

    private Long requireTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw new IntegrationApiException(IntegrationErrorCode.UNAUTHORIZED,
                    "无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    private record Target(String handoffNo, String conversationId, Long customerId,
                          Long buyerId) {
    }
}
