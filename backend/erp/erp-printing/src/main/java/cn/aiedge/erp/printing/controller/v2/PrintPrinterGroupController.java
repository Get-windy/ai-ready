package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.PrinterGroupRequest;
import cn.aiedge.erp.printing.dto.v2.PrinterGroupVO;
import cn.aiedge.erp.printing.service.PrintPrinterGroupService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Slf4j
@Tag(name = "V2-打印机组", description = "多台打印机的逻辑分组；链路步骤可绑定分组一次分发多机")
@RestController
@RequestMapping("/api/v2/print/printer-groups")
@RequiredArgsConstructor
public class PrintPrinterGroupController {

    private final PrintPrinterGroupService groupService;

    private Long resolveTenantId(Long headerTenantId) {
        if (headerTenantId != null) {
            return headerTenantId;
        }
        try {
            Object sessionTenantId = StpUtil.getSession().get("tenantId");
            if (sessionTenantId instanceof Number number) {
                return number.longValue();
            }
        } catch (Exception e) {
            log.warn("无法从Sa-Token会话获取tenantId: {}", e.getMessage());
        }
        return 1L;
    }

    private Long resolveUserId(Long headerUserId) {
        if (headerUserId != null) {
            return headerUserId;
        }
        try {
            return StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return 0L;
        }
    }

    @Operation(summary = "打印机组分页")
    @SaCheckPermission("print:printer-group:list")
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> page(
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "20") Long pageSize,
            @RequestParam(required = false) String keyword,
            @RequestHeader(required = false) Long tenantId) {
        Page<PrinterGroupVO> result = groupService.page(
                resolveTenantId(tenantId), pageNum.intValue(), pageSize.intValue(), keyword);
        return ResponseEntity.ok(ApiResponse.ok(result));
    }

    @Operation(summary = "打印机组详情")
    @SaCheckPermission("print:printer-group:detail")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<Object>> detail(
            @PathVariable Long id,
            @RequestHeader(required = false) Long tenantId) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.detail(id, resolveTenantId(tenantId))));
    }

    @Operation(summary = "新建打印机组")
    @SaCheckPermission("print:printer-group:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Object>> create(
            @Valid @RequestBody PrinterGroupRequest request,
            @RequestHeader(required = false) Long tenantId,
            @RequestHeader(required = false) Long userId) {
        PrinterGroupVO vo = groupService.create(request, resolveTenantId(tenantId), resolveUserId(userId));
        return ResponseEntity.ok(ApiResponse.ok(vo));
    }

    @Operation(summary = "编辑打印机组（全量替换组内打印机）")
    @SaCheckPermission("print:printer-group:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Object>> update(
            @PathVariable Long id,
            @Valid @RequestBody PrinterGroupRequest request,
            @RequestHeader(required = false) Long tenantId,
            @RequestHeader(required = false) Long userId) {
        PrinterGroupVO vo = groupService.update(id, request, resolveTenantId(tenantId), resolveUserId(userId));
        return ResponseEntity.ok(ApiResponse.ok(vo));
    }

    @Operation(summary = "删除打印机组")
    @SaCheckPermission("print:printer-group:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Object>> delete(
            @PathVariable Long id,
            @RequestHeader(required = false) Long tenantId) {
        groupService.delete(id, resolveTenantId(tenantId));
        return ResponseEntity.ok(ApiResponse.ok(Boolean.TRUE));
    }
}
