package cn.aiedge.erp.b2b.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.dao.ErpSaleOrderMall;
import cn.aiedge.erp.b2b.dto.AfterSaleCreateRequest;
import cn.aiedge.erp.b2b.dto.AfterSaleDTO;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.mapper.MallAfterSaleMapper;
import cn.aiedge.erp.b2b.model.MallAfterSale;
import cn.aiedge.erp.b2b.support.MallBuyerOrderGuard;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Objects;

/**
 * 商城售后申请实现（最小闭环）。
 *
 * <p>只落库申请本身：不创建退货单、不生成取件任务、不推进 erp_sale_order 状态；
 * status 初始值固定为 PENDING，后续由后台处理流程变更（本批无状态更新接口）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MallAfterSaleServiceImpl implements MallAfterSaleService {

    private static final String STATUS_PENDING = "PENDING";
    private static final int MAX_REASON_LENGTH = 200;
    private static final int MAX_DESCRIPTION_LENGTH = 1000;

    private final MallAfterSaleMapper afterSaleMapper;
    private final MallBuyerOrderGuard orderGuard;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AfterSaleDTO create(AfterSaleCreateRequest request) {
        if (request == null) {
            throw BusinessException.badRequest("请求参数不能为空");
        }

        String type = trim(request.getType()).toUpperCase(Locale.ROOT);
        if (!"RETURN".equals(type) && !"EXCHANGE".equals(type)) {
            throw BusinessException.badRequest("请选择售后类型（退货或换货）");
        }

        String reason = trim(request.getReason());
        if (reason.isEmpty()) {
            throw BusinessException.badRequest("请填写售后原因");
        }
        if (reason.length() > MAX_REASON_LENGTH) {
            throw BusinessException.badRequest("售后原因不能超过 " + MAX_REASON_LENGTH + " 字");
        }

        String description = trim(request.getDescription());
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            throw BusinessException.badRequest("问题描述不能超过 " + MAX_DESCRIPTION_LENGTH + " 字");
        }

        ErpSaleOrderMall order = orderGuard.requireMyOrder(request.getOrderId());
        if (!orderGuard.isApplicableStatus(order.getStatus())) {
            throw BusinessException.badRequest("该订单当前状态不支持申请售后");
        }

        MallAfterSale entity = new MallAfterSale();
        entity.setTenantId(orderGuard.currentTenantId());
        entity.setOrderId(order.getId());
        entity.setOrderNo(order.getOrderNo());
        entity.setBuyerId(orderGuard.currentBuyerId());
        entity.setType(type);
        entity.setReason(reason);
        entity.setDescription(description.isEmpty() ? null : description);
        // 不伪造后续状态：提交即 PENDING，由后台处理流程推进
        entity.setStatus(STATUS_PENDING);

        afterSaleMapper.insert(entity);
        log.info("商城售后申请已提交: id={}, orderNo={}, type={}", entity.getId(), entity.getOrderNo(), type);
        return toDTO(entity);
    }

    @Override
    public PageResult<AfterSaleDTO> list(int page, int size, String status) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);

        LambdaQueryWrapper<MallAfterSale> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(MallAfterSale::getTenantId, orderGuard.currentTenantId())
                .eq(MallAfterSale::getBuyerId, orderGuard.currentBuyerId())
                .eq(MallAfterSale::getDeleted, 0);
        String normalizedStatus = trim(status).toUpperCase(Locale.ROOT);
        if (!normalizedStatus.isEmpty()) {
            wrapper.eq(MallAfterSale::getStatus, normalizedStatus);
        }
        wrapper.orderByDesc(MallAfterSale::getCreatedAt).orderByDesc(MallAfterSale::getId);

        IPage<MallAfterSale> result = afterSaleMapper.selectPage(new Page<>(safePage, safeSize), wrapper);

        PageResult<AfterSaleDTO> pageResult = new PageResult<>();
        pageResult.setRecords(result.getRecords().stream().map(this::toDTO).toList());
        pageResult.setTotal(result.getTotal());
        pageResult.setPage((int) result.getCurrent());
        pageResult.setSize((int) result.getSize());
        return pageResult;
    }

    @Override
    public AfterSaleDTO getDetail(Long id) {
        if (id == null) {
            throw BusinessException.badRequest("售后申请ID不能为空");
        }
        MallAfterSale entity = afterSaleMapper.selectById(id);
        if (entity == null) {
            throw BusinessException.notFound("售后申请不存在: " + id);
        }
        if (!Objects.equals(entity.getBuyerId(), orderGuard.currentBuyerId())
                || !Objects.equals(entity.getTenantId(), orderGuard.currentTenantId())) {
            throw BusinessException.forbidden("无权查看该售后申请");
        }
        return toDTO(entity);
    }

    private AfterSaleDTO toDTO(MallAfterSale entity) {
        AfterSaleDTO dto = new AfterSaleDTO();
        dto.setId(entity.getId());
        dto.setOrderId(entity.getOrderId());
        dto.setOrderNo(entity.getOrderNo());
        dto.setType(entity.getType());
        dto.setReason(entity.getReason());
        dto.setDescription(entity.getDescription());
        dto.setStatus(entity.getStatus());
        dto.setCreatedAt(entity.getCreatedAt());
        return dto;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
