package cn.aiedge.erp.pricing.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.entity.PriceMemory;
import cn.aiedge.erp.pricing.entity.PricingRuleConfig;
import cn.aiedge.erp.pricing.mapper.PriceMemoryMapper;
import cn.aiedge.erp.pricing.mapper.PricingRuleConfigMapper;
import cn.aiedge.erp.pricing.service.PricingService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@Tag(name = "取价逻辑引擎")
@RestController
@RequestMapping("/api/erp/pricing")
@RequiredArgsConstructor
public class PricingController {

    private final PricingRuleConfigMapper configMapper;
    private final PriceMemoryMapper priceMemoryMapper;
    /** 审计 D1：取价逻辑已下沉为服务，本控制器只做协议适配，避免逻辑两份 */
    private final PricingService pricingService;

    @Operation(summary = "查询取价配置")
    @SaCheckPermission("pricing:price:view")
    @GetMapping("/configs")
    public Result<List<PricingRuleConfig>> getConfigs() {
        return Result.ok(configMapper.selectList(
                new QueryWrapper<PricingRuleConfig>().eq("is_active", 1).eq("deleted", 0)));
    }

    @Operation(summary = "更新取价配置")
    @SaCheckPermission("pricing:price:update")
    @PutMapping("/configs/{id}")
    public Result<Boolean> updateConfig(@PathVariable Long id, @RequestBody PricingRuleConfig config) {
        config.setId(id);
        return Result.ok(configMapper.updateById(config) > 0);
    }

    @Operation(summary = "解析最终价格(按优先级链路)")
    @SaCheckPermission("pricing:price:view")
    @GetMapping("/resolve")
    public Result<Map<String, Object>> resolve(
            @RequestParam Long productId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(defaultValue = "SALE") String bizType,
            @RequestParam(defaultValue = "1") BigDecimal quantity,
            @RequestParam(required = false) Long unitId) {
        // 审计 D1：逻辑已统一到 PricingService，控制器只做协议适配（避免与业务流两份实现）
        PricingResult resolved = pricingService.resolve(productId, customerId, bizType, quantity, unitId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("productId", productId);
        result.put("customerId", customerId);
        result.put("bizType", resolved.bizType());
        result.put("priceChain", resolved.priceChain());
        result.put("finalPrice", resolved.price());
        result.put("finalSource", resolved.source());
        result.put("finalSourceText", resolved.sourceText());
        result.put("resolved", resolved.resolved());
        // 外部调用方的通用字段名：无价格时 found=false、price=null，HTTP 仍为 200
        result.put("found", resolved.resolved());
        result.put("price", resolved.price());
        return Result.ok(result);
    }

    @Operation(summary = "分页查询价格记忆")
    @SaCheckPermission("pricing:price:list")
    @GetMapping("/price-memory/page")
    public Result<IPage<PriceMemory>> priceMemoryPage(
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        QueryWrapper<PriceMemory> wrapper = new QueryWrapper<PriceMemory>().eq("deleted", 0);
        if (productId != null) wrapper.eq("product_id", productId);
        if (customerId != null) wrapper.eq("customer_id", customerId);
        wrapper.orderByDesc("create_time").orderByDesc("id");
        return Result.ok(priceMemoryMapper.selectPage(new Page<>(pageNum, pageSize), wrapper));
    }

    @Operation(summary = "记录交易价格")
    @SaCheckPermission("pricing:price:create")
    @PostMapping("/price-memory")
    public Result<Boolean> recordPrice(@RequestBody PriceMemory priceMemory) {
        // 取消旧的最新标记
        priceMemoryMapper.update(null, new UpdateWrapper<PriceMemory>()
                .eq("product_id", priceMemory.getProductId())
                .eq("customer_id", priceMemory.getCustomerId())
                .eq("biz_type", priceMemory.getBizType())
                .eq("is_latest", 1)
                .set("is_latest", 0));
        priceMemory.setIsLatest(1);
        return Result.ok(priceMemoryMapper.insert(priceMemory) > 0);
    }

    @Operation(summary = "查询最新交易价格")
    @SaCheckPermission("pricing:price:detail")
    @GetMapping("/price-memory/latest/{productId}/{customerId}")
    public Result<PriceMemory> getLatestPrice(
            @PathVariable Long productId,
            @PathVariable Long customerId,
            @RequestParam(defaultValue = "SALE") String bizType) {
        return Result.ok(priceMemoryMapper.selectLatest(productId, customerId, bizType));
    }
}