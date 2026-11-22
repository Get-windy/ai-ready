package cn.aiedge.erp.b2b.service.impl;

import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.dto.MallChatDtos;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.event.BuyerChatMessageEvent;
import cn.aiedge.erp.b2b.event.StaffChatReplyEvent;
import cn.aiedge.erp.b2b.mapper.MallChatAiRuleMapper;
import cn.aiedge.erp.b2b.mapper.MallChatConversationMapper;
import cn.aiedge.erp.b2b.mapper.MallChatMessageMapper;
import cn.aiedge.erp.b2b.mapper.ShopUserMapper;
import cn.aiedge.erp.b2b.model.MallChatAiRule;
import cn.aiedge.erp.b2b.model.MallChatConversation;
import cn.aiedge.erp.b2b.model.MallChatMessage;
import cn.aiedge.erp.b2b.model.ShopUser;
import cn.aiedge.erp.b2b.service.MallChatService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 客户会话实现。
 *
 * <p><b>身份口径</b>：买家 = {@code shop_user.id}（登录会话），客服 = {@code sys_user.id}，
 * 租户 = {@code SecurityUtils.getCurrentTenantId()}；任何入参都不接受身份。</p>
 *
 * <p><b>AI 与人工同权</b>：AI 不是特殊角色，它的回复从集成接口进来，走同一条消息流；
 * 这里只决定「何时把委托交给 AI」以及「人工已回复时 AI 退场」。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MallChatServiceImpl implements MallChatService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_MESSAGE_PAGE = 50;
    private static final int NOTICE_REPEAT_HOURS = 8;

    private final MallChatConversationMapper conversationMapper;
    private final MallChatMessageMapper messageMapper;
    private final MallChatAiRuleMapper ruleMapper;
    private final ShopUserMapper shopUserMapper;
    private final SysUserMapper sysUserMapper;
    private final ApplicationEventPublisher eventPublisher;

    // ═══════════════ 买家侧 ═══════════════

    @Override
    public MallChatDtos.ConversationVO buyerConversation() {
        Long tenantId = requireTenantId();
        Long buyerId = requireBuyerId();
        MallChatConversation conversation = findConversation(tenantId, buyerId);
        return conversation == null ? null : toConversationVO(conversation);
    }

    @Override
    public long buyerUnread() {
        Long tenantId = requireTenantId();
        Long buyerId = requireBuyerId();
        MallChatConversation conversation = findConversation(tenantId, buyerId);
        return conversation == null || conversation.getBuyerUnread() == null
                ? 0L : conversation.getBuyerUnread();
    }

    @Override
    public PageResult<MallChatDtos.MessageVO> buyerMessages(Long beforeId, int pageSize) {
        Long tenantId = requireTenantId();
        Long buyerId = requireBuyerId();
        MallChatConversation conversation = findConversation(tenantId, buyerId);
        if (conversation == null) {
            return emptyPage();
        }
        return messagesOf(tenantId, conversation.getId(), beforeId, pageSize);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MallChatDtos.MessageVO buyerSend(MallChatDtos.SendRequest request) {
        Long tenantId = requireTenantId();
        Long buyerId = requireBuyerId();
        String content = requireContent(request);

        ShopUser buyer = shopUserMapper.selectById(buyerId);
        MallChatConversation conversation = getOrCreate(tenantId, buyerId, buyer);

        // 幂等：同一 clientMsgId 只入一条（重复点击/网络重试）
        if (StringUtils.hasText(request.getClientMsgId())) {
            MallChatMessage existing = messageMapper.selectOne(new LambdaQueryWrapper<MallChatMessage>()
                    .eq(MallChatMessage::getTenantId, tenantId)
                    .eq(MallChatMessage::getConversationId, conversation.getId())
                    .eq(MallChatMessage::getClientMsgId, request.getClientMsgId().trim()));
            if (existing != null) {
                return toMessageVO(existing);
            }
        }

        MallChatMessage message = insertMessage(tenantId, conversation, MallChatMessage.DIRECTION_IN,
                MallChatMessage.SENDER_BUYER, buyerId,
                buyer == null ? null : displayName(buyer),
                content, request.getClientMsgId());
        bumpConversation(conversation.getId(), tenantId, message);

        MallChatAiRule rule = ruleOf(tenantId);
        if (Boolean.TRUE.equals(rule.getEnabled())) {
            boolean working = isWorkingTime(rule, LocalTime.now());
            maybeSendOffHoursNotice(tenantId, conversation, rule, working);
            eventPublisher.publishEvent(new BuyerChatMessageEvent(
                    tenantId, buyerId, conversation.getPartyId(),
                    conversation.getBuyerName(), conversation.getId(), message.getId(),
                    content, earliestAiTime(tenantId, conversation.getId(), rule, working), null));
        }
        return toMessageVO(message);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void buyerMarkRead() {
        Long tenantId = requireTenantId();
        Long buyerId = requireBuyerId();
        MallChatConversation conversation = findConversation(tenantId, buyerId);
        if (conversation == null) {
            return;
        }
        messageMapper.update(null, new LambdaUpdateWrapper<MallChatMessage>()
                .eq(MallChatMessage::getTenantId, tenantId)
                .eq(MallChatMessage::getConversationId, conversation.getId())
                .eq(MallChatMessage::getDirection, MallChatMessage.DIRECTION_OUT)
                .eq(MallChatMessage::getReadFlag, 0)
                .set(MallChatMessage::getReadFlag, 1));
        conversationMapper.update(null, new LambdaUpdateWrapper<MallChatConversation>()
                .eq(MallChatConversation::getId, conversation.getId())
                .eq(MallChatConversation::getTenantId, tenantId)
                .set(MallChatConversation::getBuyerUnread, 0)
                .set(MallChatConversation::getUpdatedAt, LocalDateTime.now()));
    }

    // ═══════════════ 客服侧 ═══════════════

    @Override
    public PageResult<MallChatDtos.ConversationVO> staffConversations(int pageNum, int pageSize,
                                                                      String keyword, boolean unreadOnly) {
        Long tenantId = requireTenantId();
        int safePage = Math.max(1, pageNum);
        int safeSize = Math.min(Math.max(1, pageSize), MAX_PAGE_SIZE);

        LambdaQueryWrapper<MallChatConversation> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(MallChatConversation::getTenantId, tenantId)
                .gt(unreadOnly, MallChatConversation::getStaffUnread, 0)
                .and(StringUtils.hasText(keyword), w -> w
                        .like(MallChatConversation::getBuyerName, keyword)
                        .or()
                        .like(MallChatConversation::getLastMessagePreview, keyword))
                .orderByDesc(MallChatConversation::getLastMessageAt)
                .orderByDesc(MallChatConversation::getId);

        IPage<MallChatConversation> page = conversationMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        PageResult<MallChatDtos.ConversationVO> result = new PageResult<>();
        result.setRecords(page.getRecords().stream().map(this::toConversationVO).toList());
        result.setTotal(page.getTotal());
        result.setPage((int) page.getCurrent());
        result.setSize((int) page.getSize());
        return result;
    }

    @Override
    public long staffUnreadTotal() {
        Long tenantId = requireTenantId();
        List<MallChatConversation> rows = conversationMapper.selectList(
                new LambdaQueryWrapper<MallChatConversation>()
                        .eq(MallChatConversation::getTenantId, tenantId)
                        .gt(MallChatConversation::getStaffUnread, 0));
        return rows.stream()
                .mapToLong(c -> c.getStaffUnread() == null ? 0 : c.getStaffUnread())
                .sum();
    }

    @Override
    public PageResult<MallChatDtos.MessageVO> staffMessages(Long conversationId, Long beforeId, int pageSize) {
        Long tenantId = requireTenantId();
        requireConversation(tenantId, conversationId);
        return messagesOf(tenantId, conversationId, beforeId, pageSize);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MallChatDtos.MessageVO staffSend(Long conversationId, MallChatDtos.SendRequest request) {
        Long tenantId = requireTenantId();
        Long userId = StpUtil.getLoginIdAsLong();
        String content = requireContent(request);
        MallChatConversation conversation = requireConversation(tenantId, conversationId);

        MallChatMessage message = insertMessage(tenantId, conversation, MallChatMessage.DIRECTION_OUT,
                MallChatMessage.SENDER_STAFF, userId, staffName(userId), content, null);
        bumpConversation(conversation.getId(), tenantId, message);
        conversationMapper.update(null, new LambdaUpdateWrapper<MallChatConversation>()
                .eq(MallChatConversation::getId, conversation.getId())
                .eq(MallChatConversation::getTenantId, tenantId)
                .set(MallChatConversation::getAssignedUserId, userId));

        // 人已答复 ⇒ AI 退场：关闭该会话尚未完成的委托
        eventPublisher.publishEvent(new StaffChatReplyEvent(tenantId, conversation.getId(), null));
        return toMessageVO(message);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void staffMarkRead(Long conversationId) {
        Long tenantId = requireTenantId();
        MallChatConversation conversation = requireConversation(tenantId, conversationId);
        messageMapper.update(null, new LambdaUpdateWrapper<MallChatMessage>()
                .eq(MallChatMessage::getTenantId, tenantId)
                .eq(MallChatMessage::getConversationId, conversation.getId())
                .eq(MallChatMessage::getDirection, MallChatMessage.DIRECTION_IN)
                .eq(MallChatMessage::getReadFlag, 0)
                .set(MallChatMessage::getReadFlag, 1));
        conversationMapper.update(null, new LambdaUpdateWrapper<MallChatConversation>()
                .eq(MallChatConversation::getId, conversation.getId())
                .eq(MallChatConversation::getTenantId, tenantId)
                .set(MallChatConversation::getStaffUnread, 0)
                .set(MallChatConversation::getUpdatedAt, LocalDateTime.now()));
    }

    @Override
    public MallChatDtos.RuleRequest staffRule() {
        return toRuleDTO(ruleOf(requireTenantId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveRule(MallChatDtos.RuleRequest request) {
        Long tenantId = requireTenantId();
        if (request == null) {
            throw BusinessException.badRequest("规则不能为空");
        }
        MallChatAiRule rule = ruleOf(tenantId);
        rule.setTenantId(tenantId);
        if (request.getEnabled() != null) rule.setEnabled(request.getEnabled());
        if (StringUtils.hasText(request.getWorkStart())) rule.setWorkStart(request.getWorkStart());
        if (StringUtils.hasText(request.getWorkEnd())) rule.setWorkEnd(request.getWorkEnd());
        if (request.getWorkDelaySeconds() != null) rule.setWorkDelaySeconds(Math.max(0, request.getWorkDelaySeconds()));
        if (request.getOffDelaySeconds() != null) rule.setOffDelaySeconds(Math.max(0, request.getOffDelaySeconds()));
        if (request.getHumanWaitSeconds() != null) rule.setHumanWaitSeconds(Math.max(0, request.getHumanWaitSeconds()));
        rule.setOffHoursNotice(request.getOffHoursNotice());
        rule.setUpdatedAt(LocalDateTime.now());
        if (rule.getId() == null) {
            rule.setCreatedAt(LocalDateTime.now());
            ruleMapper.insert(rule);
        } else {
            ruleMapper.updateById(rule);
        }
    }

    // ═══════════════ 集成侧（AI） ═══════════════

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long appendOutbound(Long tenantId, Long buyerId, String senderType, Long senderId,
                               String senderName, String content) {
        if (tenantId == null || buyerId == null) {
            throw BusinessException.badRequest("tenantId / buyerId 不能为空");
        }
        if (!StringUtils.hasText(content)) {
            throw BusinessException.badRequest("消息内容不能为空");
        }
        ShopUser buyer = shopUserMapper.selectById(buyerId);
        MallChatConversation conversation = getOrCreate(tenantId, buyerId, buyer);
        MallChatMessage message = insertMessage(tenantId, conversation, MallChatMessage.DIRECTION_OUT,
                senderType, senderId, senderName, content.trim(), null);
        bumpConversation(conversation.getId(), tenantId, message);
        return message.getId();
    }

    // ═══════════════ 内部 ═══════════════

    private MallChatConversation findConversation(Long tenantId, Long buyerId) {
        return conversationMapper.selectOne(new LambdaQueryWrapper<MallChatConversation>()
                .eq(MallChatConversation::getTenantId, tenantId)
                .eq(MallChatConversation::getBuyerId, buyerId));
    }

    private MallChatConversation requireConversation(Long tenantId, Long conversationId) {
        MallChatConversation conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !tenantId.equals(conversation.getTenantId())) {
            throw BusinessException.notFound("会话不存在");
        }
        return conversation;
    }

    private MallChatConversation getOrCreate(Long tenantId, Long buyerId, ShopUser buyer) {
        MallChatConversation existing = findConversation(tenantId, buyerId);
        if (existing != null) {
            return existing;
        }
        LocalDateTime now = LocalDateTime.now();
        MallChatConversation conversation = new MallChatConversation();
        conversation.setId(IdWorker.getId());
        conversation.setTenantId(tenantId);
        conversation.setBuyerId(buyerId);
        conversation.setPartyId(buyer == null ? null : buyer.getPartyId());
        conversation.setBuyerName(buyer == null ? null : displayName(buyer));
        conversation.setStatus("OPEN");
        conversation.setBuyerUnread(0);
        conversation.setStaffUnread(0);
        conversation.setCreatedAt(now);
        conversation.setUpdatedAt(now);
        // ON CONFLICT DO NOTHING（并发首条消息时双方都会走到这里，唯一键兜底）
        conversationMapper.insertIfAbsent(conversation);
        MallChatConversation created = findConversation(tenantId, buyerId);
        if (created == null) {
            throw BusinessException.badRequest("会话创建失败，请重试");
        }
        return created;
    }

    private MallChatMessage insertMessage(Long tenantId, MallChatConversation conversation, String direction,
                                          String senderType, Long senderId, String senderName,
                                          String content, String clientMsgId) {
        MallChatMessage message = new MallChatMessage();
        message.setTenantId(tenantId);
        message.setConversationId(conversation.getId());
        message.setBuyerId(conversation.getBuyerId());
        message.setDirection(direction);
        message.setSenderType(senderType);
        message.setSenderId(senderId);
        message.setSenderName(senderName);
        message.setContent(content.trim());
        message.setClientMsgId(StringUtils.hasText(clientMsgId) ? clientMsgId.trim() : null);
        message.setReadFlag(0);
        message.setCreatedAt(LocalDateTime.now());
        messageMapper.insert(message);
        return message;
    }

    private void bumpConversation(Long conversationId, Long tenantId, MallChatMessage message) {
        LambdaUpdateWrapper<MallChatConversation> wrapper = new LambdaUpdateWrapper<MallChatConversation>()
                .eq(MallChatConversation::getId, conversationId)
                .eq(MallChatConversation::getTenantId, tenantId)
                .set(MallChatConversation::getLastMessageAt, message.getCreatedAt())
                .set(MallChatConversation::getLastMessagePreview, preview(message.getContent()))
                .set(MallChatConversation::getUpdatedAt, message.getCreatedAt());
        if (MallChatMessage.DIRECTION_IN.equals(message.getDirection())) {
            wrapper.setSql("staff_unread = staff_unread + 1");
        } else {
            wrapper.setSql("buyer_unread = buyer_unread + 1");
        }
        conversationMapper.update(null, wrapper);
    }

    private PageResult<MallChatDtos.MessageVO> messagesOf(Long tenantId, Long conversationId,
                                                          Long beforeId, int pageSize) {
        int size = Math.min(Math.max(1, pageSize), MAX_MESSAGE_PAGE);
        LambdaQueryWrapper<MallChatMessage> wrapper = new LambdaQueryWrapper<MallChatMessage>()
                .eq(MallChatMessage::getTenantId, tenantId)
                .eq(MallChatMessage::getConversationId, conversationId)
                .lt(beforeId != null && beforeId > 0, MallChatMessage::getId, beforeId)
                .orderByDesc(MallChatMessage::getId)
                .last("LIMIT " + size);
        List<MallChatDtos.MessageVO> records = messageMapper.selectList(wrapper).stream()
                .map(this::toMessageVO).toList();
        PageResult<MallChatDtos.MessageVO> result = new PageResult<>();
        result.setRecords(records);
        result.setTotal(records.size());
        result.setPage(1);
        result.setSize(size);
        return result;
    }

    /** 上班/下班与「人工刚回复」共同决定 AI 最早接手时间。 */
    private LocalDateTime earliestAiTime(Long tenantId, Long conversationId,
                                         MallChatAiRule rule, boolean working) {
        LocalDateTime now = LocalDateTime.now();
        int delay = working ? safeRule(rule).getWorkDelaySeconds() : safeRule(rule).getOffDelaySeconds();
        LocalDateTime availableAt = now.plusSeconds(Math.max(0, delay));

        MallChatMessage lastStaff = messageMapper.selectOne(new LambdaQueryWrapper<MallChatMessage>()
                .eq(MallChatMessage::getTenantId, tenantId)
                .eq(MallChatMessage::getConversationId, conversationId)
                .eq(MallChatMessage::getSenderType, MallChatMessage.SENDER_STAFF)
                .orderByDesc(MallChatMessage::getId)
                .last("LIMIT 1"));
        if (lastStaff != null) {
            LocalDateTime holdUntil = lastStaff.getCreatedAt()
                    .plusSeconds(Math.max(0, safeRule(rule).getHumanWaitSeconds()));
            if (holdUntil.isAfter(availableAt)) {
                availableAt = holdUntil;
            }
        }
        return availableAt;
    }

    /** 下班提示：同一段下班时间只发一次（8 小时内不重复同文）。 */
    private void maybeSendOffHoursNotice(Long tenantId, MallChatConversation conversation,
                                         MallChatAiRule rule, boolean working) {
        if (working || !StringUtils.hasText(rule.getOffHoursNotice())) {
            return;
        }
        LocalDateTime since = LocalDateTime.now().minusHours(NOTICE_REPEAT_HOURS);
        Long recent = messageMapper.selectCount(new LambdaQueryWrapper<MallChatMessage>()
                .eq(MallChatMessage::getTenantId, tenantId)
                .eq(MallChatMessage::getConversationId, conversation.getId())
                .eq(MallChatMessage::getSenderType, MallChatMessage.SENDER_SYSTEM)
                .ge(MallChatMessage::getCreatedAt, since));
        if (recent != null && recent > 0) {
            return;
        }
        MallChatMessage notice = insertMessage(tenantId, conversation, MallChatMessage.DIRECTION_OUT,
                MallChatMessage.SENDER_SYSTEM, null, "系统",
                rule.getOffHoursNotice(), null);
        bumpConversation(conversation.getId(), tenantId, notice);
    }

    private MallChatAiRule ruleOf(Long tenantId) {
        MallChatAiRule rule = ruleMapper.selectOne(new LambdaQueryWrapper<MallChatAiRule>()
                .eq(MallChatAiRule::getTenantId, tenantId));
        return rule == null ? defaults() : rule;
    }

    private MallChatAiRule safeRule(MallChatAiRule rule) {
        return rule == null ? defaults() : rule;
    }

    private MallChatAiRule defaults() {
        MallChatAiRule rule = new MallChatAiRule();
        rule.setEnabled(true);
        rule.setWorkStart("09:00");
        rule.setWorkEnd("18:00");
        rule.setWorkDelaySeconds(20);
        rule.setOffDelaySeconds(3600);
        rule.setHumanWaitSeconds(300);
        return rule;
    }

    private boolean isWorkingTime(MallChatAiRule rule, LocalTime now) {
        LocalTime start = parseTime(rule.getWorkStart(), LocalTime.of(9, 0));
        LocalTime end = parseTime(rule.getWorkEnd(), LocalTime.of(18, 0));
        if (start.equals(end)) {
            return true;
        }
        if (start.isBefore(end)) {
            return !now.isBefore(start) && now.isBefore(end);
        }
        // 跨午夜班次（如 22:00~06:00）
        return !now.isBefore(start) || now.isBefore(end);
    }

    private LocalTime parseTime(String raw, LocalTime fallback) {
        if (!StringUtils.hasText(raw)) {
            return fallback;
        }
        try {
            return LocalTime.parse(raw.trim());
        } catch (DateTimeParseException e) {
            return fallback;
        }
    }

    private String requireContent(MallChatDtos.SendRequest request) {
        if (request == null || !StringUtils.hasText(request.getContent())) {
            throw BusinessException.badRequest("消息内容不能为空");
        }
        String content = request.getContent().trim();
        if (content.length() > 5000) {
            throw BusinessException.badRequest("单条消息不能超过 5000 字");
        }
        return content;
    }

    private Long requireTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前店铺，请重新登录");
        }
        return tenantId;
    }

    private Long requireBuyerId() {
        if (!StpUtil.isLogin()) {
            throw BusinessException.unauthorized("请先登录后再使用客服会话");
        }
        return StpUtil.getLoginIdAsLong();
    }

    private String staffName(Long userId) {
        SysUser user = sysUserMapper.selectByIdIgnoreTenant(userId);
        return user == null || !StringUtils.hasText(user.getNickname())
                ? "客服" : user.getNickname();
    }

    private String displayName(ShopUser buyer) {
        if (StringUtils.hasText(buyer.getContactName())) {
            return buyer.getContactName();
        }
        if (StringUtils.hasText(buyer.getNickname())) {
            return buyer.getNickname();
        }
        return buyer.getUsername();
    }

    private String preview(String content) {
        if (content == null) {
            return null;
        }
        String flat = content.replaceAll("\\s+", " ").trim();
        return flat.length() <= 120 ? flat : flat.substring(0, 120);
    }

    private PageResult<MallChatDtos.MessageVO> emptyPage() {
        PageResult<MallChatDtos.MessageVO> result = new PageResult<>();
        result.setRecords(List.of());
        result.setTotal(0);
        result.setPage(1);
        result.setSize(0);
        return result;
    }

    private MallChatDtos.MessageVO toMessageVO(MallChatMessage message) {
        MallChatDtos.MessageVO vo = new MallChatDtos.MessageVO();
        vo.setId(message.getId());
        vo.setDirection(message.getDirection());
        vo.setSenderType(message.getSenderType());
        vo.setSenderName(message.getSenderName());
        vo.setContent(message.getContent());
        vo.setRead(message.getReadFlag() != null && message.getReadFlag() == 1);
        vo.setCreatedAt(message.getCreatedAt());
        return vo;
    }

    private MallChatDtos.ConversationVO toConversationVO(MallChatConversation conversation) {
        MallChatDtos.ConversationVO vo = new MallChatDtos.ConversationVO();
        vo.setId(conversation.getId());
        vo.setBuyerId(conversation.getBuyerId());
        vo.setBuyerName(conversation.getBuyerName());
        vo.setStatus(conversation.getStatus());
        vo.setAssignedUserId(conversation.getAssignedUserId());
        vo.setLastMessagePreview(conversation.getLastMessagePreview());
        vo.setLastMessageAt(conversation.getLastMessageAt());
        vo.setBuyerUnread(conversation.getBuyerUnread());
        vo.setStaffUnread(conversation.getStaffUnread());
        return vo;
    }

    private MallChatDtos.RuleRequest toRuleDTO(MallChatAiRule rule) {
        MallChatAiRule safe = safeRule(rule);
        MallChatDtos.RuleRequest dto = new MallChatDtos.RuleRequest();
        dto.setEnabled(safe.getEnabled());
        dto.setWorkStart(safe.getWorkStart());
        dto.setWorkEnd(safe.getWorkEnd());
        dto.setWorkDelaySeconds(safe.getWorkDelaySeconds());
        dto.setOffDelaySeconds(safe.getOffDelaySeconds());
        dto.setHumanWaitSeconds(safe.getHumanWaitSeconds());
        dto.setOffHoursNotice(safe.getOffHoursNotice());
        return dto;
    }
}
