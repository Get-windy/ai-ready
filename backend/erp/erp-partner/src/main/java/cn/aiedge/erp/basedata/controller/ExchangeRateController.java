package cn.aiedge.erp.basedata.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.basedata.entity.BasExchangeRate;
import cn.aiedge.erp.basedata.service.BasExchangeRateService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

/**
 * 汇率档案（{@code bas_exchange_rate}）。
 *
 * <p>取数端点 {@code GET /latest} 按「源币种 × 目标币种 × 类型」取
 * {@code effective_date <= 指定日期} 的最近一条，供单据折算使用。
 * 权限码族 {@code md:exchange-rate:*}，归属模块 {@code master-data}。
 */
@Tag(name = "基础档案-汇率", description = "汇率档案 CRUD 与按日期取汇率（bas_exchange_rate）")
@RestController
@RequestMapping("/api/erp/basedata/exchange-rates")
@RequiredArgsConstructor
public class ExchangeRateController {

    private final BasExchangeRateService basExchangeRateService;

    @Operation(summary = "汇率分页")
    @SaCheckPermission("md:exchange-rate:list")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<IPage<BasExchangeRate>>> page(
            @RequestParam(required = false) String fromCode,
            @RequestParam(required = false) String toCode,
            @RequestParam(required = false) String rateType,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        LambdaQueryWrapper<BasExchangeRate> wrapper = new LambdaQueryWrapper<>();
        if (fromCode != null && !fromCode.isBlank()) {
            wrapper.eq(BasExchangeRate::getFromCode, fromCode.trim());
        }
        if (toCode != null && !toCode.isBlank()) {
            wrapper.eq(BasExchangeRate::getToCode, toCode.trim());
        }
        if (rateType != null && !rateType.isBlank()) {
            wrapper.eq(BasExchangeRate::getRateType, rateType.trim());
        }
        if (startDate != null) {
            wrapper.ge(BasExchangeRate::getEffectiveDate, startDate);
        }
        if (endDate != null) {
            wrapper.le(BasExchangeRate::getEffectiveDate, endDate);
        }
        wrapper.orderByDesc(BasExchangeRate::getEffectiveDate).orderByDesc(BasExchangeRate::getId);
        return ResponseEntity.ok(ApiResponse.ok(basExchangeRateService.page(new Page<>(pageNum, pageSize), wrapper)));
    }

    @Operation(summary = "按日期取汇率（effective_date <= date 的最近一条）")
    @SaCheckPermission("md:exchange-rate:list")
    @GetMapping("/latest")
    public ResponseEntity<ApiResponse<BasExchangeRate>> latest(
            @RequestParam String fromCode,
            @RequestParam String toCode,
            @RequestParam(required = false) String rateType,
            @RequestParam(required = false) LocalDate date) {
        return ResponseEntity.ok(ApiResponse.ok(
                basExchangeRateService.getLatestRate(fromCode, toCode, rateType, date)));
    }

    @Operation(summary = "根据ID获取汇率")
    @SaCheckPermission("md:exchange-rate:list")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<BasExchangeRate>> getById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.ok(basExchangeRateService.getById(id)));
    }

    @Operation(summary = "创建汇率")
    @SaCheckPermission("md:exchange-rate:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody BasExchangeRate entity) {
        if (basExchangeRateService.checkExists(entity.getFromCode(), entity.getToCode(),
                entity.getRateType(), entity.getEffectiveDate(), null)) {
            throw BusinessException.badRequest("该币种组合、汇率类型与生效日期的汇率已存在");
        }
        if (entity.getRateType() == null || entity.getRateType().isBlank()) {
            entity.setRateType("SPOT");
        }
        if (entity.getEffectiveDate() == null) {
            entity.setEffectiveDate(LocalDate.now());
        }
        return ResponseEntity.ok(ApiResponse.ok(basExchangeRateService.save(entity)));
    }

    @Operation(summary = "更新汇率")
    @SaCheckPermission("md:exchange-rate:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody BasExchangeRate entity) {
        if (basExchangeRateService.checkExists(entity.getFromCode(), entity.getToCode(),
                entity.getRateType(), entity.getEffectiveDate(), id)) {
            throw BusinessException.badRequest("该币种组合、汇率类型与生效日期的汇率已存在");
        }
        entity.setId(id);
        return ResponseEntity.ok(ApiResponse.ok(basExchangeRateService.updateById(entity)));
    }

    @Operation(summary = "删除汇率")
    @SaCheckPermission("md:exchange-rate:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        if (basExchangeRateService.getById(id) == null) {
            throw BusinessException.notFound("汇率记录不存在");
        }
        return ResponseEntity.ok(ApiResponse.ok(basExchangeRateService.removeById(id)));
    }
}
