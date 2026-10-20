package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.service.PrintTemplateSeedService;
import cn.aiedge.erp.printing.support.PrintTenantSupport;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内置打印模板种子接口。
 *
 * <p>租户开通时由 {@code TenantRegistrationService#approve} 自动预置；本控制器用于
 * 存量租户补跑、单页面重跑，以及管理页查看覆盖情况。租户一律取当前登录会话，
 * 不接受请求参数指定，避免跨租户写入。</p>
 */
@Tag(name = "V2-打印模板种子", description = "平台内置模板预置、补跑与覆盖统计")
@RestController
@RequestMapping("/api/v2/print/templates")
@RequiredArgsConstructor
public class PrintTemplateSeedController {

    private final PrintTemplateSeedService seedService;

    @Operation(summary = "预置内置打印模板（幂等，可按页面补跑）")
    @SaCheckPermission("print:template:create")
    @PostMapping("/seed")
    public ResponseEntity<ApiResponse<Object>> seed(
            @RequestParam(defaultValue = "false") boolean overwrite,
            @RequestParam(required = false) String pageCode) {
        Long tenantId = PrintTenantSupport.currentTenantId();
        PrintTemplateSeedService.SeedReport report = seedService.seed(tenantId, overwrite, pageCode);
        return ResponseEntity.ok(ApiResponse.ok(report));
    }

    @Operation(summary = "内置模板覆盖情况（expected / seeded / missing）")
    @SaCheckPermission("print:template:list")
    @GetMapping("/seed/status")
    public ResponseEntity<ApiResponse<Object>> status() {
        Long tenantId = PrintTenantSupport.currentTenantId();
        return ResponseEntity.ok(ApiResponse.ok(seedService.status(tenantId)));
    }
}
