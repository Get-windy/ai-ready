package cn.aiedge.erp.stock.controller;

import cn.aiedge.base.service.SysConfigService;
import cn.aiedge.base.vo.Result;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 销售订单库存预占策略（租户级）。
 *
 * <p>配置键 {@code stock.reserve.sale-order} 只决定**销售订单在哪个状态开始冻结可用库存**：
 * <ul>
 *   <li>{@code NONE}：不预占，只有实际出库过账才扣减库存；</li>
 *   <li>{@code DRAFT}：保存草稿即冻结；</li>
 *   <li>{@code SUBMITTED}：提交审批（待审批）时冻结；</li>
 *   <li>{@code APPROVED}（默认）：审批通过时冻结，取消/驳回时解冻。</li>
 * </ul>
 * 冻结量记在 {@code erp_stock.frozen_quantity}，可用库存 = 账面 − 冻结；
 * 订单上的 {@code stock_reserved} 标记保证同一订单不会重复冻结或漏解冻。</p>
 */
@Tag(name = "库存预占策略")
@RestController
@RequestMapping("/api/erp/stock/reserve-config")
@RequiredArgsConstructor
public class StockReserveConfigController {

    /** 配置键：销售订单在哪个状态开始占用可用库存。 */
    public static final String CONFIG_KEY = "stock.reserve.sale-order";

    private final SysConfigService configService;

    @Operation(summary = "获取销售订单库存预占策略")
    @SaCheckPermission("stock:inventory-mode:view")
    @GetMapping
    public Result<Map<String, Object>> get() {
        ReserveMode mode = ReserveMode.from(configService.getValue(CONFIG_KEY, ReserveMode.APPROVED.name()));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("mode", mode.name());
        data.put("description", mode.description);
        return Result.ok(data);
    }

    @Operation(summary = "设置销售订单库存预占策略")
    @SaCheckPermission("stock:inventory-mode:update")
    @PutMapping
    public Result<Void> set(@RequestBody ReserveConfigRequest request) {
        ReserveMode mode;
        try {
            mode = ReserveMode.valueOf(request.getMode().trim().toUpperCase());
        } catch (Exception e) {
            return Result.fail("不支持的预占策略: " + request.getMode()
                    + "（可选 NONE / DRAFT / SUBMITTED / APPROVED）");
        }
        configService.setValue(CONFIG_KEY, mode.name(), "string", "inventory",
                "销售订单库存预占策略（NONE/DRAFT/SUBMITTED/APPROVED）");
        return Result.ok();
    }

    @Operation(summary = "获取可选策略")
    @SaCheckPermission("stock:inventory-mode:view")
    @GetMapping("/options")
    public Result<List<Map<String, String>>> options() {
        List<Map<String, String>> list = new ArrayList<>();
        for (ReserveMode m : ReserveMode.values()) {
            list.add(Map.of("value", m.name(), "label", m.label, "description", m.description));
        }
        return Result.ok(list);
    }

    @Data
    public static class ReserveConfigRequest {
        private String mode;
    }

    /** 预占阈值（按状态先后排列）。 */
    public enum ReserveMode {
        NONE("不预占", "只有出库过账才扣减库存"),
        DRAFT("草稿即预占", "保存草稿时冻结可用库存"),
        SUBMITTED("提交后预占", "提交审批后冻结可用库存"),
        APPROVED("审批后预占", "审批通过后冻结可用库存（默认）");

        private final String label;
        private final String description;

        ReserveMode(String label, String description) {
            this.label = label;
            this.description = description;
        }

        public static ReserveMode from(String value) {
            if (value == null || value.isBlank()) {
                return APPROVED;
            }
            try {
                return valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return APPROVED;
            }
        }
    }
}
