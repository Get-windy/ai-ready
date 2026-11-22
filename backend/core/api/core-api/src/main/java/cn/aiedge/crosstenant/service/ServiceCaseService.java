package cn.aiedge.crosstenant.service;

import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.crosstenant.dto.ServiceCaseDtos;
import cn.aiedge.crosstenant.mapper.ServiceCaseMapper;
import cn.aiedge.crosstenant.mapper.ServiceCaseMessageMapper;
import cn.aiedge.crosstenant.mapper.ServiceCaseParticipantMapper;
import cn.aiedge.crosstenant.model.ServiceCase;
import cn.aiedge.crosstenant.model.ServiceCaseMessage;
import cn.aiedge.crosstenant.model.ServiceCaseParticipant;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 客户服务协同案件。
 *
 * <p>一个客户问题是一条 case；链路参与者（经销商/分销/厂家）被逐跳邀请进同一条线程。
 * 每一跳都要求双方已有「协同管道」同意（{@code tenant_link.share_channel}），
 * 平台只提供聚合与追溯，不预定义处理流程。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ServiceCaseService {

    private final ServiceCaseMapper caseMapper;
    private final ServiceCaseParticipantMapper participantMapper;
    private final ServiceCaseMessageMapper messageMapper;
    private final TenantLinkService tenantLinkService;
    private final SysUserMapper sysUserMapper;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> create(ServiceCaseDtos.CreateRequest request) {
        Long me = requireTenantId();
        if (request == null || !StringUtils.hasText(request.getTitle())) {
            throw BusinessException.badRequest("title 不能为空");
        }
        LocalDateTime now = LocalDateTime.now();
        ServiceCase row = new ServiceCase();
        row.setTitle(request.getTitle());
        row.setStatus("OPEN");
        row.setProductId(request.getProductId());
        row.setOrderNo(request.getOrderNo());
        row.setBatchNo(request.getBatchNo());
        row.setCustomerName(request.getCustomerName());
        row.setCustomerPhone(request.getCustomerPhone());
        row.setCreatedByTenant(me);
        row.setCreatedByUser(loginUserId());
        row.setCreateTime(now);
        row.setUpdateTime(now);
        caseMapper.insert(row);

        ServiceCaseParticipant owner = new ServiceCaseParticipant();
        owner.setCaseId(row.getId());
        owner.setTenantId(me);
        owner.setRole("OWNER");
        owner.setJoinedAt(now);
        participantMapper.insert(owner);
        return caseView(row);
    }

    /** 邀请关联方加入案件；要求与对方已达成协同管道同意。 */
    @Transactional(rollbackFor = Exception.class)
    public void invite(Long caseId, ServiceCaseDtos.InviteRequest request) {
        Long me = requireTenantId();
        requireParticipant(caseId, me);
        if (request == null || request.getTenantId() == null) {
            throw BusinessException.badRequest("tenantId 不能为空");
        }
        if (Objects.equals(me, request.getTenantId())) {
            return;
        }
        tenantLinkService.requireActive(me, request.getTenantId(), TenantLinkService.Feature.CHANNEL);
        Long exists = participantMapper.selectCount(new LambdaQueryWrapper<ServiceCaseParticipant>()
                .eq(ServiceCaseParticipant::getCaseId, caseId)
                .eq(ServiceCaseParticipant::getTenantId, request.getTenantId()));
        if (exists != null && exists > 0) {
            return;
        }
        ServiceCaseParticipant participant = new ServiceCaseParticipant();
        participant.setCaseId(caseId);
        participant.setTenantId(request.getTenantId());
        participant.setRole(StringUtils.hasText(request.getRole()) ? request.getRole() : "PARTNER");
        participant.setInvitedByTenant(me);
        participant.setJoinedAt(LocalDateTime.now());
        participantMapper.insert(participant);
        log.info("[服务协同] case={} 邀请 tenant={} role={}", caseId, request.getTenantId(), participant.getRole());
    }

    public List<Map<String, Object>> list() {
        Long me = requireTenantId();
        List<Long> caseIds = participantMapper.selectList(new LambdaQueryWrapper<ServiceCaseParticipant>()
                        .eq(ServiceCaseParticipant::getTenantId, me))
                .stream().map(ServiceCaseParticipant::getCaseId).toList();
        if (caseIds.isEmpty()) {
            return List.of();
        }
        return caseMapper.selectList(new LambdaQueryWrapper<ServiceCase>()
                        .in(ServiceCase::getId, caseIds)
                        .orderByDesc(ServiceCase::getUpdateTime))
                .stream().map(this::caseView).toList();
    }

    public List<Map<String, Object>> messages(Long caseId, Long beforeId, Integer limit) {
        Long me = requireTenantId();
        requireParticipant(caseId, me);
        int size = Math.min(Math.max(1, limit == null ? 50 : limit), 200);
        return messageMapper.selectList(new LambdaQueryWrapper<ServiceCaseMessage>()
                        .eq(ServiceCaseMessage::getCaseId, caseId)
                        .lt(beforeId != null && beforeId > 0, ServiceCaseMessage::getId, beforeId)
                        .orderByDesc(ServiceCaseMessage::getId)
                        .last("LIMIT " + size))
                .stream().map(this::messageView).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> send(Long caseId, ServiceCaseDtos.MessageRequest request) {
        Long me = requireTenantId();
        requireParticipant(caseId, me);
        if (request == null || (!StringUtils.hasText(request.getContent())
                && !StringUtils.hasText(request.getAttachmentUrl()))) {
            throw BusinessException.badRequest("content 与 attachmentUrl 不能同时为空");
        }
        Long userId = loginUserId();
        ServiceCaseMessage message = new ServiceCaseMessage();
        message.setCaseId(caseId);
        message.setSenderTenantId(me);
        message.setSenderUserId(userId);
        message.setSenderName(userName(userId));
        message.setMsgType(StringUtils.hasText(request.getMsgType()) ? request.getMsgType() : "TEXT");
        message.setContent(request.getContent());
        message.setAttachmentUrl(request.getAttachmentUrl());
        message.setCreateTime(LocalDateTime.now());
        messageMapper.insert(message);

        ServiceCase row = caseMapper.selectById(caseId);
        if (row != null) {
            row.setUpdateTime(LocalDateTime.now());
            caseMapper.updateById(row);
        }
        return messageView(message);
    }

    private void requireParticipant(Long caseId, Long tenantId) {
        ServiceCase row = caseMapper.selectById(caseId);
        if (row == null) {
            throw BusinessException.notFound("案件不存在");
        }
        Long count = participantMapper.selectCount(new LambdaQueryWrapper<ServiceCaseParticipant>()
                .eq(ServiceCaseParticipant::getCaseId, caseId)
                .eq(ServiceCaseParticipant::getTenantId, tenantId));
        if (count == null || count == 0) {
            throw BusinessException.forbidden("无权访问该案件");
        }
    }

    private Map<String, Object> caseView(ServiceCase row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", row.getId());
        out.put("title", row.getTitle());
        out.put("status", row.getStatus());
        out.put("productId", row.getProductId());
        out.put("orderNo", row.getOrderNo());
        out.put("batchNo", row.getBatchNo());
        out.put("customerName", row.getCustomerName());
        out.put("createdByTenant", row.getCreatedByTenant());
        out.put("createTime", row.getCreateTime());
        out.put("updateTime", row.getUpdateTime());
        return out;
    }

    private Map<String, Object> messageView(ServiceCaseMessage message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", message.getId());
        out.put("senderTenantId", message.getSenderTenantId());
        out.put("senderName", message.getSenderName());
        out.put("msgType", message.getMsgType());
        out.put("content", message.getContent());
        out.put("attachmentUrl", message.getAttachmentUrl());
        out.put("createTime", message.getCreateTime());
        return out;
    }

    private String userName(Long userId) {
        if (userId == null) {
            return null;
        }
        var user = sysUserMapper.selectByIdIgnoreTenant(userId);
        if (user == null) {
            return null;
        }
        return StringUtils.hasText(user.getNickname()) ? user.getNickname() : user.getUsername();
    }

    private Long requireTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    private Long loginUserId() {
        try {
            return cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return null;
        }
    }
}
