package cn.aiedge.erp.sale.returnDoc.controller;

import cn.aiedge.base.org.OrgAttributionResolver;
import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.sale.returnDoc.entity.SaleReturnDoc;
import cn.aiedge.erp.sale.returnDoc.entity.SaleReturnDocItem;
import cn.aiedge.erp.sale.returnDoc.service.SaleReturnDocService;
import cn.aiedge.common.result.ApiResponse;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@RestController
@RequestMapping("/api/erp/sale/return-doc")
@RequiredArgsConstructor
@Tag(name = "销售退货单管理", description = "销售退货单的创建、审批、执行等操作")
public class SaleReturnDocController {

    private final SaleReturnDocService saleReturnDocService;
    private final OrgAttributionResolver orgAttributionResolver;
    /** 单据归属：明细子资源同样按详情口径校验。 */
    private final DocOwnershipGuard docOwnershipGuard;

    @SaCheckPermission("sale:return-doc:list")
    @GetMapping("/page")
    @Operation(summary = "分页查询退货单")
    @SaCheckLogin
    public ApiResponse<Page<SaleReturnDoc>> page(
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String customerName,
            @RequestParam(required = false) String handlerName,
            @RequestParam(required = false) String deptName,
            @RequestParam(required = false) String warehouseName,
            @RequestParam(required = false) String productName,
            @RequestParam(required = false) String itemRemark,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String generateType,
            @RequestParam(required = false) String settleStatus,
            @RequestParam(required = false) Integer printCount,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String creatorName,
            @RequestParam(required = false) String bookkeeperName,
            @RequestParam(required = false) String auditorName,
            @RequestParam(required = false) String submitBy,
            @RequestParam(required = false) String productLineAttr,
            @RequestParam(required = false) String remark,
            @RequestParam(required = false) String summary,
            @RequestParam(required = false) String deliveryMethod,
            @RequestParam(required = false) Integer extNum1,
            @RequestParam(required = false) Integer extNum2,
            @RequestParam(required = false) String extText1,
            @RequestParam(required = false) String extText2,
            @RequestParam(required = false) String extText3,
            @RequestParam(required = false) String contactName,
            @RequestParam(required = false) String contactPhone,
            @RequestParam(required = false) String contactAddress,
            @RequestParam(required = false) String auditTime,
            @RequestParam(required = false) String salesType,
            @RequestParam(required = false) String receiverName,
            @RequestParam(required = false) String logisticsCompany,
            @RequestParam(required = false) String waybillNo,
            @RequestParam(required = false) String region,
            @RequestParam(required = false) Boolean showRedFlush) {
        Page<SaleReturnDoc> result = saleReturnDocService.pageList(pageNum, pageSize, keyword, customerName,
                handlerName, deptName, warehouseName, productName, itemRemark, status,
                generateType, settleStatus, printCount, startDate, endDate, categoryId,
                creatorName, bookkeeperName, auditorName, submitBy, productLineAttr, remark, summary,
                deliveryMethod, extNum1, extNum2, extText1, extText2, extText3,
                contactName, contactPhone, contactAddress, auditTime, salesType,
                receiverName, logisticsCompany, waybillNo, region, showRedFlush);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:list")
    @GetMapping("/next-no")
    @Operation(summary = "获取下一退货单号（后端号段）")
    @SaCheckLogin
    public ApiResponse<String> nextNo() {
        return ApiResponse.ok(saleReturnDocService.generateReturnDocNo());
    }

    @SaCheckPermission("sale:return-doc:view")
    @GetMapping("/page-detail")
    @Operation(summary = "分页查询退货单明细（按明细）")
    @SaCheckLogin
    public ApiResponse<Page<Map<String, Object>>> pageDetail(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "客户ID") @RequestParam(required = false) Long customerId,
            @Parameter(description = "仓库ID") @RequestParam(required = false) Long warehouseId,
            @Parameter(description = "状态") @RequestParam(required = false) Integer status,
            @Parameter(description = "退货单号") @RequestParam(required = false) String returnDocNo,
            @Parameter(description = "商品名称") @RequestParam(required = false) String productName,
            @Parameter(description = "经手人ID") @RequestParam(required = false) Long handlerId,
            @Parameter(description = "部门名称") @RequestParam(required = false) String deptName,
            @Parameter(description = "结算状态") @RequestParam(required = false) String settleStatus,
            @Parameter(description = "销售类型") @RequestParam(required = false) String salesType,
            @Parameter(description = "商品行属性") @RequestParam(required = false) String productLineAttr,
            @Parameter(description = "明细备注") @RequestParam(required = false) String itemRemark,
            @Parameter(description = "开始日期") @RequestParam(required = false) String startDate,
            @Parameter(description = "结束日期") @RequestParam(required = false) String endDate,
            @Parameter(description = "制单人") @RequestParam(required = false) String creatorName,
            @Parameter(description = "审核人") @RequestParam(required = false) String auditorName,
            @Parameter(description = "单据备注") @RequestParam(required = false) String remark,
            @Parameter(description = "是否赠品") @RequestParam(required = false) Boolean isGift,
            @Parameter(description = "审核时间") @RequestParam(required = false) String auditTime,
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") int pageSize) {
        Page<Map<String, Object>> result = saleReturnDocService.pageDetail(
                keyword, customerId, warehouseId, status, returnDocNo, productName,
                handlerId, deptName, settleStatus, salesType, productLineAttr,
                itemRemark, startDate, endDate, pageNum, pageSize,
                creatorName, auditorName, remark, isGift, auditTime);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:detail")
    @GetMapping("/{id}")
    @Operation(summary = "获取退货单详情")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> getById(@PathVariable Long id) {
        SaleReturnDoc data = saleReturnDocService.getByIdWithItems(id);
        return ApiResponse.ok(data);
    }

    @SaCheckPermission("sale:return-doc:detail")
    @GetMapping("/returnDocNo/{returnDocNo}")
    @Operation(summary = "根据退货单号获取退货单")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> getByReturnDocNo(@PathVariable String returnDocNo) {
        SaleReturnDoc data = saleReturnDocService.getByReturnDocNo(returnDocNo);
        return ApiResponse.ok(data);
    }

    @SaCheckPermission("sale:return-doc:create")
    @PostMapping
    @Operation(summary = "创建退货单")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> create(@RequestBody SaleReturnDoc returnDoc) {
        // B7-3：单据头组织优先，未选则回退用户默认组织（写路径唯一入口，绝不读组织筛选上下文）
        returnDoc.setOrgId(orgAttributionResolver.resolveBillOrg(returnDoc.getOrgId(), StpUtil.getLoginIdAsLong()));
        SaleReturnDoc result = saleReturnDocService.createReturnDoc(returnDoc);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:update")
    @PutMapping("/{id}")
    @Operation(summary = "更新退货单")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> update(@PathVariable Long id, @RequestBody SaleReturnDoc returnDoc) {
        returnDoc.setId(id);
        SaleReturnDoc result = saleReturnDocService.updateReturnDoc(returnDoc);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:submit")
    @PostMapping("/{id}/submit")
    @Operation(summary = "提交审批")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> submit(@PathVariable Long id) {
        SaleReturnDoc result = saleReturnDocService.submitForApproval(id);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:approve")
    @PostMapping("/{id}/approve")
    @Operation(summary = "审批退货单")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> approve(
            @PathVariable Long id,
            @Parameter(description = "审批意见") @RequestParam(required = false) String note) {
        SaleReturnDoc result = saleReturnDocService.approve(id, note);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:approve")
    @PostMapping("/{id}/reject")
    @Operation(summary = "拒绝退货单")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> reject(
            @PathVariable Long id,
            @Parameter(description = "拒绝原因") @RequestParam String reason) {
        SaleReturnDoc result = saleReturnDocService.reject(id, reason);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:complete")
    @PostMapping("/{id}/complete")
    @Operation(summary = "完成退货单")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> complete(@PathVariable Long id) {
        SaleReturnDoc result = saleReturnDocService.complete(id);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:cancel")
    @PostMapping("/{id}/cancel")
    @Operation(summary = "取消退货单")
    @SaCheckLogin
    public ApiResponse<SaleReturnDoc> cancel(
            @PathVariable Long id,
            @Parameter(description = "取消原因") @RequestParam(required = false) String reason) {
        SaleReturnDoc result = saleReturnDocService.cancel(id, reason);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:approve")
    @PostMapping("/batch-approve")
    @Operation(summary = "批量审批退货单")
    @SaCheckLogin
    public ApiResponse<Map<String, Object>> batchApprove(
            @RequestBody List<Long> ids,
            @Parameter(description = "审批意见") @RequestParam(required = false) String note) {
        int count = saleReturnDocService.batchApprove(ids, note);
        Map<String, Object> result = Map.of("approved", count, "total", ids.size());
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:list")
    @GetMapping("/{id}/items")
    @Operation(summary = "获取退货单明细")
    @SaCheckLogin
    public ApiResponse<List<SaleReturnDocItem>> getItems(@PathVariable Long id) {
        // 明细子资源同样属于详情读取：直连 ID 也要过归属校验
        SaleReturnDoc doc = saleReturnDocService.getById(id);
        if (doc != null && !docOwnershipGuard.canViewDoc(doc.getCreateBy(),
                Integer.valueOf(0).equals(doc.getStatus()))) {
            throw BusinessException.forbidden("无权查看他人的单据");
        }
        List<SaleReturnDocItem> items = saleReturnDocService.getItems(id);
        return ApiResponse.ok(items);
    }

    @SaCheckPermission("sale:return-doc:delete")
    @DeleteMapping("/{id}")
    @Operation(summary = "删除退货单（仅草稿）")
    @SaCheckLogin
    public ApiResponse<Void> delete(@PathVariable Long id) {
        saleReturnDocService.deleteReturnDoc(id);
        return ApiResponse.ok(null);
    }

    @SaCheckPermission("sale:return-doc:delete")
    @DeleteMapping("/batch")
    @Operation(summary = "批量删除退货单（逐个校验状态，仅草稿可删）")
    @SaCheckLogin
    public ApiResponse<Boolean> batchDelete(@RequestBody List<Long> ids) {
        boolean result = saleReturnDocService.deleteReturnDocs(ids);
        return ApiResponse.ok(result);
    }

    @SaCheckPermission("sale:return-doc:export")
    @GetMapping("/export")
    @Operation(summary = "导出退货单列表")
    @SaCheckLogin
    public ApiResponse<List<SaleReturnDoc>> export(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "客户名称") @RequestParam(required = false) String customerName,
            @Parameter(description = "状态") @RequestParam(required = false) Integer status) {
        List<SaleReturnDoc> result = saleReturnDocService.exportList(keyword, customerName, status);
        return ApiResponse.ok(result);
    }
}
