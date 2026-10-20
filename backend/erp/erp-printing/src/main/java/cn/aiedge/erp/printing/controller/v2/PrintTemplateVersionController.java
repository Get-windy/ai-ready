package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateVersionVO;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplateVersion;
import cn.aiedge.erp.printing.service.PrintTemplateVersionService;
import cn.aiedge.erp.printing.support.PrintTenantSupport;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 打印模板版本：历史查看、手动快照与回滚。
 *
 * <p>租户只从登录会话解析，不接受请求头覆盖，防止跨租户读取版本内容。</p>
 */
@Tag(name = "V2-打印模板版本", description = "模板发布/修改快照、历史查看与回滚")
@RestController
@RequestMapping("/api/v2/print/templates/{id}/versions")
@RequiredArgsConstructor
public class PrintTemplateVersionController {

    private final PrintTemplateVersionService versionService;
    private final ObjectMapper objectMapper;

    @Operation(summary = "模板版本列表")
    @SaCheckPermission("print:template:list")
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> list(@PathVariable Long id) {
        Long tenantId = PrintTenantSupport.currentTenantId();
        List<SysPrintTemplateVersion> versions = versionService.list(tenantId, id);
        List<PrintTemplateVersionVO> body = new ArrayList<>(versions.size());
        for (SysPrintTemplateVersion version : versions) {
            body.add(toVO(version));
        }
        return ResponseEntity.ok(ApiResponse.ok(body));
    }

    @Operation(summary = "模板版本详情")
    @SaCheckPermission("print:template:detail")
    @GetMapping("/{versionNo}")
    public ResponseEntity<ApiResponse<Object>> get(@PathVariable Long id, @PathVariable Integer versionNo) {
        Long tenantId = PrintTenantSupport.currentTenantId();
        SysPrintTemplateVersion version = versionService.get(tenantId, id, versionNo);
        if (version == null) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板版本不存在: " + versionNo));
        }
        return ResponseEntity.ok(ApiResponse.ok(toVO(version)));
    }

    @Operation(summary = "手动创建模板快照")
    @SaCheckPermission("print:template:update")
    @PostMapping("/snapshot")
    public ResponseEntity<ApiResponse<Object>> snapshot(@PathVariable Long id) {
        Long tenantId = PrintTenantSupport.currentTenantId();
        Long userId = PrintTenantSupport.currentUserId();
        SysPrintTemplateVersion version = versionService.snapshot(tenantId, id, userId);
        return ResponseEntity.ok(ApiResponse.ok(toVO(version)));
    }

    @Operation(summary = "回滚到指定模板版本")
    @SaCheckPermission("print:template:update")
    @PostMapping("/{versionNo}/rollback")
    public ResponseEntity<ApiResponse<Object>> rollback(@PathVariable Long id, @PathVariable Integer versionNo) {
        Long tenantId = PrintTenantSupport.currentTenantId();
        Long userId = PrintTenantSupport.currentUserId();
        SysPrintTemplate restored = versionService.rollback(tenantId, id, versionNo, userId);
        return ResponseEntity.ok(ApiResponse.ok(restored));
    }

    private PrintTemplateVersionVO toVO(SysPrintTemplateVersion version) {
        PrintTemplateVersionVO vo = new PrintTemplateVersionVO();
        vo.setVersionId(version.getVersionId());
        vo.setTemplateId(version.getTemplateId());
        vo.setTenantId(version.getTenantId());
        vo.setVersionNo(version.getVersionNo());
        vo.setPaperSize(version.getPaperSize());
        vo.setPaperWidth(version.getPaperWidth());
        vo.setPaperHeight(version.getPaperHeight());
        vo.setMarginTop(version.getMarginTop());
        vo.setMarginBottom(version.getMarginBottom());
        vo.setMarginLeft(version.getMarginLeft());
        vo.setMarginRight(version.getMarginRight());
        vo.setStatus(version.getStatus());
        vo.setCreatedBy(version.getCreatedBy());
        vo.setCreatedAt(version.getCreatedAt());
        try {
            if (version.getTemplateJson() != null && !version.getTemplateJson().isBlank()) {
                Map<String, Object> json = objectMapper.readValue(
                        version.getTemplateJson(), new TypeReference<Map<String, Object>>() {});
                vo.setTemplateJson(json);
            }
        } catch (Exception e) {
            // 历史快照可能来自人工修改过的数据：解析失败不阻断查看，返回 null 由前端提示
            vo.setTemplateJson(null);
        }
        return vo;
    }
}
