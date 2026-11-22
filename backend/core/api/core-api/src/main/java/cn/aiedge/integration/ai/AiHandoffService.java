package cn.aiedge.integration.ai;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.integration.ai.mapper.AiHandoffMapper;
import cn.aiedge.integration.ai.model.AiHandoff;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 客户询问委托队列（契约链路 B2：we-x 主动拉取）。
 *
 * <p><b>状态唯一权威在本服务</b>：{@code PENDING → PROCESSING → REPLIED / CLOSED}。
 * 领取方只拿租约；租约到期（{@code lease_expires_at}）后委托重新可见，
 * 因此「至少一次投递」由调用方按 {@code message_id} 去重兜底。</p>
 *
 * <p>租户由 Sa-Token 会话决定（与 /api/integration/v1/* 其余端点一致），
 * 不接受调用方传入 tenant_id；MyBatis-Plus 租户插件同时兜底过滤。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiHandoffService {

    private static final int DEFAULT_LEASE_SECONDS = 120;
    private static final int MIN_LEASE_SECONDS = 30;
    private static final int MAX_LEASE_SECONDS = 600;
    private static final int MAX_WAIT_SECONDS = 25;
    private static final int MAX_LIMIT = 50;

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final AiHandoffMapper handoffMapper;

    /**
     * 长轮询拉取可领取的委托。
     *
     * <p>阻塞到有数据或 {@code wait} 秒超时；空队列返回空数组（契约要求不得返回 500）。
     * 单机 we-x 的并发很低，这里用同步短睡轮询而不是 DeferredResult：
     * 连接语义与 nginx 的 {@code proxy_read_timeout} 一致，实现少一层线程池。</p>
     *
     * @param waitSeconds 0~25，0 表示立即返回
     * @param limit       1~50
     */
    public List<AiHandoff> pending(int waitSeconds, int limit) {
        Long tenantId = requireTenantId();
        int wait = Math.min(Math.max(0, waitSeconds), MAX_WAIT_SECONDS);
        int size = Math.min(Math.max(1, limit), MAX_LIMIT);
        long deadline = System.nanoTime() + wait * 1_000_000_000L;

        while (true) {
            List<AiHandoff> rows = queryClaimable(tenantId, size);
            if (!rows.isEmpty() || System.nanoTime() >= deadline) {
                return rows;
            }
            try {
                Thread.sleep(1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return List.of();
            }
        }
    }

    /**
     * 领取委托（租约）。相同持有者重复 ack 视为幂等；被他人持有且未到期返回 409。
     */
    public AiHandoff ack(Long id, Integer leaseSeconds) {
        Long tenantId = requireTenantId();
        Long userId = StpUtil.getLoginIdAsLong();
        int lease = Math.min(Math.max(
                leaseSeconds == null ? DEFAULT_LEASE_SECONDS : leaseSeconds,
                MIN_LEASE_SECONDS), MAX_LEASE_SECONDS);

        AiHandoff existing = handoffMapper.selectById(id);
        if (existing == null || !Objects.equals(existing.getTenantId(), tenantId)) {
            throw new IntegrationApiException(IntegrationErrorCode.HANDOFF_NOT_FOUND, "委托不存在");
        }
        if (isTerminal(existing.getStatus())) {
            throw new IntegrationApiException(IntegrationErrorCode.HANDOFF_STATE_INVALID,
                    "委托已结束（" + existing.getStatus() + "），不能领取");
        }

        LocalDateTime now = LocalDateTime.now();
        int updated = handoffMapper.update(null, new LambdaUpdateWrapper<AiHandoff>()
                .eq(AiHandoff::getId, id)
                .eq(AiHandoff::getTenantId, tenantId)
                .and(w -> w.eq(AiHandoff::getStatus, AiHandoff.STATUS_PENDING)
                        .or()
                        .eq(AiHandoff::getStatus, AiHandoff.STATUS_PROCESSING)
                        .le(AiHandoff::getLeaseExpiresAt, now))
                .set(AiHandoff::getStatus, AiHandoff.STATUS_PROCESSING)
                .set(AiHandoff::getLeaseOwner, userId)
                .set(AiHandoff::getLeaseExpiresAt, now.plusSeconds(lease))
                .set(AiHandoff::getUpdatedAt, now));

        if (updated == 0) {
            // 条件更新没命中：要么被别的实例抢走，要么本来就是我们持有（重复 ack）
            if (Objects.equals(existing.getLeaseOwner(), userId)
                    && existing.getLeaseExpiresAt() != null
                    && existing.getLeaseExpiresAt().isAfter(now)) {
                return existing;
            }
            throw new IntegrationApiException(IntegrationErrorCode.HANDOFF_LEASED,
                    "委托已被其他实例领取，租约到期后可重新领取");
        }
        return handoffMapper.selectById(id);
    }

    /**
     * 回执：{@code REPLIED}（已回复）或 {@code CLOSED}（已关闭）。
     * 目标状态与当前一致按幂等成功处理。
     */
    public AiHandoff result(Long id, String status, String note) {
        Long tenantId = requireTenantId();
        Long userId = StpUtil.getLoginIdAsLong();
        String target = status == null ? "" : status.trim().toUpperCase();
        if (!AiHandoff.STATUS_REPLIED.equals(target) && !AiHandoff.STATUS_CLOSED.equals(target)) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "status 只能是 REPLIED 或 CLOSED");
        }

        AiHandoff existing = handoffMapper.selectById(id);
        if (existing == null || !Objects.equals(existing.getTenantId(), tenantId)) {
            throw new IntegrationApiException(IntegrationErrorCode.HANDOFF_NOT_FOUND, "委托不存在");
        }
        if (target.equals(existing.getStatus())) {
            return existing;
        }
        if (AiHandoff.STATUS_CLOSED.equals(existing.getStatus())) {
            throw new IntegrationApiException(IntegrationErrorCode.HANDOFF_STATE_INVALID,
                    "委托已关闭，不能改成 " + target);
        }
        boolean leasedByOther = existing.getLeaseOwner() != null
                && !Objects.equals(existing.getLeaseOwner(), userId)
                && existing.getLeaseExpiresAt() != null
                && existing.getLeaseExpiresAt().isAfter(LocalDateTime.now());
        if (leasedByOther) {
            throw new IntegrationApiException(IntegrationErrorCode.HANDOFF_LEASED,
                    "委托当前由其他实例处理中");
        }

        LocalDateTime now = LocalDateTime.now();
        handoffMapper.update(null, new LambdaUpdateWrapper<AiHandoff>()
                .eq(AiHandoff::getId, id)
                .eq(AiHandoff::getTenantId, tenantId)
                .set(AiHandoff::getStatus, target)
                .set(AiHandoff::getResultNote, note)
                .set(AiHandoff::getLeaseOwner, null)
                .set(AiHandoff::getLeaseExpiresAt, null)
                .set(AiHandoff::getUpdatedAt, now));
        return handoffMapper.selectById(id);
    }

    /**
     * 登记一条委托（内部调用：商城买家提问入口接入后由它触发）。
     *
     * <p>幂等：同一 {@code messageId} 重复登记返回已有委托，不新建。
     * 当前没有 HTTP 入口 —— 委托的输入源是商城买家提问，接口层不做「让外部系统伪造客户询问」的口子。</p>
     */
    public AiHandoff enqueue(Long tenantId, Long buyerId, Long customerId, String customerName,
                             String conversationId, String messageId, String content, String priority,
                             String relatedOrderNo, LocalDateTime deadlineAt, LocalDateTime availableAt) {
        if (tenantId == null) {
            throw new IntegrationApiException(IntegrationErrorCode.UNAUTHORIZED,
                    "无法确定当前租户，请重新登录");
        }
        if (buyerId == null || !StringUtils.hasText(conversationId)
                || !StringUtils.hasText(messageId) || !StringUtils.hasText(content)) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "buyerId、conversationId、messageId、content 不能为空");
        }

        AiHandoff duplicated = handoffMapper.selectOne(new LambdaQueryWrapper<AiHandoff>()
                .eq(AiHandoff::getTenantId, tenantId)
                .eq(AiHandoff::getMessageId, messageId));
        if (duplicated != null) {
            return duplicated;
        }

        LocalDateTime now = LocalDateTime.now();
        AiHandoff handoff = new AiHandoff();
        handoff.setTenantId(tenantId);
        handoff.setHandoffNo("H" + DAY.format(LocalDate.now()) + "-"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase());
        handoff.setConversationId(conversationId);
        handoff.setMessageId(messageId);
        handoff.setBuyerId(buyerId);
        handoff.setCustomerId(customerId);
        handoff.setCustomerName(customerName);
        handoff.setContent(content);
        handoff.setPriority(StringUtils.hasText(priority) ? priority : "normal");
        handoff.setRelatedOrderNo(relatedOrderNo);
        handoff.setDeadlineAt(deadlineAt);
        handoff.setAvailableAt(availableAt);
        handoff.setStatus(AiHandoff.STATUS_PENDING);
        handoff.setCreatedAt(now);
        handoff.setUpdatedAt(now);
        handoffMapper.insert(handoff);
        return handoff;
    }

    /**
     * 人工已回复：关闭该会话尚未完成的委托，让 AI 退场。
     *
     * <p>幂等：没有开放中的委托时返回 0，不报错。</p>
     */
    public int closeOpenForConversation(Long tenantId, String conversationId, String note) {
        if (tenantId == null || !StringUtils.hasText(conversationId)) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        return handoffMapper.update(null, new LambdaUpdateWrapper<AiHandoff>()
                .eq(AiHandoff::getTenantId, tenantId)
                .eq(AiHandoff::getConversationId, conversationId)
                .in(AiHandoff::getStatus, AiHandoff.STATUS_PENDING, AiHandoff.STATUS_PROCESSING)
                .set(AiHandoff::getStatus, AiHandoff.STATUS_CLOSED)
                .set(AiHandoff::getResultNote, note)
                .set(AiHandoff::getLeaseOwner, null)
                .set(AiHandoff::getLeaseExpiresAt, null)
                .set(AiHandoff::getUpdatedAt, now));
    }

    /** 对外响应：字段名与契约 §2.2 一致，不暴露内部 buyer_id。 */
    public Map<String, Object> toView(AiHandoff h) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", h.getId());
        out.put("handoff_no", h.getHandoffNo());
        out.put("conversation_id", h.getConversationId());
        out.put("customer_id", h.getCustomerId());
        out.put("customer_name", h.getCustomerName());
        out.put("content", h.getContent());
        out.put("message_id", h.getMessageId());
        out.put("priority", h.getPriority());
        out.put("related_order_no", h.getRelatedOrderNo());
        out.put("status", h.getStatus());
        out.put("created_at", h.getCreatedAt());
        out.put("deadline_at", h.getDeadlineAt());
        out.put("available_at", h.getAvailableAt());
        return out;
    }

    private List<AiHandoff> queryClaimable(Long tenantId, int size) {
        LocalDateTime now = LocalDateTime.now();
        return handoffMapper.selectList(new LambdaQueryWrapper<AiHandoff>()
                .eq(AiHandoff::getTenantId, tenantId)
                .and(w -> w.eq(AiHandoff::getStatus, AiHandoff.STATUS_PENDING)
                        .or()
                        .eq(AiHandoff::getStatus, AiHandoff.STATUS_PROCESSING)
                        .le(AiHandoff::getLeaseExpiresAt, now))
                // AI 应答节奏：未到 available_at 的委托不投递
                .and(w -> w.isNull(AiHandoff::getAvailableAt)
                        .or()
                        .le(AiHandoff::getAvailableAt, now))
                .orderByAsc(AiHandoff::getCreatedAt)
                .last("LIMIT " + size));
    }

    private boolean isTerminal(String status) {
        return AiHandoff.STATUS_REPLIED.equals(status) || AiHandoff.STATUS_CLOSED.equals(status);
    }

    private Long requireTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw new IntegrationApiException(IntegrationErrorCode.UNAUTHORIZED,
                    "无法确定当前租户，请重新登录");
        }
        return tenantId;
    }
}
