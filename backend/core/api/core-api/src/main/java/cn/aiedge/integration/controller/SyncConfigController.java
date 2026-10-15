package cn.aiedge.integration.controller;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.integration.model.SyncDataSourceConfig;
import cn.aiedge.integration.service.SyncConfigService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 同步数据源配置控制器
 *
 * 租户管理员通过此接口管理外部系统绑定和同步设置。
 *
 * <p><b>鉴权（2026-09-21 补，E-02 批次 5 —— 本类归"没接线"而非"残留"）：</b>
 * 本类原先只有类级 {@code @SaCheckLogin}，九个端点对任何登录用户开放；
 * 而库里 {@code system:dataimport:*} 六个动作码**早就造好了却没挂上去** ——
 * 且 {@code sys_permission.api_path} 填的正是 {@code /api/v1/sync-config}
 * （{@code V11.450.0} 回填时从本控制器取的），即"码在等接口"。
 * 现在两侧对齐，前端 {@code views/system/data-import/index.vue} 调的就是这些端点。</p>
 */
@RestController
@RequestMapping("/api/v1/sync-config")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "数据导入配置", description = "租户绑定外部系统、设置同步参数")
public class SyncConfigController {

    private final SyncConfigService syncConfigService;

    // ==================== 获取来源系统列表（下拉选择） ====================

    @GetMapping("/sources")
    @Operation(summary = "获取支持的导入系统列表（下拉选择用，含单据类型与业务域分组）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getSupportedSources() {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.getSupportedSources()));
    }

    // ==================== CRUD ====================

    @PostMapping
    @Operation(summary = "创建同步数据源配置")
    @SaCheckPermission("system:dataimport:create")
    public ResponseEntity<ApiResponse<SyncDataSourceConfig>> createConfig(@RequestBody SyncDataSourceConfig config) {
        SyncDataSourceConfig saved = syncConfigService.createConfig(config);
        // 与 list/detail 同口径：**明文口令不回给前端**（2026-10-03 统一）。此前 list/detail 已 mask，
        // 只有 create/update 的回显是原样实体 —— 虽然回的是调用方刚提交的值，但口令一旦进了响应体，
        // 就会出现在浏览器缓存/前端日志/抓包里，没有理由留着。
        return ResponseEntity.ok(ApiResponse.success(maskPassword(saved)));
    }

    @PutMapping("/{id}")
    @Operation(summary = "更新同步数据源配置")
    @SaCheckPermission("system:dataimport:update")
    public ResponseEntity<ApiResponse<SyncDataSourceConfig>> updateConfig(
            @PathVariable Long id,
            @RequestBody SyncDataSourceConfig config) {
        SyncDataSourceConfig updated = syncConfigService.updateConfig(id, config);
        // 同上：口令不回显
        return ResponseEntity.ok(ApiResponse.success(maskPassword(updated)));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除同步数据源配置")
    @SaCheckPermission("system:dataimport:delete")
    public ResponseEntity<ApiResponse<Map<String, Object>>> deleteConfig(@PathVariable Long id) {
        boolean deleted = syncConfigService.deleteConfig(id);
        return ResponseEntity.ok(ApiResponse.success(Map.of("success", deleted)));
    }

    @GetMapping("/{id}")
    @Operation(summary = "获取同步数据源配置详情")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<SyncDataSourceConfig>> getConfig(@PathVariable Long id) {
        SyncDataSourceConfig config = syncConfigService.getConfig(id);
        if (config == null) {
            return ResponseEntity.ok(ApiResponse.success((SyncDataSourceConfig) null));
        }
        return ResponseEntity.ok(ApiResponse.success(maskPassword(config)));
    }

    @GetMapping
    @Operation(summary = "获取当前租户的所有同步配置")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<List<SyncDataSourceConfig>>> listConfigs() {
        List<SyncDataSourceConfig> list = syncConfigService.listConfigs();
        if (list != null) {
            list.forEach(this::maskPassword);
        }
        return ResponseEntity.ok(ApiResponse.success(list));
    }

    /**
     * 读接口**一律脱敏**：绝不把同步平台的登录密码发到前端。
     *
     * <p>2026-09-29 之前这里是直接返回实体的，`GET /v1/sync-config` 的响应里能看到
     * 明文密码 —— 任何拿到该响应的人（浏览器 devtools、日志、抓包）都能读到，
     * 是明确的凭据外泄。改为：密码置 null + 用 `hasPassword` 告诉前端"有没有配"，
     * 前端据此在密码框里显示占位掩码；编辑时留空即"不修改密码"。</p>
     */
    private SyncDataSourceConfig maskPassword(SyncDataSourceConfig config) {
        if (config == null) {
            return null;
        }
        config.setHasPassword(config.getSourcePassword() != null && !config.getSourcePassword().isBlank());
        config.setSourcePassword(null);
        return config;
    }

    @PostMapping("/{id}/clear-credentials")
    @Operation(summary = "清除该配置的同步账号与口令（配置与同步历史保留）")
    @SaCheckPermission("system:dataimport:update")
    public ResponseEntity<ApiResponse<Map<String, Object>>> clearCredentials(@PathVariable Long id) {
        boolean success = syncConfigService.clearCredentials(id);
        return ResponseEntity.ok(ApiResponse.success(Map.of("success", success)));
    }

    @PostMapping("/{id}/toggle")
    @Operation(summary = "启用/禁用同步配置")
    @SaCheckPermission("system:dataimport:update")
    public ResponseEntity<ApiResponse<Map<String, Object>>> toggleConfig(
            @PathVariable Long id,
            @RequestParam boolean enabled) {
        boolean success = syncConfigService.toggleStatus(id, enabled);
        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "success", success,
                "status", enabled ? "enabled" : "disabled"
        )));
    }

    // ==================== 操作 ====================

    @PostMapping("/{id}/test")
    @Operation(summary = "测试与外部系统的连接")
    @SaCheckPermission("system:dataimport:test")
    public ResponseEntity<ApiResponse<Map<String, Object>>> testConnection(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.testConnection(id)));
    }

    @PostMapping("/{id}/sync")
    @Operation(summary = "手动触发同步")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> triggerSync(
            @PathVariable Long id,
            @RequestParam(defaultValue = "incremental") String syncType) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.triggerSync(id, syncType)));
    }

    /**
     * 回滚清空：删除**外链同步导入的业务数据**（2026-10-03 用户要求「给平台用户外链同步加回滚清空按钮，
     * 方便平台开发过程中回滚测试脏数据」）。
     *
     * <p><b>为什么权限码用 {@code datasource:cleanup:execute}</b>：那是本仓既有的"数据清理执行"码，
     * 归 {@code system} 模块 ⇒ 只有平台角色持有。这里刻意**不复用** {@code system:dataimport:*} ——
     * 那些码已随 V11.606.0 划给可自助开通的 {@code sync} 模块，租户拿到模块后就会持有，
     * 而"清空同步数据"是平台开发工具，不能让租户拿到。</p>
     *
     * <p>两段式：默认 {@code {"dry_run": true}} 只返回"每表将删多少行"；确认后带
     * {@code {"dry_run": false, "confirm": "PURGE"}} 才真正删除。表名由引擎的映射常量决定。</p>
     */
    @PostMapping("/purge")
    @Operation(summary = "回滚清空同步导入的业务数据（平台专用，两段式）")
    @SaCheckPermission("datasource:cleanup:execute")
    public ResponseEntity<ApiResponse<Map<String, Object>>> purge(
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.purgeSyncData(body)));
    }
}
