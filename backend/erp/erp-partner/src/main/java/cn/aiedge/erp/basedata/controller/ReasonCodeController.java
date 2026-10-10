package cn.aiedge.erp.basedata.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.basedata.entity.BasReasonCode;
import cn.aiedge.erp.basedata.service.BasReasonCodeService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 原因码档案（{@code bas_reason_code}）。
 *
 * <p>当前没有任何业务表引用原因码，故删除**不做**引用保护。
 * 权限码族 {@code md:reason-code:*}，归属模块 {@code master-data}。
 */
@Tag(name = "基础档案-原因码", description = "原因码档案 CRUD（bas_reason_code）")
@RestController
@RequestMapping("/api/erp/basedata/reason-codes")
@RequiredArgsConstructor
public class ReasonCodeController {

    private final BasReasonCodeService basReasonCodeService;

    @Operation(summary = "获取启用中的原因码列表")
    @SaCheckPermission("md:reason-code:list")
    @GetMapping
    public ResponseEntity<ApiResponse<List<BasReasonCode>>> list(
            @RequestParam(required = false) String category) {
        LambdaQueryWrapper<BasReasonCode> wrapper = new LambdaQueryWrapper<BasReasonCode>()
                .eq(BasReasonCode::getStatus, 1);
        if (category != null && !category.isBlank()) {
            wrapper.eq(BasReasonCode::getCategory, category.trim());
        }
        wrapper.orderByAsc(BasReasonCode::getSortOrder).orderByAsc(BasReasonCode::getId);
        return ResponseEntity.ok(ApiResponse.ok(basReasonCodeService.list(wrapper)));
    }

    @Operation(summary = "原因码分页（含停用）")
    @SaCheckPermission("md:reason-code:list")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<IPage<BasReasonCode>>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        LambdaQueryWrapper<BasReasonCode> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(BasReasonCode::getCode, kw)
                              .or().like(BasReasonCode::getName, kw));
        }
        if (category != null && !category.isBlank()) {
            wrapper.eq(BasReasonCode::getCategory, category.trim());
        }
        if (status != null) {
            wrapper.eq(BasReasonCode::getStatus, status);
        }
        wrapper.orderByAsc(BasReasonCode::getSortOrder).orderByAsc(BasReasonCode::getId);
        return ResponseEntity.ok(ApiResponse.ok(basReasonCodeService.page(new Page<>(pageNum, pageSize), wrapper)));
    }

    @Operation(summary = "根据ID获取原因码")
    @SaCheckPermission("md:reason-code:list")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<BasReasonCode>> getById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.ok(basReasonCodeService.getById(id)));
    }

    @Operation(summary = "创建原因码")
    @SaCheckPermission("md:reason-code:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody BasReasonCode entity) {
        if (entity.getCode() != null && !entity.getCode().isBlank()
                && basReasonCodeService.checkCodeExists(entity.getCode())) {
            throw BusinessException.badRequest("原因码编码已存在：" + entity.getCode());
        }
        if (entity.getCategory() == null || entity.getCategory().isBlank()) {
            entity.setCategory("ADJUST");
        }
        if (entity.getNeedRemark() == null) {
            entity.setNeedRemark(0);
        }
        if (entity.getStatus() == null) {
            entity.setStatus(1);
        }
        return ResponseEntity.ok(ApiResponse.ok(basReasonCodeService.save(entity)));
    }

    @Operation(summary = "更新原因码")
    @SaCheckPermission("md:reason-code:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody BasReasonCode entity) {
        if (entity.getCode() != null && !entity.getCode().isBlank()
                && basReasonCodeService.checkCodeExists(entity.getCode(), id)) {
            throw BusinessException.badRequest("原因码编码已存在：" + entity.getCode());
        }
        entity.setId(id);
        return ResponseEntity.ok(ApiResponse.ok(basReasonCodeService.updateById(entity)));
    }

    @Operation(summary = "删除原因码")
    @SaCheckPermission("md:reason-code:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        if (basReasonCodeService.getById(id) == null) {
            throw BusinessException.notFound("原因码不存在");
        }
        return ResponseEntity.ok(ApiResponse.ok(basReasonCodeService.removeById(id)));
    }
}
