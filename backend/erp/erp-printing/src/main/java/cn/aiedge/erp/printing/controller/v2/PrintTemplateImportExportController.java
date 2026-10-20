package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateImportResult;
import cn.aiedge.erp.printing.service.PrintTemplateImportExportService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 打印模板导入/导出。
 *
 * <p>独立成控制器（不改动 PrintTemplateV2Controller 的既有方法）：
 * 导入导出是批处理能力，鉴权与冲突策略都和管理页的 CRUD 不同。</p>
 */
@Tag(name = "V2-打印模板导入导出", description = "模板 JSON 批量导出与导入（skip/overwrite/rename）")
@RestController
@RequestMapping("/api/v2/print/templates")
@RequiredArgsConstructor
public class PrintTemplateImportExportController {

    private final PrintTemplateImportExportService importExportService;

    @Operation(summary = "导出模板（单条返回对象，多条返回数组）")
    @SaCheckPermission("print:template:list")
    @GetMapping("/export")
    public ResponseEntity<ApiResponse<Object>> export(
            @RequestParam(required = false) String pageCode,
            @RequestParam(required = false) String scene) {
        return ResponseEntity.ok(ApiResponse.ok(importExportService.exportTemplates(pageCode, scene)));
    }

    @Operation(summary = "导入模板（JSON 对象或数组）")
    @SaCheckPermission(value = {"print:template:create", "print:template:update"}, mode = SaMode.OR)
    @PostMapping("/import")
    public ResponseEntity<ApiResponse<Object>> importTemplates(
            @RequestParam(defaultValue = "skip") String strategy,
            @RequestBody JsonNode payload) {
        PrintTemplateImportResult result = importExportService.importTemplates(payload, strategy);
        return ResponseEntity.ok(ApiResponse.ok(result));
    }
}
