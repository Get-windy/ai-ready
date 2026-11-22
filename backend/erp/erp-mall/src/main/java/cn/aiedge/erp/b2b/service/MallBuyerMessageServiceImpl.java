package cn.aiedge.erp.b2b.service;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.dto.MallMessageVO;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.mapper.MallBuyerMessageMapper;
import cn.aiedge.erp.b2b.model.MallBuyerMessage;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 买家消息实现。
 *
 * <p><b>身份取法与订单/地址一致</b>：买家 = {@code StpUtil.getLoginIdAsLong()}（即 {@code shop_user.id}），
 * 租户 = {@code SecurityUtils.getCurrentTenantId()}。两者都取不到就直接拒绝，
 * 绝不退化成 {@code tenant_id = 0} 或查全表。</p>
 *
 * <p>每条 SQL 都同时带 {@code tenant_id} 与 {@code buyer_id} 条件；
 * 单条已读用「条件更新」而不是先查后改，避免并发下改到别人的消息。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MallBuyerMessageServiceImpl implements MallBuyerMessageService {

    private static final int MAX_PAGE_SIZE = 100;

    private final MallBuyerMessageMapper mallBuyerMessageMapper;

    /** 当前登录买家（shop_user.id）；未登录直接 401 */
    private Long currentBuyerId() {
        if (!StpUtil.isLogin()) {
            throw BusinessException.unauthorized("请先登录后再查看消息");
        }
        return StpUtil.getLoginIdAsLong();
    }

    /** 当前会话租户；取不到直接 401（不允许落到租户 0） */
    private Long currentTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前店铺，请重新登录后再操作");
        }
        return tenantId;
    }

    @Override
    public PageResult<MallMessageVO> listMessages(int pageNum, int pageSize, boolean unreadOnly) {
        Long buyerId = currentBuyerId();
        Long tenantId = currentTenantId();

        int safePage = Math.max(1, pageNum);
        int safeSize = Math.min(Math.max(1, pageSize), MAX_PAGE_SIZE);

        LambdaQueryWrapper<MallBuyerMessage> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(MallBuyerMessage::getTenantId, tenantId)
                .eq(MallBuyerMessage::getBuyerId, buyerId)
                .eq(unreadOnly, MallBuyerMessage::getReadFlag, 0)
                .orderByDesc(MallBuyerMessage::getCreatedAt)
                .orderByDesc(MallBuyerMessage::getId);

        IPage<MallBuyerMessage> page =
                mallBuyerMessageMapper.selectPage(new Page<>(safePage, safeSize), wrapper);

        List<MallMessageVO> records = page.getRecords().stream()
                .map(this::toVO)
                .collect(Collectors.toList());

        PageResult<MallMessageVO> result = new PageResult<>();
        result.setRecords(records);
        result.setTotal(page.getTotal());
        result.setPage((int) page.getCurrent());
        result.setSize((int) page.getSize());
        return result;
    }

    @Override
    public long unreadCount() {
        Long buyerId = currentBuyerId();
        Long tenantId = currentTenantId();

        LambdaQueryWrapper<MallBuyerMessage> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(MallBuyerMessage::getTenantId, tenantId)
                .eq(MallBuyerMessage::getBuyerId, buyerId)
                .eq(MallBuyerMessage::getReadFlag, 0);

        Long count = mallBuyerMessageMapper.selectCount(wrapper);
        return count == null ? 0L : count;
    }

    @Override
    public void markRead(Long id) {
        Long buyerId = currentBuyerId();
        Long tenantId = currentTenantId();
        if (id == null) {
            throw BusinessException.badRequest("消息 ID 不能为空");
        }

        // 条件更新：只有「本人的、未读的」这一行会被改动
        int updated = mallBuyerMessageMapper.update(null,
                new LambdaUpdateWrapper<MallBuyerMessage>()
                        .eq(MallBuyerMessage::getId, id)
                        .eq(MallBuyerMessage::getTenantId, tenantId)
                        .eq(MallBuyerMessage::getBuyerId, buyerId)
                        .eq(MallBuyerMessage::getReadFlag, 0)
                        .set(MallBuyerMessage::getReadFlag, 1));
        if (updated > 0) {
            return;
        }

        // 未更新：要么已读，要么不存在/不属于当前买家。先确认归属再决定 404 还是幂等成功。
        MallBuyerMessage existing = mallBuyerMessageMapper.selectOne(
                new LambdaQueryWrapper<MallBuyerMessage>()
                        .eq(MallBuyerMessage::getId, id)
                        .eq(MallBuyerMessage::getTenantId, tenantId)
                        .eq(MallBuyerMessage::getBuyerId, buyerId));
        if (existing == null) {
            throw BusinessException.notFound("消息不存在");
        }
        // 已读：重复标记按幂等成功处理，不报错
    }

    @Override
    public int markAllRead() {
        Long buyerId = currentBuyerId();
        Long tenantId = currentTenantId();

        return mallBuyerMessageMapper.update(null,
                new LambdaUpdateWrapper<MallBuyerMessage>()
                        .eq(MallBuyerMessage::getTenantId, tenantId)
                        .eq(MallBuyerMessage::getBuyerId, buyerId)
                        .eq(MallBuyerMessage::getReadFlag, 0)
                        .set(MallBuyerMessage::getReadFlag, 1));
    }

    @Override
    public Long send(Long tenantId, Long buyerId, String type, String title, String content,
                     Long businessId, String businessNo) {
        if (tenantId == null || buyerId == null) {
            log.warn("跳过买家消息写入：tenantId/buyerId 为空, tenantId={}, buyerId={}", tenantId, buyerId);
            return null;
        }
        MallBuyerMessage message = new MallBuyerMessage();
        message.setTenantId(tenantId);
        message.setBuyerId(buyerId);
        message.setType(type == null || type.isBlank() ? "SYSTEM" : type);
        message.setTitle(title);
        message.setContent(content);
        message.setBusinessId(businessId);
        message.setBusinessNo(businessNo);
        message.setReadFlag(0);
        message.setCreatedAt(LocalDateTime.now());
        mallBuyerMessageMapper.insert(message);
        return message.getId();
    }

    private MallMessageVO toVO(MallBuyerMessage message) {
        MallMessageVO vo = new MallMessageVO();
        vo.setId(message.getId());
        vo.setType(message.getType());
        vo.setTitle(message.getTitle());
        vo.setContent(message.getContent());
        vo.setBusinessId(message.getBusinessId());
        vo.setBusinessNo(message.getBusinessNo());
        vo.setRead(message.getReadFlag() != null && message.getReadFlag() == 1);
        vo.setCreatedAt(message.getCreatedAt());
        return vo;
    }
}
