package cn.aiedge.erp.basedata.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.basedata.entity.BasTaxCode;
import cn.aiedge.erp.basedata.service.BasTaxCodeService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * 税码档案（{@code bas_tax_code}）。
 *
 * <p>当前没有任何业务表引用税码，故删除**不做**引用保护。
 * 权限码族 {@code md:tax-code:*}，归属模块 {@code master-data}。
 */
@Tag(name = "基础档案-税码", description = "税码档案 CRUD（bas_tax_code）")
@RestController
@RequestMapping("/api/erp/basedata/tax-codes")
@RequiredArgsConstructor
public class TaxCodeController {

    private final BasTaxCodeService basTaxCodeService;

    @Operation(summary = "获取启用中的税码列表")
    @SaCheckPermission("md:tax-code:list")
    @GetMapping
    public ResponseEntity<ApiResponse<List<BasTaxCode>>> list() {
        return ResponseEntity.ok(ApiResponse.ok(
                basTaxCodeService.list(new LambdaQueryWrapper<BasTaxCode>()
                        .eq(BasTaxCode::getStatus, 1)
                        .orderByAsc(BasTaxCode::getSortOrder)
                        .orderByAsc(BasTaxCode::getId))));
    }

    @Operation(summary = "税码分页（含停用）")
    @SaCheckPermission("md:tax-code:list")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<IPage<BasTaxCode>>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String taxType,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        LambdaQueryWrapper<BasTaxCode> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(BasTaxCode::getCode, kw)
                              .or().like(BasTaxCode::getName, kw));
        }
        if (taxType != null && !taxType.isBlank()) {
            wrapper.eq(BasTaxCode::getTaxType, taxType.trim());
        }
        if (status != null) {
            wrapper.eq(BasTaxCode::getStatus, status);
        }
        wrapper.orderByAsc(BasTaxCode::getSortOrder).orderByAsc(BasTaxCode::getId);
        return ResponseEntity.ok(ApiResponse.ok(basTaxCodeService.page(new Page<>(pageNum, pageSize), wrapper)));
    }

    @Operation(summary = "根据ID获取税码")
    @SaCheckPermission("md:tax-code:list")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<BasTaxCode>> getById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.ok(basTaxCodeService.getById(id)));
    }

    @Operation(summary = "创建税码")
    @SaCheckPermission("md:tax-code:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody BasTaxCode entity) {
        if (entity.getCode() != null && !entity.getCode().isBlank()
                && basTaxCodeService.checkCodeExists(entity.getCode())) {
            throw BusinessException.badRequest("税码编码已存在：" + entity.getCode());
        }
        assertRateValid(entity.getRate());
        if (entity.getTaxType() == null || entity.getTaxType().isBlank()) {
            entity.setTaxType("VAT");
        }
        if (entity.getDirection() == null || entity.getDirection().isBlank()) {
            entity.setDirection("OUTPUT");
        }
        if (entity.getStatus() == null) {
            entity.setStatus(1);
        }
        return ResponseEntity.ok(ApiResponse.ok(basTaxCodeService.save(entity)));
    }

    @Operation(summary = "更新税码")
    @SaCheckPermission("md:tax-code:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody BasTaxCode entity) {
        if (entity.getCode() != null && !entity.getCode().isBlank()
                && basTaxCodeService.checkCodeExists(entity.getCode(), id)) {
            throw BusinessException.badRequest("税码编码已存在：" + entity.getCode());
        }
        assertRateValid(entity.getRate());
        entity.setId(id);
        return ResponseEntity.ok(ApiResponse.ok(basTaxCodeService.updateById(entity)));
    }

    @Operation(summary = "删除税码")
    @SaCheckPermission("md:tax-code:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        if (basTaxCodeService.getById(id) == null) {
            throw BusinessException.notFound("税码不存在");
        }
        return ResponseEntity.ok(ApiResponse.ok(basTaxCodeService.removeById(id)));
    }

    /** 税率区间校验：0~100 的百分数。 */
    private void assertRateValid(BigDecimal rate) {
        if (rate == null) {
            return;
        }
        if (rate.compareTo(BigDecimal.ZERO) < 0 || rate.compareTo(new BigDecimal("100")) > 0) {
            throw BusinessException.badRequest("税率必须在 0~100 之间（百分数）");
        }
    }
}
