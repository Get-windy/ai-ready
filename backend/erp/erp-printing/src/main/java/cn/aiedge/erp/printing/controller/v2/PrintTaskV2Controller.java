package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.*;
import cn.aiedge.erp.printing.entity.v2.SysPrintTask;
import cn.aiedge.erp.printing.mapper.SysPrintTaskMapper;
import cn.aiedge.erp.printing.service.ChainExecutorService;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Tag(name = "V2-打印任务管理", description = "支持单模板打印和链路打印，含截图确认流程")
@RestController
@RequestMapping("/api/v2/print/tasks")
@RequiredArgsConstructor
public class PrintTaskV2Controller {

    private final ChainExecutorService chainExecutorService;
    private final SysPrintTaskMapper taskMapper;

    /** 打印任务必须落在登录账号所属租户；解析不到就拒绝，不再回落到租户 1。 */
    private Long currentTenantId() {
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw BusinessException.unauthorized("无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    @Operation(summary = "按链路执行打印")
    @SaCheckPermission("print:task:execute")
    @PostMapping("/by-chain")
    public ResponseEntity<ApiResponse<Object>> executeByChain(
            @Valid @RequestBody ChainTaskExecuteRequest request,
            @RequestHeader(required = false) Long tenantId,
            @RequestHeader(required = false) Long userId) {
        // 租户/操作人一律取登录会话：请求头可伪造，不能作为跨租户写入的依据。
        tenantId = currentTenantId();
        userId = SecurityUtils.getCurrentUserId();
        List<PrintTaskVO> tasks = chainExecutorService.executeChain(request, tenantId, userId);
        return ResponseEntity.ok(ApiResponse.ok(tasks));
    }

    @Operation(summary = "获取任务详情")
    @SaCheckPermission("print:task:detail")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<Object>> getTask(@PathVariable Long id,
                                                       @RequestHeader(required = false) Long tenantId) {
        tenantId = currentTenantId();
        SysPrintTask task = taskMapper.selectById(id);
        if (task == null || !task.getTenantId().equals(tenantId)) {
            return ResponseEntity.ok(ApiResponse.ok(null));
        }
        return ResponseEntity.ok(ApiResponse.ok(task));
    }

    @Operation(summary = "任务列表查询")
    @SaCheckPermission("print:task:list")
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> listTasks(
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "20") Integer size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String documentType,
            @RequestParam(required = false) String pageCode,
            @RequestHeader(required = false) Long tenantId) {
        tenantId = currentTenantId();
        Page<SysPrintTask> pageObj = new Page<>(page, size);
        LambdaQueryWrapper<SysPrintTask> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTask::getTenantId, tenantId);
        if (StrUtil.isNotBlank(status)) {
            wrapper.eq(SysPrintTask::getStatus, status);
        }
        if (StrUtil.isNotBlank(documentType)) {
            wrapper.eq(SysPrintTask::getDocumentType, documentType);
        }
        if (StrUtil.isNotBlank(pageCode)) {
            wrapper.eq(SysPrintTask::getPageCode, pageCode);
        }
        wrapper.orderByDesc(SysPrintTask::getCreatedAt);

        Page<SysPrintTask> taskPage = taskMapper.selectPage(pageObj, wrapper);
        return ResponseEntity.ok(ApiResponse.ok(taskPage));
    }

    @Operation(summary = "取消任务")
    @SaCheckPermission("print:task:cancel")
    @PostMapping("/{id}/cancel")
    public ResponseEntity<ApiResponse<Object>> cancelTask(@PathVariable Long id) {
        chainExecutorService.cancelWaitingTask(id);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    @Operation(summary = "确认截图并继续打印")
    @SaCheckPermission("print:task:confirm")
    @PostMapping("/{id}/confirm-screenshot")
    public ResponseEntity<ApiResponse<Object>> confirmScreenshot(@PathVariable Long id) {
        chainExecutorService.confirmScreenshot(id);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    @Operation(summary = "获取任务队列（PRINTING 状态）")
    @SaCheckPermission("print:task:list")
    @GetMapping("/queue")
    public ResponseEntity<ApiResponse<Object>> getQueue(@RequestHeader(required = false) Long tenantId) {
        tenantId = currentTenantId();
        LambdaQueryWrapper<SysPrintTask> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTask::getTenantId, tenantId)
                .in(SysPrintTask::getStatus, "QUEUED", "PRINTING")
                .orderByAsc(SysPrintTask::getPriority)
                .orderByAsc(SysPrintTask::getCreatedAt);
        List<SysPrintTask> queue = taskMapper.selectList(wrapper);
        return ResponseEntity.ok(ApiResponse.ok(queue));
    }
}
