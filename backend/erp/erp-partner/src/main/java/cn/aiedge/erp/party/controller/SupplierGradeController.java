package cn.aiedge.erp.party.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.party.entity.PartySupplierGrade;
import cn.aiedge.erp.party.entity.SupplierGrade;
import cn.aiedge.erp.party.service.PartySupplierGradeService;
import cn.aiedge.erp.party.service.SupplierGradeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;

/**
 * 供应商等级（唯一数据源 = {@code biz_supplier_grade}）。
 *
 * <p>2026-09-28 等级体系重构（见 {@code docs/往来单位与配送模块合并方案-20260928.md} §1）：
 * 等级按往来单位**类型**分开 —— 供应商等级与客户等级侧重点不同
 * （交付准时率/质量合格率/价格竞争力 vs 折扣/授信/账期），故独立建表；
 * 原 {@code erp_supplier_level}（供应商门户模块）的数据已由 V11.542.0 迁入本表并下线。
 *
 * <p>权限沿用既有的 {@code party:grades:*} 码族（与客户等级同一族，避免新增码未授导致锁死）。
 */
@Tag(name = "供应商等级管理", description = "供应商等级定义与等级关系（biz_supplier_grade / biz_party_supplier_grade）")
@RestController
@RequestMapping("/api/erp/partner/supplier-grades")
@RequiredArgsConstructor
public class SupplierGradeController {

    private final SupplierGradeService supplierGradeService;
    private final PartySupplierGradeService partySupplierGradeService;

    @Operation(summary = "获取供应商等级列表（仅启用）")
    @SaCheckPermission("party:grades:view")
    @GetMapping
    public ResponseEntity<ApiResponse<List<SupplierGrade>>> list() {
        return ResponseEntity.ok(ApiResponse.ok(supplierGradeService.listActiveGrades()));
    }

    @Operation(summary = "供应商等级分页（含停用）")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<IPage<SupplierGrade>>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        LambdaQueryWrapper<SupplierGrade> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(SupplierGrade::getGradeName, kw)
                              .or().like(SupplierGrade::getGradeCode, kw));
        }
        if (status != null) {
            wrapper.eq(SupplierGrade::getStatus, status);
        }
        wrapper.orderByAsc(SupplierGrade::getGradeLevel).orderByAsc(SupplierGrade::getSortOrder);
        return ResponseEntity.ok(ApiResponse.ok(supplierGradeService.page(new Page<>(pageNum, pageSize), wrapper)));
    }

    @Operation(summary = "根据ID获取供应商等级")
    @SaCheckPermission("party:grades:detail")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<SupplierGrade>> getById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.ok(supplierGradeService.getById(id)));
    }

    @Operation(summary = "创建供应商等级")
    @SaCheckPermission("party:grades:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody SupplierGrade grade) {
        if (grade.getGradeCode() != null && !grade.getGradeCode().isBlank()
                && supplierGradeService.checkGradeCodeExists(grade.getGradeCode())) {
            throw BusinessException.badRequest("等级编码已存在：" + grade.getGradeCode());
        }
        if (grade.getStatus() == null) {
            grade.setStatus(1);
        }
        return ResponseEntity.ok(ApiResponse.ok(supplierGradeService.save(grade)));
    }

    @Operation(summary = "更新供应商等级")
    @SaCheckPermission("party:grades:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody SupplierGrade grade) {
        if (grade.getGradeCode() != null && !grade.getGradeCode().isBlank()
                && supplierGradeService.checkGradeCodeExists(grade.getGradeCode(), id)) {
            throw BusinessException.badRequest("等级编码已存在：" + grade.getGradeCode());
        }
        grade.setId(id);
        return ResponseEntity.ok(ApiResponse.ok(supplierGradeService.updateById(grade)));
    }

    @Operation(summary = "删除供应商等级")
    @SaCheckPermission("party:grades:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        if (supplierGradeService.getById(id) == null) {
            throw BusinessException.notFound("供应商等级不存在");
        }
        long used = supplierGradeService.countUsedByGradeId(id);
        if (used > 0) {
            throw BusinessException.badRequest("该等级已被 " + used + " 个供应商使用，请改用「停用」");
        }
        return ResponseEntity.ok(ApiResponse.ok(supplierGradeService.removeById(id)));
    }

    // ── 等级关系（往来单位 × 等级） ──────────────────────────────────────

    @Operation(summary = "获取供应商当前等级关系")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/relation/{partyId}")
    public ResponseEntity<ApiResponse<PartySupplierGrade>> currentRelation(@PathVariable Long partyId) {
        return ResponseEntity.ok(ApiResponse.ok(partySupplierGradeService.getCurrentRelation(partyId)));
    }

    @Operation(summary = "获取供应商等级变更历史")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/relation/{partyId}/history")
    public ResponseEntity<ApiResponse<List<PartySupplierGrade>>> relationHistory(@PathVariable Long partyId) {
        return ResponseEntity.ok(ApiResponse.ok(partySupplierGradeService.listHistoryRelations(partyId)));
    }

    @Operation(summary = "指定供应商等级")
    @SaCheckPermission("party:grades:update")
    @PostMapping("/relation/{partyId}")
    public ResponseEntity<ApiResponse<Boolean>> setRelation(
            @PathVariable Long partyId,
            @RequestParam Long gradeId,
            @RequestParam(required = false) String reason) {
        Long operatorId = StpUtil.isLogin() ? StpUtil.getLoginIdAsLong() : null;
        boolean ok = partySupplierGradeService.setGrade(partyId, gradeId, operatorId, reason);
        if (!ok) {
            throw BusinessException.badRequest("供应商等级不存在：" + gradeId);
        }
        return ResponseEntity.ok(ApiResponse.ok(true));
    }
}
