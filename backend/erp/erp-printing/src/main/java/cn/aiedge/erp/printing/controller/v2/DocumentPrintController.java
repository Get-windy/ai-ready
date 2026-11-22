package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.BatchDocumentPrintRequest;
import cn.aiedge.erp.printing.dto.v2.DocumentPreviewRequest;
import cn.aiedge.erp.printing.dto.v2.DocumentPrintResult;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.service.DocumentPrintService;
import cn.aiedge.erp.printing.service.PrintAuditService;
import cn.aiedge.erp.printing.service.PrintPdfService;
import cn.aiedge.erp.printing.support.PrintTemplateScene;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单据打印（业务级接口）。
 *
 * 页面只给 pageCode + 单据主键，取数/挑模板/渲染都在后端；
 * 这是「打印做成系统级组件」的对外契约，新页面接入不需要写任何渲染代码。
 *
 * 与 {@code /api/v2/print/format/render} 的分工：
 *   · 本接口是**业务级**的，页面用；
 *   · format/render 是**开发者级**的，接收两个字符串，供设计器预览与调试。
 */
@Tag(name = "V2-单据打印", description = "按页面编码 + 单据主键渲染打印内容，页面无需关心模板与取数")
@RestController
@RequestMapping("/api/v2/print/documents")
@RequiredArgsConstructor
public class DocumentPrintController {

    private final DocumentPrintService documentPrintService;
    private final PrintAuditService printAuditService;
    private final PrintPdfService printPdfService;

    @Operation(summary = "已注册数据装配器的页面编码（接入检查用）")
    @SaCheckPermission("print:template:list")
    @GetMapping("/page-codes")
    public ResponseEntity<ApiResponse<Object>> pageCodes() {
        return ResponseEntity.ok(ApiResponse.ok(documentPrintService.supportedPageCodes()));
    }

    @Operation(summary = "页面已发布模板列表（含是否后端可装配数据）")
    @SaCheckPermission("print:template:list")
    @GetMapping("/{pageCode}/templates")
    public ResponseEntity<ApiResponse<Object>> templates(
            @PathVariable String pageCode,
            @RequestParam(required = false) String scene) {
        // 缺省 DOC：单据打印弹窗的老调用方（不传 scene）行为不变
        String resolvedScene = PrintTemplateScene.normalizeScene(scene);
        List<SysPrintTemplate> published = documentPrintService.listPublished(pageCode, resolvedScene);
        List<Map<String, Object>> templates = new ArrayList<>();
        Long defaultTemplateId = null;
        for (SysPrintTemplate template : published) {
            // 连 templateJson 一起下发：打印弹窗拿到模板后要立刻渲染（兼容路径），
            // 若改成「选中后再单独取详情」，权限面会从 print:template:list 收窄到
            // print:template:detail —— 只有 list 的角色会突然打不出预览。
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("templateId", template.getTemplateId());
            item.put("templateName", template.getTemplateName());
            item.put("scene", template.getScene());
            item.put("templateMode", template.getTemplateMode());
            item.put("isDefault", Boolean.TRUE.equals(template.getIsDefault()));
            item.put("paperSize", template.getPaperSize());
            item.put("version", template.getVersion());
            item.put("updatedAt", template.getUpdatedAt());
            item.put("templateJson", template.getTemplateJson());
            templates.add(item);
            if (defaultTemplateId == null && Boolean.TRUE.equals(template.getIsDefault())) {
                defaultTemplateId = template.getTemplateId();
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("pageCode", pageCode);
        // supported=false 表示该页面还没实现 PrintDataProvider，只能走「页面自己给数据」的老路
        body.put("supported", documentPrintService.supports(pageCode));
        body.put("defaultTemplateId", defaultTemplateId != null ? defaultTemplateId
                : (templates.isEmpty() ? null : templates.get(0).get("templateId")));
        body.put("templates", templates);
        return ResponseEntity.ok(ApiResponse.ok(body));
    }

    @Operation(summary = "页面可引用的模板字段清单（设计器字段选择用）")
    @SaCheckPermission("print:template:list")
    @GetMapping("/{pageCode}/fields")
    public ResponseEntity<ApiResponse<Object>> fields(@PathVariable String pageCode) {
        return ResponseEntity.ok(ApiResponse.ok(documentPrintService.pageFields(pageCode)));
    }

    @Operation(summary = "设计器预览：当前单据真实数据 + 未保存的模板正文")
    @SaCheckPermission("print:format:view")
    @PostMapping("/{pageCode}/{documentId}/preview")
    public ResponseEntity<ApiResponse<Object>> preview(
            @PathVariable String pageCode,
            @PathVariable Long documentId,
            @Valid @RequestBody DocumentPreviewRequest request) {
        // 设计器预览不记打印审计/次数：它不是一次真实打印，只回答「这样改会打成什么样」
        String html = documentPrintService.previewHtml(pageCode, documentId, request.getTemplateJson());
        return ResponseEntity.ok(ApiResponse.ok(Map.of("html", html)));
    }

    @Operation(summary = "按单据渲染打印内容")
    @SaCheckPermission("print:format:view")
    @PostMapping("/{pageCode}/{documentId}/render")
    public ResponseEntity<ApiResponse<Object>> render(
            @PathVariable String pageCode,
            @PathVariable Long documentId,
            @RequestParam(required = false) Long templateId) {
        // 最小 hook：成功后做次数校验并记审计，失败（含超限）也记一条 FAIL 后原样抛出
        DocumentPrintResult result = null;
        try {
            result = documentPrintService.render(pageCode, documentId, templateId);
            printAuditService.checkLimitAndRecordSuccess(pageCode, documentId, result, 1, "LOCAL");
            return ResponseEntity.ok(ApiResponse.ok(result));
        } catch (RuntimeException e) {
            printAuditService.recordFailure(pageCode, documentId,
                    result == null ? templateId : result.getTemplateId(),
                    result == null ? null : result.getTemplateName(),
                    result == null ? null : result.getDocumentNo(),
                    e.getMessage(), 1, "LOCAL");
            throw e;
        }
    }

    @Operation(summary = "重打/补打（复用渲染 + 审计）")
    @SaCheckPermission("print:format:view")
    @PostMapping("/{pageCode}/{documentId}/reprint")
    public ResponseEntity<ApiResponse<Object>> reprint(
            @PathVariable String pageCode,
            @PathVariable Long documentId,
            @RequestParam(required = false) Long templateId,
            @RequestParam(defaultValue = "1") Integer copies,
            @RequestParam(defaultValue = "LOCAL") String printMode) {
        int copyCount = copies == null || copies < 1 ? 1 : copies;
        String mode = "REMOTE".equalsIgnoreCase(printMode) ? "REMOTE" : "LOCAL";
        DocumentPrintResult result = null;
        try {
            result = documentPrintService.render(pageCode, documentId, templateId);
            printAuditService.checkLimitAndRecordSuccess(pageCode, documentId, result, copyCount, mode);
            return ResponseEntity.ok(ApiResponse.ok(result));
        } catch (RuntimeException e) {
            printAuditService.recordFailure(pageCode, documentId,
                    result == null ? templateId : result.getTemplateId(),
                    result == null ? null : result.getTemplateName(),
                    result == null ? null : result.getDocumentNo(),
                    e.getMessage(), copyCount, mode);
            throw e;
        }
    }

    @Operation(summary = "批量按单据渲染打印内容（列表勾选多张一次取回）")
    @SaCheckPermission("print:format:view")
    @PostMapping("/{pageCode}/batch/render")
    public ResponseEntity<ApiResponse<Object>> batchRender(
            @PathVariable String pageCode,
            @Valid @RequestBody BatchDocumentPrintRequest request) {
        List<Long> ids = request.getDocumentIds();
        if (ids.size() > 200) {
            throw BusinessException.badRequest("单次最多批量打印 200 张单据");
        }

        List<DocumentPrintResult> results = new ArrayList<>(ids.size());
        for (Long documentId : ids) {
            DocumentPrintResult result = null;
            try {
                result = documentPrintService.render(pageCode, documentId, request.getTemplateId());
                printAuditService.checkLimitAndRecordSuccess(pageCode, documentId, result, 1, "LOCAL");
                results.add(result);
            } catch (RuntimeException e) {
                printAuditService.recordFailure(pageCode, documentId,
                        result == null ? request.getTemplateId() : result.getTemplateId(),
                        result == null ? null : result.getTemplateName(),
                        result == null ? null : result.getDocumentNo(),
                        e.getMessage(), 1, "LOCAL");
                throw e;
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("pageCode", pageCode);
        body.put("count", results.size());
        body.put("documents", results);
        return ResponseEntity.ok(ApiResponse.ok(body));
    }

    @Operation(summary = "单据打印 PDF（存档/下载）")
    @SaCheckPermission("print:format:view")
    @PostMapping("/{pageCode}/{documentId}/pdf")
    public ResponseEntity<byte[]> pdf(
            @PathVariable String pageCode,
            @PathVariable Long documentId,
            @RequestParam(required = false) Long templateId) {
        DocumentPrintResult result = documentPrintService.render(pageCode, documentId, templateId);
        byte[] pdf = printPdfService.toPdf(result.getHtml());

        String baseName = result.getDocumentNo() != null && !result.getDocumentNo().isBlank()
                ? result.getDocumentNo()
                : pageCode + "-" + documentId;
        // 文件名里不能出现路径分隔符等非法字符
        String filename = baseName.replaceAll("[\\\\/:*?\"<>|]", "_") + ".pdf";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(filename, StandardCharsets.UTF_8)
                .build());
        headers.setContentLength(pdf.length);
        return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
    }
}
