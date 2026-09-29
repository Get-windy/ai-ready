package cn.aiedge.integration.controller;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.integration.model.SyncFieldMapping;
import cn.aiedge.integration.service.SyncFieldMappingService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import cn.aiedge.common.exception.BusinessException;

/**
 * 同步字段映射控制器
 *
 * 管理外部系统与本地系统的字段对应关系。
 * 每个同步配置可以按单据类型（601=客户、604=供应商、504=商品、801=库存）配置独立的映射规则。
 */
@RestController
@RequestMapping("/api/v1/sync-config")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "同步字段映射", description = "配置外部系统字段与本地字段的映射规则")
public class SyncFieldMappingController {

    private final SyncFieldMappingService fieldMappingService;

    // ==================== 查询 ====================

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/{configId}/field-mappings")
    @Operation(summary = "查询指定配置的所有字段映射")
    public ResponseEntity<ApiResponse<List<SyncFieldMapping>>> listFieldMappings(
            @PathVariable Long configId,
            @RequestParam(required = false) String billType) {
        List<SyncFieldMapping> mappings;
        if (billType != null && !billType.isEmpty()) {
            mappings = fieldMappingService.listByConfigAndBillType(configId, billType);
        } else {
            mappings = fieldMappingService.listByConfigId(configId);
        }
        return ResponseEntity.ok(ApiResponse.success(mappings));
    }

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/{configId}/field-mappings/{billType}")
    @Operation(summary = "按单据类型查询字段映射")
    public ResponseEntity<ApiResponse<List<SyncFieldMapping>>> getMappingsByBillType(
            @PathVariable Long configId,
            @PathVariable String billType) {
        return ResponseEntity.ok(ApiResponse.success(fieldMappingService.listByConfigAndBillType(configId, billType)));
    }

    // ==================== 增删改 ====================

    /**
     * 通用映射（平台级）的写保护。
     *
     * <p>口径（用户 2026-09-29）：「系统出的整个平台通用的字段映射关系租户只能查看，不能编辑，
     * 编辑要有平台系统级权限，这样用户发现问题只能报给平台处理。」理由是
     * **一个租户改坏通用映射，会让所有租户的导入一起出错**。</p>
     *
     * <p>判定：`sourceConfigId == 0`（= 通用那份，见 `load_db_mappings`）且
     * `profile` 为空/`default` 的记录属于平台级，只有持有平台权限码
     * `system:dataimport:manage` 的账号（平台超管）能改。</p>
     *
     * <p>租户要定制怎么办：**复制一份新方案**（换个 profile 名），改自己那份——
     * 同步配置里选那个方案即可，平台通用那份始终不受影响。</p>
     */
    private void assertCanWriteGeneral(Long configId, String profile) {
        boolean isGeneral = (configId != null && configId == 0L)
                || profile == null || profile.isBlank() || "default".equals(profile);
        if (!isGeneral) {
            return;
        }
        // ⚠️ 门槛必须按**角色**判，不能按权限码：租户超管天然持有
        // `system:dataimport:manage`（system:* 是平台码族），拿它当门槛等于没拦 ——
        // 2026-09-29 实测：用租户账号改通用映射，请求照样 200。
        // 平台超管的角色码见 SuperAdminConfig：SUPER_ADMIN / admin / super_admin。
        java.util.List<String> roles = StpUtil.getRoleList();
        boolean isPlatformAdmin = roles != null && roles.stream().anyMatch(
                r -> "SUPER_ADMIN".equalsIgnoreCase(r)
                        || "admin".equalsIgnoreCase(r)
                        || "super_admin".equalsIgnoreCase(r));
        if (!isPlatformAdmin) {
            throw new BusinessException(
                    "平台通用字段映射为只读（改动会影响所有租户的导入）。"
                            + "如需定制，请「复制为新方案」后在「同步配置」里选用；"
                            + "或把问题反馈给平台管理员修改。");
        }
    }

    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/{configId}/field-mappings")
    @Operation(summary = "创建字段映射")
    public ResponseEntity<ApiResponse<SyncFieldMapping>> createFieldMapping(
            @PathVariable Long configId,
            @RequestBody SyncFieldMapping mapping) {
        assertCanWriteGeneral(configId, mapping.getProfile());
        mapping.setSourceConfigId(configId);
        return ResponseEntity.ok(ApiResponse.success(fieldMappingService.create(mapping)));
    }

    @SaCheckPermission("system:dataimport:update")
    @PutMapping("/{configId}/field-mappings/{id}")
    @Operation(summary = "更新字段映射")
    public ResponseEntity<ApiResponse<SyncFieldMapping>> updateFieldMapping(
            @PathVariable Long configId,
            @PathVariable Long id,
            @RequestBody SyncFieldMapping mapping) {
        // 改的若是一条通用记录，同样受平台权限保护（前端已禁用入口，这里兜底）
        SyncFieldMapping current = fieldMappingService.getById(id);
        if (current != null) {
            assertCanWriteGeneral(current.getSourceConfigId(), current.getProfile());
        }
        assertCanWriteGeneral(configId, mapping.getProfile());
        return ResponseEntity.ok(ApiResponse.success(fieldMappingService.update(id, mapping)));
    }

    @SaCheckPermission("system:dataimport:delete")
    @DeleteMapping("/{configId}/field-mappings/{id}")
    @Operation(summary = "删除字段映射")
    public ResponseEntity<ApiResponse<Map<String, Object>>> deleteFieldMapping(
            @PathVariable Long configId,
            @PathVariable Long id) {
        SyncFieldMapping current = fieldMappingService.getById(id);
        if (current != null) {
            assertCanWriteGeneral(current.getSourceConfigId(), current.getProfile());
        }
        boolean deleted = fieldMappingService.delete(id);
        return ResponseEntity.ok(ApiResponse.success(Map.of("success", deleted)));
    }

    /**
     * 批量保存：前端传入完整的映射列表，服务端先清空再插入
     * 适用于"一次性保存整个单据类型的映射"场景
     */
    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/{configId}/field-mappings/batch")
    @Operation(summary = "批量保存字段映射（先清空再写入）")
    public ResponseEntity<ApiResponse<List<SyncFieldMapping>>> batchSaveFieldMappings(
            @PathVariable Long configId,
            @RequestBody List<SyncFieldMapping> mappings) {
        // 同样的写保护：批量保存若落在**通用方案**上，需平台级权限。
        // 前端「复制为新方案」走的就是这个接口（configId=0 + 新 profile）——
        // 因为 profile 不是 default，不会被拦；而直接改 default 会被拒。
        if (mappings != null && !mappings.isEmpty()) {
            String profile = mappings.get(0).getProfile();
            assertCanWriteGeneral(configId, profile);
        }
        return ResponseEntity.ok(ApiResponse.success(fieldMappingService.batchSave(configId, mappings)));
    }

    // ==================== 模板初始化 ====================

    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/{configId}/field-mappings/init-template")
    @Operation(summary = "从预置模板初始化字段映射")
    public ResponseEntity<ApiResponse<List<SyncFieldMapping>>> initFromTemplate(
            @PathVariable Long configId,
            @RequestParam String billType) {
        return ResponseEntity.ok(ApiResponse.success(fieldMappingService.initFromTemplate(configId, billType)));
    }
}
