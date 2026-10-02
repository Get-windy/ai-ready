package cn.aiedge.erp.fixedasset.service.impl;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.fixedasset.dto.FixedAssetDisposalDTO;
import cn.aiedge.erp.fixedasset.model.FixedAssetDisposal;
import cn.aiedge.erp.fixedasset.repository.FixedAssetDisposalRepository;
import cn.aiedge.erp.fixedasset.repository.FixedAssetRepository;
import cn.aiedge.erp.fixedasset.service.FixedAssetDisposalService;
import cn.hutool.core.util.IdUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 固定资产处置服务实现
 */
@Service
@RequiredArgsConstructor
public class FixedAssetDisposalServiceImpl implements FixedAssetDisposalService {

    private final FixedAssetDisposalRepository disposalRepository;
    private final FixedAssetRepository fixedAssetRepository;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public FixedAssetDisposalDTO create(FixedAssetDisposalDTO dto) {
        FixedAssetDisposal entity = toEntity(dto);
        if (entity.getDisposalNo() == null || entity.getDisposalNo().isBlank()) {
            entity.setDisposalNo("FD" + IdUtil.fastSimpleUUID().substring(0, 12).toUpperCase());
        }
        entity.setStatus("draft");
        entity.setCreatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));

        // Calculate gain/loss
        if (entity.getDisposalAmount() != null && entity.getNetValue() != null) {
            entity.setGainLoss(entity.getDisposalAmount().subtract(entity.getNetValue()));
        }

        entity = disposalRepository.save(entity);
        return toDTO(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public FixedAssetDisposalDTO update(Long id, FixedAssetDisposalDTO dto) {
        FixedAssetDisposal entity = disposalRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("处置记录不存在: " + id));
        // 同 approve / reject / delete：只有草稿可改。
        // 原 update 无前置 ⇒ 已审批的处置单还能被改金额/改资产，而资产状态那时已经变更，凭据与实际不符。
        if (!STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的处置单可以修改，当前状态: " + entity.getStatus());
        }
        updateEntity(entity, dto);
        entity.setUpdatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));

        if (entity.getDisposalAmount() != null && entity.getNetValue() != null) {
            entity.setGainLoss(entity.getDisposalAmount().subtract(entity.getNetValue()));
        }

        entity = disposalRepository.save(entity);
        return toDTO(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        FixedAssetDisposal entity = disposalRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("处置记录不存在: " + id));
        // ⚠️ 审计 14 模块 P1：原实现不看状态就地软删 —— 已审批通过的处置单删掉后，
        //    资产仍停在 "disposed"，但"为什么处置"的凭据没了，账实无法对照。
        //    只有草稿可以删（还没有产生任何资产状态变更）。
        if (!STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的处置单可以删除，当前状态: " + entity.getStatus());
        }
        entity.setUpdatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));
        entity.markAsDeleted();
        disposalRepository.save(entity);
    }

    /** 草稿态：唯一允许编辑/删除/审批的状态 */
    private static final String STATUS_DRAFT = "draft";

    @Override
    public FixedAssetDisposalDTO getById(Long id) {
        FixedAssetDisposal entity = disposalRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("处置记录不存在: " + id));
        return toDTO(entity);
    }

    @Override
    public Page<FixedAssetDisposalDTO> getPage(String disposalNo, String status, Pageable pageable) {
        Specification<FixedAssetDisposal> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("deleted"), false));
            if (StringUtils.hasText(disposalNo)) {
                predicates.add(cb.like(root.get("disposalNo"), "%" + disposalNo + "%"));
            }
            if (StringUtils.hasText(status)) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<FixedAssetDisposal> page = disposalRepository.findAll(spec, pageable);
        return page.map(this::toDTO);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public FixedAssetDisposalDTO approve(Long id, String comment) {
        FixedAssetDisposal entity = disposalRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("处置记录不存在: " + id));
        // ⚠️ 审计 14 模块 P1：原实现无条件置 approved，并**每次都无条件把资产改成 disposed**。
        //    后果：① 已审批/已驳回的处置单可以反复"审批"（每次都改写资产状态）；
        //          ② 已被转移/已报废的资产会被一张重复审批的处置单再次改成"已处置"。
        //    只有草稿能审批；重复调用不再是"幂等成功"而是明确的 400。
        if (!STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的处置单可以审批，当前状态: " + entity.getStatus());
        }
        entity.setStatus("approved");
        entity.setApprovalComment(comment);
        entity.setUpdatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));
        entity = disposalRepository.save(entity);

        // Update asset status
        if (entity.getAssetId() != null) {
            fixedAssetRepository.findById(entity.getAssetId()).ifPresent(asset -> {
                asset.setStatus("disposed");
                asset.setUseStatus("disposed");
                fixedAssetRepository.save(asset);
            });
        }

        return toDTO(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public FixedAssetDisposalDTO reject(Long id, String comment) {
        FixedAssetDisposal entity = disposalRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("处置记录不存在: " + id));
        // 同 approve：只有草稿可驳回，已审批的单不能再改判为驳回（资产状态已改）
        if (!STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的处置单可以驳回，当前状态: " + entity.getStatus());
        }
        entity.setStatus("rejected");
        entity.setApprovalComment(comment);
        entity.setUpdatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));
        entity = disposalRepository.save(entity);
        return toDTO(entity);
    }

    private FixedAssetDisposal toEntity(FixedAssetDisposalDTO dto) {
        FixedAssetDisposal entity = new FixedAssetDisposal();
        updateEntity(entity, dto);
        return entity;
    }

    private void updateEntity(FixedAssetDisposal entity, FixedAssetDisposalDTO dto) {
        entity.setDisposalNo(dto.getDisposalNo());
        entity.setAssetId(dto.getAssetId());
        entity.setAssetCode(dto.getAssetCode());
        entity.setAssetName(dto.getAssetName());
        entity.setDisposalDate(dto.getDisposalDate());
        entity.setDisposalType(dto.getDisposalType());
        entity.setDisposalAmount(dto.getDisposalAmount());
        entity.setNetValue(dto.getNetValue());
        entity.setGainLoss(dto.getGainLoss());
        entity.setReason(dto.getReason());
        if (dto.getStatus() != null) entity.setStatus(dto.getStatus());
        entity.setApprovalComment(dto.getApprovalComment());
        entity.setRemark(dto.getRemark());
    }

    private FixedAssetDisposalDTO toDTO(FixedAssetDisposal entity) {
        FixedAssetDisposalDTO dto = new FixedAssetDisposalDTO();
        dto.setId(entity.getId());
        dto.setDisposalNo(entity.getDisposalNo());
        dto.setAssetId(entity.getAssetId());
        dto.setAssetCode(entity.getAssetCode());
        dto.setAssetName(entity.getAssetName());
        dto.setDisposalDate(entity.getDisposalDate());
        dto.setDisposalType(entity.getDisposalType());
        dto.setDisposalAmount(entity.getDisposalAmount());
        dto.setNetValue(entity.getNetValue());
        dto.setGainLoss(entity.getGainLoss());
        dto.setReason(entity.getReason());
        dto.setStatus(entity.getStatus());
        dto.setApprovalComment(entity.getApprovalComment());
        dto.setRemark(entity.getRemark());
        return dto;
    }
}
