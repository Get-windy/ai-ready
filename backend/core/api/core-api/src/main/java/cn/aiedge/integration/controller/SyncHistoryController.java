package cn.aiedge.integration.controller;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.integration.mapper.SyncHistoryMapper;
import cn.aiedge.integration.model.SyncHistory;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 同步历史控制器
 *
 * <p><b>租户隔离</b>：同步历史含外部账号、单据量等经营信息，必须按会话租户过滤。
 * Mapper 是手写 SQL，不会被多租户插件改写，故租户条件在此显式传入。</p>
 */
@RestController
@RequestMapping("/api/v1/sync-history")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "同步历史", description = "查看同步执行记录")
public class SyncHistoryController {

    private final SyncHistoryMapper historyMapper;

    @SaCheckPermission("system:dataimport:list")
    @GetMapping
    @Operation(summary = "查询本租户最近的同步历史（所有配置）")
    public ResponseEntity<ApiResponse<List<SyncHistory>>> listRecent() {
        return ResponseEntity.ok(ApiResponse.success(historyMapper.selectRecent(currentTenantId())));
    }

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/config/{configId}")
    @Operation(summary = "查询指定配置的同步历史")
    public ResponseEntity<ApiResponse<List<SyncHistory>>> listByConfig(@PathVariable Long configId) {
        return ResponseEntity.ok(ApiResponse.success(
                historyMapper.selectByConfigId(currentTenantId(), configId)));
    }

    /** 当前会话租户；取不到时返回 -1（不匹配任何行，宁可空列表也不跨租户泄漏） */
    private Long currentTenantId() {
        try {
            Object tenantId = StpUtil.getSession().get("tenantId");
            if (tenantId instanceof Number) {
                return ((Number) tenantId).longValue();
            }
        } catch (Exception ignored) {
            // 未登录由 @SaCheckLogin 拦截
        }
        return -1L;
    }
}
