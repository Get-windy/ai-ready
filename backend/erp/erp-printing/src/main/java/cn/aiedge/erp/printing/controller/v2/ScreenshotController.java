package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.ScreenshotCreateRequest;
import cn.aiedge.erp.printing.dto.v2.ScreenshotVO;
import cn.aiedge.erp.printing.service.ScreenshotService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import cn.dev33.satoken.annotation.SaCheckPermission;

@Tag(name = "V2-截图服务", description = "打印模板截图生成、预览图获取，预留微信发送扩展")
@RestController
@RequestMapping("/api/v2/print/screenshots")
@RequiredArgsConstructor
public class ScreenshotController {

    private final ScreenshotService screenshotService;

    /** 截图任务必须落在登录账号所属租户；解析不到就拒绝。 */
    private Long currentTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    @Operation(summary = "创建截图任务")
    @SaCheckPermission("print:screenshot:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Object>> create(
            @Valid @RequestBody ScreenshotCreateRequest request,
            @RequestHeader(required = false) Long tenantId,
            @RequestHeader(required = false) Long userId) {
        tenantId = currentTenantId();
        userId = SecurityUtils.getCurrentUserId();
        ScreenshotVO vo = screenshotService.createScreenshotTask(request, tenantId, userId);
        return ResponseEntity.ok(ApiResponse.ok(vo));
    }

    @Operation(summary = "获取截图详情")
    @SaCheckPermission("print:screenshot:detail")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<Object>> get(@PathVariable Long id,
                                                   @RequestHeader(required = false) Long tenantId) {
        tenantId = currentTenantId();
        ScreenshotVO vo = screenshotService.getScreenshot(id, tenantId);
        return ResponseEntity.ok(ApiResponse.ok(vo));
    }

    @Operation(summary = "截图任务列表")
    @SaCheckPermission("print:screenshot:list")
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> list(
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "20") Integer size,
            @RequestHeader(required = false) Long tenantId) {
        tenantId = currentTenantId();
        Page<ScreenshotVO> pageResult = screenshotService.listScreenshots(page, size, tenantId);
        return ResponseEntity.ok(ApiResponse.ok(pageResult));
    }

    @Operation(summary = "前端截图回调 - 上传截图结果")
    @SaCheckPermission("print:screenshot:complete")
    @PutMapping("/{id}/complete")
    public ResponseEntity<ApiResponse<Object>> complete(
            @PathVariable Long id,
            @RequestParam(required = false) String imageUrl,
            @RequestParam(required = false) String imageBase64,
            @RequestParam(required = false) Integer width,
            @RequestParam(required = false) Integer height,
            @RequestParam(required = false) Long fileSize) {
        screenshotService.completeScreenshot(id, imageUrl, imageBase64, width, height, fileSize);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    @Operation(summary = "重试截图任务（超时后可重新调起，无需重新打印）")
    @SaCheckPermission("print:screenshot:retry")
    @PostMapping("/{id}/retry")
    public ResponseEntity<ApiResponse<Object>> retry(@PathVariable Long id) {
        screenshotService.retryScreenshot(id);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }
}
