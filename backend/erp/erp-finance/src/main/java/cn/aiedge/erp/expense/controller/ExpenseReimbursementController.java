package cn.aiedge.erp.expense.controller;

import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.expense.dto.ApiResponse;
import cn.aiedge.erp.expense.model.ExpenseReimbursement;
import cn.aiedge.erp.expense.model.enumeration.ExpenseStatus;
import cn.aiedge.erp.expense.repository.ExpenseReimbursementRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.web.bind.annotation.*;

import jakarta.persistence.criteria.Predicate;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;

@Slf4j
@RestController
@RequestMapping("/api/erp/expense/reimbursement")
@Tag(name = "费用报销管理", description = "费用报销申请、提交、撤回等管理")
@RequiredArgsConstructor
public class ExpenseReimbursementController {

    private final ExpenseReimbursementRepository reimbursementRepository;
    /** 单据归属权限：created_by 以字符串保存登录用户ID */
    private final DocOwnershipGuard docOwnershipGuard;

    @Operation(summary = "报销分页列表", description = "获取费用报销分页列表")
    @SaCheckPermission("erp:expense:reimbursement:list")
    @GetMapping("/page")
    public ApiResponse<Map<String, Object>> page(
            @Parameter(description = "申请人ID") @RequestParam(required = false) String applicantId,
            @Parameter(description = "部门ID") @RequestParam(required = false) String departmentId,
            @Parameter(description = "状态") @RequestParam(required = false) ExpenseStatus status,
            // 参数口径：前端列表页（含审批中心）统一发 dateStart/dateEnd + pageNum/pageSize；
            // 同时保留 startDate/endDate + page/size 兼容旧调用方。
            // 日期过滤用业务日期列 apply_date，不能用 create_time（外链同步导入时它是导入时刻）。
            @Parameter(description = "开始日期") @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateStart,
            @Parameter(description = "结束日期") @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateEnd,
            @Parameter(hidden = true) @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @Parameter(hidden = true) @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @Parameter(description = "页码") @RequestParam(required = false) Integer pageNum,
            @Parameter(description = "每页大小") @RequestParam(required = false) Integer pageSize,
            @Parameter(hidden = true) @RequestParam(defaultValue = "1") int page,
            @Parameter(hidden = true) @RequestParam(defaultValue = "20") int size) {

        LocalDate from = dateStart != null ? dateStart : startDate;
        LocalDate to = dateEnd != null ? dateEnd : endDate;
        int effectivePage = pageNum != null ? pageNum : page;
        int effectiveSize = pageSize != null ? pageSize : size;

        Specification<ExpenseReimbursement> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("deleted"), false));

            if (applicantId != null && !applicantId.isEmpty()) {
                predicates.add(cb.equal(root.get("applicantId"), applicantId));
            }
            if (departmentId != null && !departmentId.isEmpty()) {
                predicates.add(cb.equal(root.get("departmentId"), departmentId));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("applyDate"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("applyDate"), to));
            }
            // 单据归属：默认只看本人经手/无归属（历史）的报销单
            boolean viewOthers = docOwnershipGuard.canViewOthers();
            boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
            if (!(viewOthers && viewOthersDraft)) {
                Long me = SecurityUtils.getCurrentUserId();
                Predicate owner = cb.isNull(root.get("createdBy"));
                if (me != null) {
                    owner = cb.or(owner, cb.equal(root.get("createdBy"), String.valueOf(me)));
                }
                if (viewOthersDraft) {
                    owner = cb.or(owner, cb.equal(root.get("status"), ExpenseStatus.DRAFT));
                }
                if (viewOthers) {
                    owner = cb.or(owner, cb.notEqual(root.get("status"), ExpenseStatus.DRAFT));
                }
                predicates.add(owner);
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        PageRequest pageRequest = PageRequest.of(effectivePage - 1, effectiveSize, Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<ExpenseReimbursement> pageResult = reimbursementRepository.findAll(spec, pageRequest);

        Map<String, Object> result = new HashMap<>();
        result.put("records", pageResult.getContent());
        result.put("total", pageResult.getTotalElements());
        result.put("page", effectivePage);
        result.put("size", effectiveSize);
        result.put("pages", pageResult.getTotalPages());
        return ApiResponse.success(result);
    }

    @Operation(summary = "获取报销详情", description = "根据ID获取报销详细信息")
    @SaCheckPermission("erp:expense:reimbursement:query")
    @GetMapping("/{id}")
    public ApiResponse<ExpenseReimbursement> getById(
            @Parameter(description = "报销ID") @PathVariable Long id) {
        ExpenseReimbursement reimbursement = reimbursementRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("报销单不存在: " + id));
        if (reimbursement.isDeleted()) {
            throw BusinessException.badRequest("报销单已被删除: " + id);
        }
        // 单据归属：他人草稿需 doc:draft:view-others，他人非草稿需 doc:view-others
        if (!docOwnershipGuard.canViewDoc(ownerIdOf(reimbursement), isDraft(reimbursement))) {
            throw BusinessException.forbidden("无权查看他人的单据");
        }
        return ApiResponse.success(reimbursement);
    }

    @Operation(summary = "创建报销单", description = "创建新的费用报销")
    @SaCheckPermission("erp:expense:reimbursement:create")
    @PostMapping
    public ApiResponse<ExpenseReimbursement> create(@RequestBody ExpenseReimbursement reimbursement) {
        reimbursement.setStatus(ExpenseStatus.DRAFT);
        // 归属人盖章，后续按 created_by 做单据归属隔离
        if (reimbursement.getCreatedBy() == null) {
            reimbursement.setCreatedBy(String.valueOf(StpUtil.getLoginIdAsLong()));
        }
        if (reimbursement.getApplyDate() == null) {
            reimbursement.setApplyDate(LocalDate.now());
        }
        ExpenseReimbursement saved = reimbursementRepository.save(reimbursement);
        log.info("报销单创建成功: {}", saved.getId());
        return ApiResponse.success("报销单创建成功", saved);
    }

    @Operation(summary = "更新报销单", description = "更新费用报销信息")
    @SaCheckPermission("erp:expense:reimbursement:edit")
    @PutMapping("/{id}")
    public ApiResponse<ExpenseReimbursement> update(
            @Parameter(description = "报销ID") @PathVariable Long id,
            @RequestBody ExpenseReimbursement reimbursement) {
        ExpenseReimbursement existing = reimbursementRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("报销单不存在: " + id));
        if (existing.isDeleted()) {
            throw BusinessException.badRequest("报销单已被删除: " + id);
        }
        // 他人草稿：默认不可改，需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(ownerIdOf(existing))) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }

        if (reimbursement.getAmount() != null) existing.setAmount(reimbursement.getAmount());
        if (reimbursement.getReimbursementType() != null) existing.setReimbursementType(reimbursement.getReimbursementType());
        if (reimbursement.getBankAccount() != null) existing.setBankAccount(reimbursement.getBankAccount());
        if (reimbursement.getBankName() != null) existing.setBankName(reimbursement.getBankName());
        if (reimbursement.getApplicantId() != null) existing.setApplicantId(reimbursement.getApplicantId());
        if (reimbursement.getApplicantName() != null) existing.setApplicantName(reimbursement.getApplicantName());
        if (reimbursement.getDepartmentId() != null) existing.setDepartmentId(reimbursement.getDepartmentId());
        if (reimbursement.getDepartmentName() != null) existing.setDepartmentName(reimbursement.getDepartmentName());
        if (reimbursement.getApplyDate() != null) existing.setApplyDate(reimbursement.getApplyDate());
        if (reimbursement.getVoucherNo() != null) existing.setVoucherNo(reimbursement.getVoucherNo());
        if (reimbursement.getPaymentMethod() != null) existing.setPaymentMethod(reimbursement.getPaymentMethod());
        if (reimbursement.getRemark() != null) existing.setRemark(reimbursement.getRemark());

        ExpenseReimbursement saved = reimbursementRepository.save(existing);
        log.info("报销单更新成功: {}", saved.getId());
        return ApiResponse.success("报销单更新成功", saved);
    }

    @Operation(summary = "删除报销单", description = "删除指定的费用报销")
    @SaCheckPermission("erp:expense:reimbursement:delete")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @Parameter(description = "报销ID") @PathVariable Long id) {
        ExpenseReimbursement reimbursement = reimbursementRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("报销单不存在: " + id));
        // 删除他人草稿需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(ownerIdOf(reimbursement))) {
            throw BusinessException.forbidden("无权删除他人的草稿");
        }
        reimbursement.markAsDeleted();
        reimbursementRepository.save(reimbursement);
        log.info("报销单删除成功: {}", id);
        return ApiResponse.success("报销单删除成功", null);
    }

    @Operation(summary = "提交报销审批", description = "提交报销单进入审批流程")
    @SaCheckPermission("erp:expense:reimbursement:submit")
    @PostMapping("/{id}/submit")
    public ApiResponse<ExpenseReimbursement> submit(
            @Parameter(description = "报销ID") @PathVariable Long id) {
        ExpenseReimbursement reimbursement = reimbursementRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("报销单不存在: " + id));
        if (reimbursement.isDeleted()) {
            throw BusinessException.badRequest("报销单已被删除: " + id);
        }
        if (reimbursement.getStatus() != ExpenseStatus.DRAFT) {
            throw BusinessException.badRequest("只有草稿状态的报销单可以提交");
        }
        // 提交他人草稿需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(ownerIdOf(reimbursement))) {
            throw BusinessException.forbidden("无权提交他人的草稿");
        }
        if (reimbursement.getAmount() == null || reimbursement.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.badRequest("报销金额必须大于0");
        }
        reimbursement.setStatus(ExpenseStatus.SUBMITTED);
        ExpenseReimbursement saved = reimbursementRepository.save(reimbursement);
        log.info("报销单提交审批成功: {}", saved.getId());
        return ApiResponse.success("报销单已提交审批", saved);
    }

    @Operation(summary = "撤回报销申请", description = "撤回已提交的报销申请")
    @SaCheckPermission("erp:expense:reimbursement:create")
    @PostMapping("/{id}/withdraw")
    public ApiResponse<ExpenseReimbursement> withdraw(
            @Parameter(description = "报销ID") @PathVariable Long id) {
        ExpenseReimbursement reimbursement = reimbursementRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("报销单不存在: " + id));
        if (reimbursement.isDeleted()) {
            throw BusinessException.badRequest("报销单已被删除: " + id);
        }
        if (reimbursement.getStatus() != ExpenseStatus.SUBMITTED) {
            throw BusinessException.badRequest("只有已提交状态的报销单可以撤回");
        }
        reimbursement.setStatus(ExpenseStatus.CANCELLED);
        ExpenseReimbursement saved = reimbursementRepository.save(reimbursement);
        log.info("报销单撤回成功: {}", saved.getId());
        return ApiResponse.success("报销单已撤回", saved);
    }

    /** created_by 为字符串列：能解析成用户ID才参与归属判断，否则按历史数据放行。 */
    private Long ownerIdOf(ExpenseReimbursement reimbursement) {
        String createdBy = reimbursement.getCreatedBy();
        if (createdBy == null || createdBy.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(createdBy.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 是否草稿状态（报销单 ExpenseStatus.DRAFT）。 */
    private boolean isDraft(ExpenseReimbursement reimbursement) {
        return reimbursement.getStatus() == ExpenseStatus.DRAFT;
    }
}
