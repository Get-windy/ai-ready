package cn.aiedge.erp.basedata.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.basedata.entity.BasCurrency;
import cn.aiedge.erp.basedata.service.BasCurrencyService;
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
 * 币种档案（{@code bas_currency}）。
 *
 * <p>全局参考数据，编码采用 ISO 4217（如 CNY）；被汇率档案引用时不允许删除。
 * 权限码族 {@code md:currency:*}，归属模块 {@code master-data}。
 */
@Tag(name = "基础档案-币种", description = "币种档案 CRUD（bas_currency）")
@RestController
@RequestMapping("/api/erp/basedata/currencies")
@RequiredArgsConstructor
public class CurrencyController {

    private final BasCurrencyService basCurrencyService;

    @Operation(summary = "获取启用中的币种列表")
    @SaCheckPermission("md:currency:list")
    @GetMapping
    public ResponseEntity<ApiResponse<List<BasCurrency>>> list() {
        return ResponseEntity.ok(ApiResponse.ok(basCurrencyService.listActive()));
    }

    @Operation(summary = "币种分页（含停用）")
    @SaCheckPermission("md:currency:list")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<IPage<BasCurrency>>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        LambdaQueryWrapper<BasCurrency> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(BasCurrency::getCode, kw)
                              .or().like(BasCurrency::getName, kw));
        }
        if (status != null) {
            wrapper.eq(BasCurrency::getStatus, status);
        }
        wrapper.orderByAsc(BasCurrency::getSortOrder).orderByAsc(BasCurrency::getId);
        return ResponseEntity.ok(ApiResponse.ok(basCurrencyService.page(new Page<>(pageNum, pageSize), wrapper)));
    }

    @Operation(summary = "根据ID获取币种")
    @SaCheckPermission("md:currency:list")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<BasCurrency>> getById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.ok(basCurrencyService.getById(id)));
    }

    @Operation(summary = "创建币种")
    @SaCheckPermission("md:currency:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody BasCurrency entity) {
        if (entity.getCode() != null && !entity.getCode().isBlank()
                && basCurrencyService.checkCodeExists(entity.getCode())) {
            throw BusinessException.badRequest("币种编码已存在：" + entity.getCode());
        }
        if (entity.getStatus() == null) {
            entity.setStatus(1);
        }
        if (entity.getDecimalPlaces() == null) {
            entity.setDecimalPlaces(2);
        }
        return ResponseEntity.ok(ApiResponse.ok(basCurrencyService.save(entity)));
    }

    @Operation(summary = "更新币种")
    @SaCheckPermission("md:currency:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody BasCurrency entity) {
        if (entity.getCode() != null && !entity.getCode().isBlank()
                && basCurrencyService.checkCodeExists(entity.getCode(), id)) {
            throw BusinessException.badRequest("币种编码已存在：" + entity.getCode());
        }
        entity.setId(id);
        return ResponseEntity.ok(ApiResponse.ok(basCurrencyService.updateById(entity)));
    }

    @Operation(summary = "删除币种（被汇率引用时拒绝）")
    @SaCheckPermission("md:currency:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        BasCurrency entity = basCurrencyService.getById(id);
        if (entity == null) {
            throw BusinessException.notFound("币种不存在");
        }
        long used = basCurrencyService.countUsedByCode(entity.getCode());
        if (used > 0) {
            throw BusinessException.badRequest("该币种已被 " + used + " 条汇率引用，请改用「停用」");
        }
        return ResponseEntity.ok(ApiResponse.ok(basCurrencyService.removeById(id)));
    }
}
