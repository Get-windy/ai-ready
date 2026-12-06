package cn.aiedge.integration.mapping.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.integration.mapping.dto.MappingDtos;
import cn.aiedge.integration.mapping.service.SyncMappingV2Service;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 外链同步字段映射 <b>v2</b> 控制器（{@code /api/v1/sync-mapping}）。
 *
 * <p>与旧接口 {@code /api/v1/sync-config/{configId}/field-mappings} 并存：
 * 旧接口行为不变（{@code SyncFieldMappingController}），本控制器只提供「方案 / 草稿 / 发布 /
 * 版本回滚 / 值字典 / 源字段目录 / 影响分析」。</p>
 *
 * <p><b>鉴权</b>：统一用 {@code system:dataimport:*} 码族（与「设置 → 外链同步」页同源）。
 * 平台通用方案的写保护在 Service 里按<b>角色</b>判定（不是按权限码）——
 * 租户超管天然持有 {@code system:dataimport:*}，用它当门槛等于没拦。</p>
 */
@RestController
@RequestMapping("/api/v1/sync-mapping")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "外链同步字段映射 v2", description = "映射方案 / 草稿发布 / 版本回滚 / 值字典 / 字段目录")
public class SyncMappingV2Controller {

    private final SyncMappingV2Service mappingService;

    // ══════════════════════════ 方案 ══════════════════════════

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/profiles")
    @Operation(summary = "映射方案列表（本租户 + 平台通用）")
    public Result<List<MappingDtos.ProfileVO>> listProfiles(
            @RequestParam(required = false) String sourceType) {
        return Result.ok(mappingService.listProfiles(sourceType));
    }

    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/profiles")
    @Operation(summary = "新建映射方案（可从一个方案复制已发布映射作为草稿）")
    public Result<MappingDtos.ProfileVO> createProfile(@RequestBody MappingDtos.ProfileCreateRequest request) {
        return Result.ok(mappingService.createProfile(request));
    }

    @SaCheckPermission("system:dataimport:update")
    @PostMapping("/profiles/{id}/draft")
    @Operation(summary = "确保草稿存在（无草稿则从已发布行复制）")
    public Result<MappingDtos.ProfileVO> ensureDraft(@PathVariable Long id) {
        return Result.ok(mappingService.ensureDraft(id));
    }

    @SaCheckPermission("system:dataimport:update")
    @PostMapping("/profiles/{id}/publish")
    @Operation(summary = "发布草稿（校验无 ERROR → 生成新版本 → 写快照）")
    public Result<MappingDtos.ProfileVO> publish(@PathVariable Long id,
                                                 @RequestParam(required = false) String remark) {
        return Result.ok(mappingService.publish(id, remark));
    }

    @SaCheckPermission("system:dataimport:update")
    @PostMapping("/profiles/{id}/rollback")
    @Operation(summary = "回滚到指定版本（按快照重建草稿并发布为新版本）")
    public Result<MappingDtos.ProfileVO> rollback(@PathVariable Long id,
                                                  @RequestParam Integer version) {
        return Result.ok(mappingService.rollback(id, version));
    }

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/profiles/{id}/revisions")
    @Operation(summary = "方案版本记录")
    public Result<List<MappingDtos.RevisionVO>> listRevisions(@PathVariable Long id) {
        return Result.ok(mappingService.listRevisions(id));
    }

    /**
     * 方案发布/回滚审计（新→旧，分页）。
     *
     * <p>回答「这个方案是谁在什么时候发布/回滚的、发了多少行、涉及哪些单据类型」——
     * 版本记录（{@code /revisions}）只给内容快照，不给动作与操作人。审计只读，
     * 写入在发布流程里（{@code SyncMappingV2ServiceImpl#doPublish}）。</p>
     *
     * <p>返回 {@code records/total/current/size/pages}；{@code id} / {@code profileId} /
     * {@code tenantId} / {@code actorId} 均为字符串（雪花号，见 Controller 里的说明）。</p>
     */
    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/profiles/{id}/audit")
    @Operation(summary = "方案发布/回滚审计记录（分页）")
    public Result<Map<String, Object>> listAudits(
            @PathVariable Long id,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        return Result.ok(mappingService.listAudits(id, pageNum, pageSize));
    }

    // ══════════════════════════ 映射行 ══════════════════════════

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/profiles/{id}/mappings")
    @Operation(summary = "查询映射行（缺省返回已发布行）")
    public Result<List<MappingDtos.MappingRowVO>> listMappings(
            @PathVariable Long id,
            @RequestParam(required = false) String billType,
            @RequestParam(required = false) String mappingStatus) {
        return Result.ok(mappingService.listMappings(id, billType, mappingStatus));
    }

    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/profiles/{id}/mappings/batch")
    @Operation(summary = "批量保存草稿（按方案 + 单据类型 + 草稿 全量替换）")
    public Result<List<MappingDtos.MappingRowVO>> batchSave(
            @PathVariable Long id,
            @RequestBody MappingDtos.MappingBatchRequest request) {
        return Result.ok(mappingService.batchSave(id, request));
    }

    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/profiles/{id}/mappings/init-template")
    @Operation(summary = "按预置模板初始化草稿")
    public Result<List<MappingDtos.MappingRowVO>> initTemplate(
            @PathVariable Long id,
            @RequestParam String billType) {
        return Result.ok(mappingService.initTemplate(id, billType));
    }

    @SaCheckPermission("system:dataimport:list")
    @PostMapping("/profiles/{id}/mappings/validate")
    @Operation(summary = "校验映射（ERROR 会阻止发布）")
    public Result<List<MappingDtos.MappingIssue>> validate(
            @PathVariable Long id,
            @RequestParam(required = false) String billType) {
        return Result.ok(mappingService.validate(id, billType));
    }

    @SaCheckPermission("system:dataimport:list")
    @PostMapping("/profiles/{id}/mappings/preview")
    @Operation(summary = "用样例数据预览映射结果")
    public Result<MappingDtos.PreviewResult> preview(
            @PathVariable Long id,
            @RequestBody MappingDtos.PreviewRequest request) {
        return Result.ok(mappingService.preview(id, request));
    }

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/profiles/{id}/mappings/export")
    @Operation(summary = "导出映射（方案 + 单据类型 + 行）")
    public Result<MappingDtos.MappingExport> export(
            @PathVariable Long id,
            @RequestParam(required = false) String billType) {
        return Result.ok(mappingService.export(id, billType));
    }

    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/profiles/{id}/mappings/import")
    @Operation(summary = "导入映射（写草稿）")
    public Result<List<MappingDtos.MappingRowVO>> importRows(
            @PathVariable Long id,
            @RequestBody MappingDtos.MappingBatchRequest request) {
        return Result.ok(mappingService.importRows(id, request));
    }

    // ══════════════════════════ 值字典 ══════════════════════════

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/value-maps")
    @Operation(summary = "值字典列表（本租户 + 平台通用）")
    public Result<List<MappingDtos.ValueMapVO>> listValueMaps(
            @RequestParam(required = false) String sourceType) {
        return Result.ok(mappingService.listValueMaps(sourceType));
    }

    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/value-maps")
    @Operation(summary = "新建值字典")
    public Result<MappingDtos.ValueMapVO> createValueMap(@RequestBody MappingDtos.ValueMapRequest request) {
        return Result.ok(mappingService.createValueMap(request));
    }

    @SaCheckPermission("system:dataimport:update")
    @PutMapping("/value-maps/{id}")
    @Operation(summary = "更新值字典（平台通用字典对租户只读）")
    public Result<MappingDtos.ValueMapVO> updateValueMap(@PathVariable Long id,
                                                         @RequestBody MappingDtos.ValueMapRequest request) {
        return Result.ok(mappingService.updateValueMap(id, request));
    }

    @SaCheckPermission("system:dataimport:delete")
    @DeleteMapping("/value-maps/{id}")
    @Operation(summary = "删除值字典（平台通用字典对租户只读）")
    public Result<Map<String, Object>> deleteValueMap(@PathVariable Long id) {
        mappingService.deleteValueMap(id);
        return Result.ok(Map.of("success", true));
    }

    // ══════════════════════════ 源字段目录 ══════════════════════════

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/schema-fields")
    @Operation(summary = "源字段目录（字段选择器用）")
    public Result<List<MappingDtos.SchemaFieldVO>> listSchemaFields(
            @RequestParam(required = false) String sourceType,
            @RequestParam(required = false) String billType) {
        return Result.ok(mappingService.listSchemaFields(sourceType, billType));
    }

    @SaCheckPermission("system:dataimport:create")
    @PostMapping("/schema-fields/refresh")
    @Operation(summary = "刷新源字段目录（整体替换该 sourceType + billType 的清单）")
    public Result<Map<String, Object>> refreshSchemaFields(
            @RequestBody MappingDtos.SchemaRefreshRequest request) {
        int count = mappingService.refreshSchemaFields(request);
        return Result.ok(Map.of("count", count));
    }

    // ══════════════════════════ 影响分析 ══════════════════════════

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/impact")
    @Operation(summary = "目标字段影响面（哪些方案/单据类型在用它）")
    public Result<MappingDtos.ImpactVO> impact(
            @RequestParam(required = false) String sourceType,
            @RequestParam String targetField) {
        return Result.ok(mappingService.impact(sourceType, targetField));
    }

    @SaCheckPermission("system:dataimport:list")
    @GetMapping("/profiles/{profileId}/impact")
    @Operation(summary = "发布影响估算（该方案覆盖到本租户多少存量单据）")
    public Result<MappingDtos.ProfileImpactVO> profileImpact(
            @PathVariable Long profileId,
            @RequestParam(required = false) String billType) {
        return Result.ok(mappingService.profileImpact(profileId, billType));
    }
}
