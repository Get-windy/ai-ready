package cn.aiedge.erp.fixedasset.service.impl;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.fixedasset.dto.FixedAssetTransferDTO;
import cn.aiedge.erp.fixedasset.model.FixedAssetTransfer;
import cn.aiedge.erp.fixedasset.repository.FixedAssetRepository;
import cn.aiedge.erp.fixedasset.repository.FixedAssetTransferRepository;
import cn.aiedge.erp.fixedasset.service.FixedAssetTransferService;
import cn.hutool.core.util.IdUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 固定资产转移服务实现
 */
@Service
@RequiredArgsConstructor
public class FixedAssetTransferServiceImpl implements FixedAssetTransferService {

    private final FixedAssetTransferRepository transferRepository;
    private final FixedAssetRepository fixedAssetRepository;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public FixedAssetTransferDTO create(FixedAssetTransferDTO dto) {
        FixedAssetTransfer entity = toEntity(dto);
        if (entity.getTransferNo() == null || entity.getTransferNo().isBlank()) {
            entity.setTransferNo("FT" + IdUtil.fastSimpleUUID().substring(0, 12).toUpperCase());
        }
        entity.setStatus("draft");
        entity.setTransferTime(LocalDateTime.now());
        entity.setCreatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));
        entity = transferRepository.save(entity);
        return toDTO(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public FixedAssetTransferDTO update(Long id, FixedAssetTransferDTO dto) {
        FixedAssetTransfer entity = transferRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("转移记录不存在: " + id));
        // 同 approve / reject / delete：只有草稿可改。
        // 原 update 无前置 ⇒ 已审批的转移单还能改资产/新部门，而资产已实际转移，凭据与实际不符。
        if (!STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的转移单可以修改，当前状态: " + entity.getStatus());
        }
        updateEntity(entity, dto);
        entity.setUpdatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));
        entity = transferRepository.save(entity);
        return toDTO(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        FixedAssetTransfer entity = transferRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("转移记录不存在: " + id));
        // ⚠️ 审计 14 模块 P1：原实现不看状态就地软删 —— 已审批的转移单删掉后，资产已经挂到
        //    新部门/新保管人，但"谁批的、为什么转"的凭据没了。只有草稿可以删。
        if (!STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的转移单可以删除，当前状态: " + entity.getStatus());
        }
        entity.setUpdatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));
        entity.markAsDeleted();
        transferRepository.save(entity);
    }

    /** 草稿态：唯一允许编辑/删除/审批的状态 */
    private static final String STATUS_DRAFT = "draft";

    @Override
    public FixedAssetTransferDTO getById(Long id) {
        FixedAssetTransfer entity = transferRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("转移记录不存在: " + id));
        return toDTO(entity);
    }

    @Override
    public Page<FixedAssetTransferDTO> getPage(String transferNo, String status, Pageable pageable) {
        Specification<FixedAssetTransfer> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("deleted"), false));
            if (StringUtils.hasText(transferNo)) {
                predicates.add(cb.like(root.get("transferNo"), "%" + transferNo + "%"));
            }
            if (StringUtils.hasText(status)) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<FixedAssetTransfer> page = transferRepository.findAll(spec, pageable);
        return page.map(this::toDTO);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public FixedAssetTransferDTO approve(Long id, String comment) {
        FixedAssetTransfer entity = transferRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("转移记录不存在: " + id));
        // ⚠️ 审计 14 模块 P1：原实现无条件置 approved，并**每次都无条件把资产的部门/保管人改成目标值**。
        //    后果：已审批的转移单可以反复审批，把资产在多个部门之间来回搬；已驳回的也能"翻案"。
        if (!STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的转移单可以审批，当前状态: " + entity.getStatus());
        }
        entity.setStatus("approved");
        entity.setApprovalComment(comment);
        entity.setUpdatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));
        entity = transferRepository.save(entity);

        // Update asset department and custodian
        if (entity.getAssetId() != null) {
            String toDeptId = entity.getToDepartmentId();
            String toDeptName = entity.getToDepartmentName();
            String toCustId = entity.getToCustodianId();
            String toCustName = entity.getToCustodianName();
            fixedAssetRepository.findById(entity.getAssetId()).ifPresent(asset -> {
                asset.setDepartmentId(toDeptId);
                asset.setDepartmentName(toDeptName);
                asset.setCustodianId(toCustId);
                asset.setCustodianName(toCustName);
                asset.setStatus("transferred");
                fixedAssetRepository.save(asset);
            });
        }

        return toDTO(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public FixedAssetTransferDTO reject(Long id, String comment) {
        FixedAssetTransfer entity = transferRepository.findById(id)
            .orElseThrow(() -> BusinessException.notFound("转移记录不存在: " + id));
        // 同 approve：只有草稿可驳回，已审批的不能再改判（资产已迁走）
        if (!STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的转移单可以驳回，当前状态: " + entity.getStatus());
        }
        entity.setStatus("rejected");
        entity.setApprovalComment(comment);
        entity.setUpdatedBy(String.valueOf(SecurityUtils.getCurrentUserId()));
        entity = transferRepository.save(entity);
        return toDTO(entity);
    }

    private FixedAssetTransfer toEntity(FixedAssetTransferDTO dto) {
        FixedAssetTransfer entity = new FixedAssetTransfer();
        updateEntity(entity, dto);
        return entity;
    }

    private void updateEntity(FixedAssetTransfer entity, FixedAssetTransferDTO dto) {
        entity.setTransferNo(dto.getTransferNo());
        entity.setAssetId(dto.getAssetId());
        entity.setAssetCode(dto.getAssetCode());
        entity.setAssetName(dto.getAssetName());
        entity.setFromDepartmentId(dto.getFromDepartmentId());
        entity.setFromDepartmentName(dto.getFromDepartmentName());
        entity.setToDepartmentId(dto.getToDepartmentId());
        entity.setToDepartmentName(dto.getToDepartmentName());
        entity.setFromCustodianId(dto.getFromCustodianId());
        entity.setFromCustodianName(dto.getFromCustodianName());
        entity.setToCustodianId(dto.getToCustodianId());
        entity.setToCustodianName(dto.getToCustodianName());
        entity.setTransferDate(dto.getTransferDate());
        entity.setReason(dto.getReason());
        if (dto.getStatus() != null) entity.setStatus(dto.getStatus());
        entity.setApprovalComment(dto.getApprovalComment());
        entity.setTransferTime(dto.getTransferTime());
        entity.setRemark(dto.getRemark());
    }

    private FixedAssetTransferDTO toDTO(FixedAssetTransfer entity) {
        FixedAssetTransferDTO dto = new FixedAssetTransferDTO();
        dto.setId(entity.getId());
        dto.setTransferNo(entity.getTransferNo());
        dto.setAssetId(entity.getAssetId());
        dto.setAssetCode(entity.getAssetCode());
        dto.setAssetName(entity.getAssetName());
        dto.setFromDepartmentId(entity.getFromDepartmentId());
        dto.setFromDepartmentName(entity.getFromDepartmentName());
        dto.setToDepartmentId(entity.getToDepartmentId());
        dto.setToDepartmentName(entity.getToDepartmentName());
        dto.setFromCustodianId(entity.getFromCustodianId());
        dto.setFromCustodianName(entity.getFromCustodianName());
        dto.setToCustodianId(entity.getToCustodianId());
        dto.setToCustodianName(entity.getToCustodianName());
        dto.setTransferDate(entity.getTransferDate());
        dto.setReason(entity.getReason());
        dto.setStatus(entity.getStatus());
        dto.setApprovalComment(entity.getApprovalComment());
        dto.setTransferTime(entity.getTransferTime());
        dto.setRemark(entity.getRemark());
        return dto;
    }
}
