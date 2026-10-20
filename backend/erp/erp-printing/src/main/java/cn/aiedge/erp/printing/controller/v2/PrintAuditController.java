package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.PrintAuditQuery;
import cn.aiedge.erp.printing.service.PrintAuditService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 打印审计日志查询。
 */
@Tag(name = "V2-打印审计", description = "按租户查询打印记录（分页 + 多条件筛选）")
@RestController
@RequestMapping("/api/v2/print/audit")
@RequiredArgsConstructor
public class PrintAuditController {

    private final PrintAuditService auditService;

    @Operation(summary = "打印审计日志分页查询")
    @SaCheckPermission("print:log:list")
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> page(PrintAuditQuery query) {
        return ResponseEntity.ok(ApiResponse.ok(auditService.page(query)));
    }
}
