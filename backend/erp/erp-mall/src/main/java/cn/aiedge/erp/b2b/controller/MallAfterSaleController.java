package cn.aiedge.erp.b2b.controller;

import cn.aiedge.erp.b2b.dto.AfterSaleCreateRequest;
import cn.aiedge.erp.b2b.dto.AfterSaleDTO;
import cn.aiedge.erp.b2b.dto.ApiResponse;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.service.MallAfterSaleService;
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
 * 商城买家售后申请（C 端）。
 *
 * <p>全部端点要求登录（不在 Sa-Token 匿名白名单内）；订单归属与租户校验在服务层完成。</p>
 */
@RestController
@RequestMapping("/api/v1/mall/after-sales")
@Tag(name = "商城售后", description = "买家提交与查询售后申请")
@RequiredArgsConstructor
public class MallAfterSaleController {

    private final MallAfterSaleService mallAfterSaleService;

    @Operation(summary = "提交售后申请", description = "对本人商城订单提交退货/换货申请，初始状态为 PENDING")
    @PostMapping
    public ApiResponse<AfterSaleDTO> create(@RequestBody AfterSaleCreateRequest request) {
        AfterSaleDTO dto = mallAfterSaleService.create(request);
        return ApiResponse.success("售后申请已提交", dto);
    }

    @Operation(summary = "售后申请列表", description = "分页获取当前买家的售后申请")
    @GetMapping
    public ApiResponse<PageResult<AfterSaleDTO>> list(
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") int pageSize,
            @Parameter(description = "处理状态") @RequestParam(required = false) String status) {
        return ApiResponse.success(mallAfterSaleService.list(pageNum, pageSize, status));
    }

    @Operation(summary = "售后申请详情", description = "仅能查看本人提交的售后申请")
    @GetMapping("/{id}")
    public ApiResponse<AfterSaleDTO> detail(
            @Parameter(description = "售后申请ID") @PathVariable Long id) {
        return ApiResponse.success(mallAfterSaleService.getDetail(id));
    }
}
