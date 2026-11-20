package cn.aiedge.erp.b2b.controller;

import cn.aiedge.erp.b2b.dto.ApiResponse;
import cn.aiedge.erp.b2b.dto.InvoiceCreateRequest;
import cn.aiedge.erp.b2b.dto.InvoiceDTO;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.service.MallInvoiceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商城买家发票申请（C 端）。
 *
 * <p>全部端点要求登录；金额由服务端按订单真实总额写入，不接受前端传值。
 * 本期只登记申请，不税控开票。</p>
 */
@RestController
@RequestMapping("/api/v1/mall/invoices")
@Tag(name = "商城发票", description = "买家提交与查询发票申请")
@RequiredArgsConstructor
public class MallInvoiceController {

    private final MallInvoiceService mallInvoiceService;

    @Operation(summary = "提交发票申请", description = "对本人商城订单提交开票申请，金额取订单总额，初始状态为 PENDING")
    @PostMapping
    public ApiResponse<InvoiceDTO> create(@RequestBody InvoiceCreateRequest request) {
        InvoiceDTO dto = mallInvoiceService.create(request);
        return ApiResponse.success("发票申请已提交", dto);
    }

    @Operation(summary = "发票申请列表", description = "分页获取当前买家的发票申请")
    @GetMapping
    public ApiResponse<PageResult<InvoiceDTO>> list(
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") int pageSize,
            @Parameter(description = "开票状态") @RequestParam(required = false) String status) {
        return ApiResponse.success(mallInvoiceService.list(pageNum, pageSize, status));
    }

    @Operation(summary = "发票申请详情", description = "仅能查看本人提交的发票申请")
    @GetMapping("/{id}")
    public ApiResponse<InvoiceDTO> detail(
            @Parameter(description = "发票申请ID") @PathVariable Long id) {
        return ApiResponse.success(mallInvoiceService.getDetail(id));
    }
}
