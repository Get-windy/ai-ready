package cn.aiedge.erp.party.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.party.entity.PartyGrade;
import cn.aiedge.erp.party.entity.PartyGradeRelation;
import cn.aiedge.erp.party.service.PartyGradeRelationService;
import cn.aiedge.erp.party.service.PartyGradeService;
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

/**
 * 「其他类型」往来单位等级（定义表 {@code biz_party_grade}、关系表 {@code biz_party_grade_relation}）。
 *
 * <p>2026-09-28 等级体系「b + a 组合」：主要 3 类（客户/供应商/物流）各自独立建表，
 * **其余类型混用本接口的两张表**，靠 {@code gradeScope} / {@code partyRole} 区分
 * （值域同 {@code biz_party.roles}）。因为同一张表混着多种类型，
 * **所有读写都必须带 scope**，不带就会串类型。
 *
 * <p>⚠️ 客户等级**不在这里**：客户关系已迁到
 * {@code /api/erp/partner/grades}（表 {@code biz_party_customer_grade}）。
 */
@Tag(name = "其他往来单位等级", description = "混用等级表（biz_party_grade / biz_party_grade_relation），按 gradeScope 区分类型")
@RestController
@RequestMapping("/api/erp/partner/other-grades")
@RequiredArgsConstructor
public class PartyGradeController {

    private final PartyGradeService partyGradeService;
    private final PartyGradeRelationService partyGradeRelationService;

    @Operation(summary = "获取某类型的等级列表（仅启用）")
    @SaCheckPermission("party:grades:view")
    @GetMapping
    public ResponseEntity<ApiResponse<List<PartyGrade>>> list(@RequestParam String gradeScope) {
        return ResponseEntity.ok(ApiResponse.ok(partyGradeService.listActiveGrades(normalize(gradeScope))));
    }

    @Operation(summary = "某类型的等级分页（含停用）")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<IPage<PartyGrade>>> page(
            @RequestParam String gradeScope,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        String scope = normalize(gradeScope);
        LambdaQueryWrapper<PartyGrade> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PartyGrade::getGradeScope, scope);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(PartyGrade::getGradeName, kw)
                              .or().like(PartyGrade::getGradeCode, kw));
        }
        if (status != null) {
            wrapper.eq(PartyGrade::getStatus, status);
        }
        wrapper.orderByAsc(PartyGrade::getGradeLevel).orderByAsc(PartyGrade::getSortOrder);
        return ResponseEntity.ok(ApiResponse.ok(partyGradeService.page(new Page<>(pageNum, pageSize), wrapper)));
    }

    @Operation(summary = "根据ID获取等级（校验 scope 归属）")
    @SaCheckPermission("party:grades:detail")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<PartyGrade>> getById(@PathVariable Long id,
                                                           @RequestParam String gradeScope) {
        PartyGrade grade = partyGradeService.getById(id);
        if (grade == null || !normalize(gradeScope).equals(grade.getGradeScope())) {
            throw BusinessException.notFound("该类型下不存在此等级");
        }
        return ResponseEntity.ok(ApiResponse.ok(grade));
    }

    @Operation(summary = "创建等级")
    @SaCheckPermission("party:grades:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody PartyGrade grade) {
        String scope = normalize(grade.getGradeScope());
        grade.setGradeScope(scope);
        if (grade.getGradeCode() != null && !grade.getGradeCode().isBlank()
                && partyGradeService.checkGradeCodeExists(scope, grade.getGradeCode())) {
            throw BusinessException.badRequest("该类型下等级编码已存在：" + grade.getGradeCode());
        }
        if (grade.getStatus() == null) {
            grade.setStatus(1);
        }
        return ResponseEntity.ok(ApiResponse.ok(partyGradeService.save(grade)));
    }

    @Operation(summary = "更新等级")
    @SaCheckPermission("party:grades:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody PartyGrade grade) {
        PartyGrade existing = partyGradeService.getById(id);
        if (existing == null) {
            throw BusinessException.notFound("等级不存在：" + id);
        }
        // 混用表禁止跨 scope 改归属：scope 是类型维度，改了等于把甲类型的等级挂到乙类型上
        String scope = existing.getGradeScope();
        grade.setGradeScope(scope);
        if (grade.getGradeCode() != null && !grade.getGradeCode().isBlank()
                && partyGradeService.checkGradeCodeExists(scope, grade.getGradeCode(), id)) {
            throw BusinessException.badRequest("该类型下等级编码已存在：" + grade.getGradeCode());
        }
        grade.setId(id);
        return ResponseEntity.ok(ApiResponse.ok(partyGradeService.updateById(grade)));
    }

    @Operation(summary = "删除等级")
    @SaCheckPermission("party:grades:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        PartyGrade grade = partyGradeService.getById(id);
        if (grade == null) {
            throw BusinessException.notFound("等级不存在：" + id);
        }
        long used = partyGradeService.countUsedByGradeId(grade.getGradeScope(), id);
        if (used > 0) {
            throw BusinessException.badRequest("该等级已被 " + used + " 个往来单位使用，请改用「停用」");
        }
        return ResponseEntity.ok(ApiResponse.ok(partyGradeService.removeById(id)));
    }

    // ── 等级关系（混用表，必须带 partyRole） ────────────────────────────

    @Operation(summary = "获取往来单位当前等级关系")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/relation/{partyId}")
    public ResponseEntity<ApiResponse<PartyGradeRelation>> currentRelation(@PathVariable Long partyId,
                                                                          @RequestParam String partyRole) {
        return ResponseEntity.ok(ApiResponse.ok(
                partyGradeRelationService.getCurrentRelation(partyId, normalize(partyRole))));
    }

    @Operation(summary = "获取往来单位等级变更历史")
    @SaCheckPermission("party:grades:view")
    @GetMapping("/relation/{partyId}/history")
    public ResponseEntity<ApiResponse<List<PartyGradeRelation>>> relationHistory(@PathVariable Long partyId,
                                                                                @RequestParam String partyRole) {
        return ResponseEntity.ok(ApiResponse.ok(
                partyGradeRelationService.listHistoryRelations(partyId, normalize(partyRole))));
    }

    /** scope / partyRole 归一化：混用表全靠它区分类型，空值或跨类型写会脏数据 */
    private String normalize(String scope) {
        if (scope == null || scope.isBlank()) {
            throw BusinessException.badRequest("gradeScope / partyRole 不能为空（混用表靠它区分往来单位类型）");
        }
        return scope.trim().toUpperCase();
    }
}
