package cn.aiedge.erp.sale.saleexchange.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.sale.saleexchange.dto.SaleExchangeQuery;
import cn.aiedge.erp.sale.saleexchange.entity.ExchangeApprovalRecord;
import cn.aiedge.erp.sale.saleexchange.entity.SaleExchange;
import cn.aiedge.erp.sale.saleexchange.entity.SaleExchangeItem;
import cn.aiedge.erp.sale.saleexchange.service.SaleExchangeService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 销售换货单接口。
 *
 * <p>主表/明细均通过实体 + Jackson 全字段绑定，避免手工 Map 映射丢字段。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/erp/sale/exchange")
@RequiredArgsConstructor
@Tag(name = "销售换货管理", description = "销售换货单的创建、审批、执行等操作")
public class SaleExchangeController {

    private final SaleExchangeService saleExchangeService;

    @SaCheckPermission("sale:exchange:list")
    @GetMapping("/page")
    @Operation(summary = "分页查询换货单（按单据）")
    public Page<SaleExchange> page(SaleExchangeQuery query) {
        return saleExchangeService.pageListExtended(query);
    }

    @SaCheckPermission("sale:exchange:list")
    @GetMapping("/next-no")
    @Operation(summary = "生成下一换货单号（号段 XSHHD-yyyyMMdd-NNNN）")
    public ApiResponse<String> nextNo() {
        return ApiResponse.ok(saleExchangeService.generateExchangeNo());
    }

    @SaCheckPermission("sale:exchange:detail")
    @GetMapping("/{id:\\d+}")
    @Operation(summary = "获取换货单详情（含明细）")
    public SaleExchange getById(@PathVariable Long id) {
        // 详情走归属校验入口：直连 ID 也不能越过「只看自己单据」的限制
        SaleExchange exchange = saleExchangeService.getDetail(id);
        if (exchange != null) {
            exchange.setItems(saleExchangeService.getItems(id));
        }
        return exchange;
    }

    @SaCheckPermission("sale:exchange:list")
    @GetMapping("/{id}/items")
    @Operation(summary = "获取换货单明细")
    public List<SaleExchangeItem> getItems(@PathVariable Long id) {
        // 明细子资源同样属于详情读取：先走归属校验，避免直连 ID 越权
        saleExchangeService.getDetail(id);
        return saleExchangeService.getItems(id);
    }

    @SaCheckPermission("sale:exchange:list")
    @GetMapping("/{id}/items/{warehouseType}")
    @Operation(summary = "按仓库类型获取明细（1=换入, 2=换出）")
    public List<SaleExchangeItem> getItemsByWarehouseType(
            @PathVariable Long id,
            @PathVariable Integer warehouseType) {
        saleExchangeService.getDetail(id);
        return saleExchangeService.getItemsByWarehouseType(id, warehouseType);
    }

    @SaCheckPermission("sale:exchange:create")
    @PostMapping
    @Operation(summary = "创建换货单")
    public SaleExchange create(@RequestBody SaleExchange exchange) {
        // 外部换货单号幂等：重复提交返回已有单据
        SaleExchange existing = saleExchangeService.getByThirdPartyNo(exchange.getThirdPartyNo());
        if (existing != null) {
            return existing;
        }
        try {
            return saleExchangeService.createExchange(exchange);
        } catch (DuplicateKeyException e) {
            SaleExchange concurrent = saleExchangeService.getByThirdPartyNo(exchange.getThirdPartyNo());
            if (concurrent != null) {
                return concurrent;
            }
            throw e;
        }
    }

    @SaCheckPermission("sale:exchange:detail")
    @GetMapping("/by-third-party-no/{thirdPartyNo}")
    @Operation(summary = "根据外部系统换货单号获取换货单详情")
    public SaleExchange getByThirdPartyNo(@PathVariable String thirdPartyNo) {
        SaleExchange found = saleExchangeService.getByThirdPartyNo(thirdPartyNo);
        if (found == null) {
            throw BusinessException.notFound("未找到外部单号对应的换货单: " + thirdPartyNo);
        }
        SaleExchange detail = saleExchangeService.getById(found.getId());
        if (detail != null) {
            detail.setItems(saleExchangeService.getItems(detail.getId()));
        }
        return detail;
    }

    @SaCheckPermission("sale:exchange:update")
    @PutMapping("/{id}")
    @Operation(summary = "更新换货单")
    public SaleExchange update(@PathVariable Long id, @RequestBody SaleExchange exchange) {
        return saleExchangeService.updateExchange(id, exchange);
    }

    @SaCheckPermission("sale:exchange:delete")
    @DeleteMapping("/{id}")
    @Operation(summary = "删除换货单")
    public boolean delete(@PathVariable Long id) {
        return saleExchangeService.deleteExchange(id);
    }

    @SaCheckPermission("sale:exchange:delete")
    @DeleteMapping("/batch")
    @Operation(summary = "批量删除换货单")
    public boolean batchDelete(@RequestBody List<Long> ids) {
        boolean allOk = true;
        for (Long id : ids) {
            allOk &= saleExchangeService.deleteExchange(id);
        }
        return allOk;
    }

    @SaCheckPermission("sale:exchange:submit")
    @PostMapping("/{id}/submit")
    @Operation(summary = "提交审批")
    public SaleExchange submit(@PathVariable Long id) {
        return saleExchangeService.submitForApproval(id);
    }

    @SaCheckPermission("sale:exchange:approve")
    @PostMapping("/{id}/approve")
    @Operation(summary = "审批换货单（通过即过账库存）")
    public SaleExchange approve(
            @PathVariable Long id,
            @Parameter(description = "审批意见") @RequestParam(required = false) String remark) {
        // 审批人姓名由 Service 统一解析（SysUser 昵称），避免各处重复实现
        return saleExchangeService.approve(id, StpUtil.getLoginIdAsLong(), null, remark);
    }

    @SaCheckPermission("sale:exchange:approve")
    @PostMapping("/batch-approve")
    @Operation(summary = "批量审核")
    public int batchApprove(@RequestBody List<Long> ids) {
        return saleExchangeService.batchApprove(ids, StpUtil.getLoginIdAsLong(), null);
    }

    @SaCheckPermission("sale:exchange:approve")
    @PostMapping("/{id}/reject")
    @Operation(summary = "拒绝换货单")
    public SaleExchange reject(
            @PathVariable Long id,
            @Parameter(description = "拒绝原因") @RequestParam String remark) {
        return saleExchangeService.reject(id, remark);
    }

    @SaCheckPermission("sale:exchange:cancel")
    @PostMapping("/{id}/cancel")
    @Operation(summary = "取消换货单（回滚库存）")
    public SaleExchange cancel(
            @PathVariable Long id,
            @Parameter(description = "取消原因") @RequestParam(required = false) String reason) {
        return saleExchangeService.cancel(id, reason);
    }

    @SaCheckPermission("sale:exchange:complete")
    @PostMapping("/{id}/complete")
    @Operation(summary = "完成换货单")
    public SaleExchange complete(@PathVariable Long id) {
        return saleExchangeService.complete(id);
    }

    @SaCheckPermission("sale:exchange:print")
    @PostMapping("/{id}/print")
    @Operation(summary = "打印（打印次数+1）")
    public void print(@PathVariable Long id) {
        saleExchangeService.print(id);
    }

    @SaCheckPermission("sale:exchange:print")
    @PostMapping("/batch-print")
    @Operation(summary = "批量打印（打印次数+1）")
    public void batchPrint(@RequestBody List<Long> ids) {
        saleExchangeService.batchPrint(ids);
    }

    @SaCheckPermission("sale:exchange:view")
    @GetMapping("/{id}/approval-records")
    @Operation(summary = "获取审批记录")
    public List<ExchangeApprovalRecord> getApprovalRecords(@PathVariable Long id) {
        saleExchangeService.getDetail(id);
        return saleExchangeService.getApprovalRecords(id);
    }

    @SaCheckPermission("sale:exchange:view")
    @GetMapping("/{id}/tracking")
    @Operation(summary = "获取换货单跟踪信息")
    public Map<String, Object> getTracking(@PathVariable Long id) {
        return saleExchangeService.getTracking(id);
    }

    @SaCheckPermission("sale:exchange:export")
    @GetMapping("/export")
    @Operation(summary = "导出换货单列表（xlsx）")
    public ResponseEntity<byte[]> export(SaleExchangeQuery query) {
        byte[] bytes = saleExchangeService.exportExcel(query);
        String filename = "销售换货单_" + LocalDate.now() + ".xlsx";
        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded)
                .body(bytes);
    }

    private String currentUserName() {
        try {
            return StpUtil.getLoginIdAsString();
        } catch (Exception e) {
            return "system";
        }
    }
}
