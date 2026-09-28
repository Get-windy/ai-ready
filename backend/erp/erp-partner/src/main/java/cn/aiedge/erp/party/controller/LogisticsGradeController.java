package cn.aiedge.erp.party.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.party.entity.LogisticsGrade;
import cn.aiedge.erp.party.entity.PartyLogisticsGrade;
import cn.aiedge.erp.party.service.LogisticsGradeService;
import cn.aiedge.erp.party.service.PartyLogisticsGradeService;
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
 * 物流等级（唯一数据源 = {@code biz_logistics_grade}）。
 *
 * <p>2026-09-28 等级体系重构：物流的侧重点是**时效达成率 / 破损率 / 平均成本 / 覆盖区域 / 响应时长**，
 * 与客户（折扣授信账期）、供应商（交付质量价格）都不是同一组维度，故独立建表。
 */
@Tag(name = "物流等级管理", description = "物流等级定义与等级关系（biz_logistics_grade / biz_party_logistics_grade）")
@RestController
@RequestMapping("/api/erp/partner/logistics-grades")
@RequiredArgsConstructor
public class LogisticsGradeController {

    private final LogisticsGradeService logisticsGradeService;
    private final PartyLogisticsGradeService partyLogisticsGradeService;

    @Operation(summary = "获取物流等级列表（仅启用）")
    @SaCheckPermission("party:grades:view")
    @GetMapping
    public ResponseEntity<ApiResponse<List<LogisticsGrade>>> list() {
        return ResponseEntity.ok(ApiResponse.ok(logisticsGradeService.listActiveGrades()));
    }

    @Operation(summary = "物流等级分页（含停用）")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<IPage<LogisticsGrade>>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        LambdaQueryWrapper<LogisticsGrade> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(LogisticsGrade::getGradeName, kw)
                              .or().like(LogisticsGrade::getGradeCode, kw));
        }
        if (status != null) {
            wrapper.eq(LogisticsGrade::getStatus, status);
        }
        wrapper.orderByAsc(LogisticsGrade::getGradeLevel).orderByAsc(LogisticsGrade::getSortOrder);
        return ResponseEntity.ok(ApiResponse.ok(logisticsGradeService.page(new Page<>(pageNum, pageSize), wrapper)));
    }

    @Operation(summary = "根据ID获取物流等级")
    @SaCheckPermission("party:grades:detail")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<LogisticsGrade>> getById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.ok(logisticsGradeService.getById(id)));
    }

    @Operation(summary = "创建物流等级")
    @SaCheckPermission("party:grades:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody LogisticsGrade grade) {
        if (grade.getGradeCode() != null && !grade.getGradeCode().isBlank()
                && logisticsGradeService.checkGradeCodeExists(grade.getGradeCode())) {
            throw BusinessException.badRequest("等级编码已存在：" + grade.getGradeCode());
        }
        if (grade.getStatus() == null) {
            grade.setStatus(1);
        }
        return ResponseEntity.ok(ApiResponse.ok(logisticsGradeService.save(grade)));
    }

    @Operation(summary = "更新物流等级")
    @SaCheckPermission("party:grades:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody LogisticsGrade grade) {
        if (grade.getGradeCode() != null && !grade.getGradeCode().isBlank()
                && logisticsGradeService.checkGradeCodeExists(grade.getGradeCode(), id)) {
            throw BusinessException.badRequest("等级编码已存在：" + grade.getGradeCode());
        }
        grade.setId(id);
        return ResponseEntity.ok(ApiResponse.ok(logisticsGradeService.updateById(grade)));
    }

    @Operation(summary = "删除物流等级")
    @SaCheckPermission("party:grades:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        if (logisticsGradeService.getById(id) == null) {
            throw BusinessException.notFound("物流等级不存在");
        }
        long used = logisticsGradeService.countUsedByGradeId(id);
        if (used > 0) {
            throw BusinessException.badRequest("该等级已被 " + used + " 个物流公司使用，请改用「停用」");
        }
        return ResponseEntity.ok(ApiResponse.ok(logisticsGradeService.removeById(id)));
    }

    // ── 等级关系 ────────────────────────────────────────────────────────

    @Operation(summary = "获取物流公司当前等级关系")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/relation/{partyId}")
    public ResponseEntity<ApiResponse<PartyLogisticsGrade>> currentRelation(@PathVariable Long partyId) {
        return ResponseEntity.ok(ApiResponse.ok(partyLogisticsGradeService.getCurrentRelation(partyId)));
    }

    @Operation(summary = "获取物流公司等级变更历史")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/relation/{partyId}/history")
    public ResponseEntity<ApiResponse<List<PartyLogisticsGrade>>> relationHistory(@PathVariable Long partyId) {
        return ResponseEntity.ok(ApiResponse.ok(partyLogisticsGradeService.listHistoryRelations(partyId)));
    }

    @Operation(summary = "指定物流公司等级")
    @SaCheckPermission("party:grades:update")
    @PostMapping("/relation/{partyId}")
    public ResponseEntity<ApiResponse<Boolean>> setRelation(
            @PathVariable Long partyId,
            @RequestParam Long gradeId,
            @RequestParam(required = false) String reason) {
        Long operatorId = StpUtil.isLogin() ? StpUtil.getLoginIdAsLong() : null;
        boolean ok = partyLogisticsGradeService.setGrade(partyId, gradeId, operatorId, reason);
        if (!ok) {
            throw BusinessException.badRequest("物流等级不存在：" + gradeId);
        }
        return ResponseEntity.ok(ApiResponse.ok(true));
    }
}
