package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateCopyRequest;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateCreateRequest;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateVO;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
import cn.aiedge.erp.printing.service.PrintTemplateVersionService;
import cn.aiedge.erp.printing.support.PrintTemplateScene;
import cn.aiedge.erp.printing.support.PrintTenantSupport;
import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@Tag(name = "V2-打印模板管理", description = "可视化设计器存储的模板管理，含 template_json 结构")
@RestController
@RequestMapping("/api/v2/print/templates")
@RequiredArgsConstructor
public class PrintTemplateV2Controller {

    private final SysPrintTemplateMapper templateMapper;
    private final ObjectMapper objectMapper;
    private final PrintTemplateVersionService versionService;

    /**
     * 从请求头 / 当前租户上下文获取 tenantId。
     * 走 PrintTenantSupport：平台超管切换（act-as）后与业务查询同口径。
     */
    private Long resolveTenantId(Long headerTenantId) {
        return PrintTenantSupport.currentTenantId(headerTenantId);
    }

    /**
     * 从 Sa-Token 会话获取 userId
     */
    private Long resolveUserId(Long headerUserId) {
        if (headerUserId != null) {
            return headerUserId;
        }
        try {
            return StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return 0L;
        }
    }

    @Operation(summary = "创建模板")
    @SaCheckPermission("print:template:create")
    @PostMapping
    @Transactional(rollbackFor = Exception.class)
    public ResponseEntity<ApiResponse<Object>> create(
            @Valid @RequestBody PrintTemplateCreateRequest request,
            @RequestHeader(required = false) Long tenantId,
            @RequestHeader(required = false) Long userId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        Long resolvedUserId = resolveUserId(userId);
        String scene = PrintTemplateScene.normalizeScene(request.getScene());
        String mode = StrUtil.isBlank(request.getTemplateMode())
                ? PrintTemplateScene.defaultModeFor(scene)
                : PrintTemplateScene.normalizeMode(request.getTemplateMode());
        String invalid = validateSceneAndMode(scene, mode);
        if (invalid != null) {
            return ResponseEntity.badRequest().body(ApiResponse.fail(invalid));
        }
        // 校验重名（场景内唯一，不同场景允许同名）
        LambdaQueryWrapper<SysPrintTemplate> nameCheck = new LambdaQueryWrapper<>();
        nameCheck.eq(SysPrintTemplate::getTenantId, resolvedTenantId)
                .eq(SysPrintTemplate::getPageCode, request.getPageCode())
                .eq(SysPrintTemplate::getScene, scene)
                .eq(SysPrintTemplate::getTemplateName, request.getTemplateName());
        if (templateMapper.selectCount(nameCheck) > 0) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板名称已存在: " + request.getTemplateName()));
        }

        SysPrintTemplate entity = new SysPrintTemplate();
        entity.setTenantId(resolvedTenantId);
        entity.setPageCode(request.getPageCode());
        entity.setScene(scene);
        entity.setTemplateMode(mode);
        entity.setTemplateName(request.getTemplateName());
        entity.setTemplateJson(request.getTemplateJson() != null ? request.getTemplateJson() : "{}");
        entity.setPaperSize(request.getPaperSize() != null ? request.getPaperSize() : "A4");
        entity.setPaperWidth(request.getPaperWidth());
        entity.setPaperHeight(request.getPaperHeight());
        entity.setMarginTop(request.getMarginTop());
        entity.setMarginBottom(request.getMarginBottom());
        entity.setMarginLeft(request.getMarginLeft());
        entity.setMarginRight(request.getMarginRight());
        entity.setStatus("DRAFT");
        entity.setIsDefault(request.getIsDefault() != null ? request.getIsDefault() : false);
        entity.setVersion(1);
        entity.setCreatedBy(resolvedUserId);
        if (Boolean.TRUE.equals(entity.getIsDefault())) {
            clearSiblingDefaults(resolvedTenantId, entity.getPageCode(), scene, null);
        }
        templateMapper.insert(entity);

        return ResponseEntity.ok(ApiResponse.ok(toVO(entity)));
    }

    @Operation(summary = "更新模板")
    @SaCheckPermission("print:template:update")
    @PutMapping("/{id}")
    @Transactional(rollbackFor = Exception.class)
    public ResponseEntity<ApiResponse<Object>> update(
            @PathVariable Long id,
            @RequestBody PrintTemplateCreateRequest request,
            @RequestHeader(required = false) Long tenantId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        SysPrintTemplate entity = templateMapper.selectById(id);
        if (entity == null || !entity.getTenantId().equals(resolvedTenantId)) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板不存在"));
        }
        // ⚠️ 审计 14 模块 P1：原先 update 完全不看状态，「已发布」只是个显示标签 ——
        //    发布中的模板被改模板体/纸型/页边距后**立即用于下一次打印**，且改动不留痕
        //    （version 只自增，没有历史快照）。要改先「下线」：PUT /{id}/disable。
        if ("PUBLISHED".equals(entity.getStatus())) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板已发布，不能直接修改；请先下线"));
        }

        String scene = StrUtil.isBlank(request.getScene())
                ? PrintTemplateScene.normalizeScene(entity.getScene())
                : PrintTemplateScene.normalizeScene(request.getScene());
        String mode = StrUtil.isBlank(request.getTemplateMode())
                ? (StrUtil.isBlank(entity.getTemplateMode())
                    ? PrintTemplateScene.defaultModeFor(scene)
                    : PrintTemplateScene.normalizeMode(entity.getTemplateMode()))
                : PrintTemplateScene.normalizeMode(request.getTemplateMode());
        String invalid = validateSceneAndMode(scene, mode);
        if (invalid != null) {
            return ResponseEntity.badRequest().body(ApiResponse.fail(invalid));
        }

        // 校验重名（排除自身，场景内唯一）
        LambdaQueryWrapper<SysPrintTemplate> nameCheck = new LambdaQueryWrapper<>();
        nameCheck.eq(SysPrintTemplate::getTenantId, resolvedTenantId)
                .eq(SysPrintTemplate::getPageCode,
                        StrUtil.isNotBlank(request.getPageCode()) ? request.getPageCode() : entity.getPageCode())
                .eq(SysPrintTemplate::getScene, scene)
                .eq(SysPrintTemplate::getTemplateName,
                        StrUtil.isNotBlank(request.getTemplateName()) ? request.getTemplateName() : entity.getTemplateName())
                .ne(SysPrintTemplate::getTemplateId, id);
        if (templateMapper.selectCount(nameCheck) > 0) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板名称已存在: " + request.getTemplateName()));
        }

        if (StrUtil.isNotBlank(request.getPageCode())) entity.setPageCode(request.getPageCode());
        entity.setScene(scene);
        entity.setTemplateMode(mode);
        if (StrUtil.isNotBlank(request.getTemplateName())) entity.setTemplateName(request.getTemplateName());
        if (request.getTemplateJson() != null) entity.setTemplateJson(request.getTemplateJson());
        if (request.getPaperSize() != null) entity.setPaperSize(request.getPaperSize());
        entity.setPaperWidth(request.getPaperWidth());
        entity.setPaperHeight(request.getPaperHeight());
        entity.setMarginTop(request.getMarginTop());
        entity.setMarginBottom(request.getMarginBottom());
        entity.setMarginLeft(request.getMarginLeft());
        entity.setMarginRight(request.getMarginRight());
        // 「默认模板」是场景内互斥的：设为默认时先清掉同场景其他模板的默认标记
        if (request.getIsDefault() != null) {
            entity.setIsDefault(request.getIsDefault());
            if (Boolean.TRUE.equals(request.getIsDefault())) {
                clearSiblingDefaults(resolvedTenantId, entity.getPageCode(), scene, id);
            }
        }
        entity.setVersion(entity.getVersion() + 1);
        templateMapper.updateById(entity);
        versionService.snapshot(entity);

        return ResponseEntity.ok(ApiResponse.ok(toVO(templateMapper.selectById(id))));
    }

    @Operation(summary = "获取模板详情")
    @SaCheckPermission("print:template:detail")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<Object>> get(@PathVariable Long id, @RequestHeader(required = false) Long tenantId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        SysPrintTemplate entity = templateMapper.selectById(id);
        if (entity == null || !entity.getTenantId().equals(resolvedTenantId)) {
            return ResponseEntity.ok(ApiResponse.ok(null));
        }
        return ResponseEntity.ok(ApiResponse.ok(toVO(entity)));
    }

    @Operation(summary = "模板列表")
    @SaCheckPermission("print:template:list")
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> list(
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "20") Integer size,
            @RequestParam(required = false) String pageCode,
            @RequestParam(required = false) String scene,
            @RequestParam(required = false) String templateMode,
            @RequestParam(required = false) String status,
            @RequestHeader(required = false) Long tenantId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        Page<SysPrintTemplate> pageObj = new Page<>(page, size);
        LambdaQueryWrapper<SysPrintTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplate::getTenantId, resolvedTenantId);
        if (StrUtil.isNotBlank(pageCode)) {
            wrapper.eq(SysPrintTemplate::getPageCode, pageCode);
        }
        if (StrUtil.isNotBlank(scene)) {
            wrapper.eq(SysPrintTemplate::getScene, PrintTemplateScene.normalizeScene(scene));
        }
        if (StrUtil.isNotBlank(templateMode)) {
            wrapper.eq(SysPrintTemplate::getTemplateMode, PrintTemplateScene.normalizeMode(templateMode));
        }
        if (StrUtil.isNotBlank(status)) {
            wrapper.eq(SysPrintTemplate::getStatus, status);
        }
        wrapper.orderByDesc(SysPrintTemplate::getCreatedAt);

        Page<SysPrintTemplate> resultPage = templateMapper.selectPage(pageObj, wrapper);
        return ResponseEntity.ok(ApiResponse.ok(resultPage));
    }

    @Operation(summary = "删除模板")
    @SaCheckPermission("print:template:delete")
    @DeleteMapping("/{id}")
    @Transactional(rollbackFor = Exception.class)
    public ResponseEntity<ApiResponse<Object>> delete(@PathVariable Long id, @RequestHeader(required = false) Long tenantId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        SysPrintTemplate entity = templateMapper.selectById(id);
        if (entity == null || !entity.getTenantId().equals(resolvedTenantId)) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板不存在"));
        }
        // 发布中的模板不能删：它正在被打印链路引用（打印任务按 pageCode 找已发布模板），
        // 删掉会变成死引用（打印时找不到模板）。要删先下线。
        if ("PUBLISHED".equals(entity.getStatus())) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板已发布，不能删除；请先下线"));
        }
        templateMapper.deleteById(id);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    @Operation(summary = "发布模板")
    @SaCheckPermission("print:template:publish")
    @PutMapping("/{id}/publish")
    @Transactional(rollbackFor = Exception.class)
    public ResponseEntity<ApiResponse<Object>> publish(@PathVariable Long id, @RequestHeader(required = false) Long tenantId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        SysPrintTemplate entity = templateMapper.selectById(id);
        if (entity == null || !entity.getTenantId().equals(resolvedTenantId)) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板不存在"));
        }
        entity.setStatus("PUBLISHED");
        templateMapper.updateById(entity);
        versionService.snapshot(entity);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    /**
     * 下线模板（PUBLISHED → DRAFT）。
     *
     * <p>补这个端点的原因（审计 14 模块 P1）：模板虽然有 DRAFT/PUBLISHED 两态，但原先
     * **只有"发布"没有"下线"** ⇒ 一旦发布就再也改不了、也删不掉，形成单向门。
     * 有了它，正确流程才是闭环的：下线 → 修改 → 再发布。</p>
     *
     * <p>不删任何数据、不影响历史打印任务（打印任务落的是快照），只是让该模板不再被新打印选中。</p>
     */
    @Operation(summary = "下线模板")
    @SaCheckPermission("print:template:publish")
    @PutMapping("/{id}/disable")
    @Transactional(rollbackFor = Exception.class)
    public ResponseEntity<ApiResponse<Object>> disable(@PathVariable Long id, @RequestHeader(required = false) Long tenantId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        SysPrintTemplate entity = templateMapper.selectById(id);
        if (entity == null || !entity.getTenantId().equals(resolvedTenantId)) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板不存在"));
        }
        if (!"PUBLISHED".equals(entity.getStatus())) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("只有已发布的模板可以下线，当前状态: " + entity.getStatus()));
        }
        entity.setStatus("DRAFT");
        templateMapper.updateById(entity);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    @Operation(summary = "复制模板")
    @SaCheckPermission("print:template:copy")
    @PostMapping("/{id}/copy")
    @Transactional(rollbackFor = Exception.class)
    public ResponseEntity<ApiResponse<Object>> copy(
            @PathVariable Long id,
            @Valid @RequestBody PrintTemplateCopyRequest request,
            @RequestHeader(required = false) Long tenantId,
            @RequestHeader(required = false) Long userId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        Long resolvedUserId = resolveUserId(userId);
        SysPrintTemplate source = templateMapper.selectById(id);
        if (source == null || !source.getTenantId().equals(resolvedTenantId)) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板不存在"));
        }

        String newName = request.getNewName();
        // 复用 create 的命名唯一口径：同一 (租户, 单据, 场景) 内重名会撞唯一索引，
        // 在插入前给出可读错误，而不是让用户看到 500。
        LambdaQueryWrapper<SysPrintTemplate> nameCheck = new LambdaQueryWrapper<>();
        nameCheck.eq(SysPrintTemplate::getTenantId, resolvedTenantId)
                .eq(SysPrintTemplate::getPageCode, source.getPageCode())
                .eq(SysPrintTemplate::getScene, source.getScene())
                .eq(SysPrintTemplate::getTemplateName, newName);
        if (templateMapper.selectCount(nameCheck) > 0) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板名称已存在: " + newName));
        }

        SysPrintTemplate copy = new SysPrintTemplate();
        copy.setTenantId(resolvedTenantId);
        copy.setPageCode(source.getPageCode());
        copy.setScene(PrintTemplateScene.normalizeScene(source.getScene()));
        copy.setTemplateMode(StrUtil.isBlank(source.getTemplateMode())
                ? PrintTemplateScene.defaultModeFor(source.getScene())
                : PrintTemplateScene.normalizeMode(source.getTemplateMode()));
        copy.setTemplateName(newName);
        copy.setTemplateJson(source.getTemplateJson());
        copy.setPaperSize(source.getPaperSize());
        copy.setPaperWidth(source.getPaperWidth());
        copy.setPaperHeight(source.getPaperHeight());
        copy.setMarginTop(source.getMarginTop());
        copy.setMarginBottom(source.getMarginBottom());
        copy.setMarginLeft(source.getMarginLeft());
        copy.setMarginRight(source.getMarginRight());
        copy.setStatus("DRAFT");
        copy.setVersion(1);
        copy.setCreatedBy(resolvedUserId);
        templateMapper.insert(copy);

        return ResponseEntity.ok(ApiResponse.ok(toVO(copy)));
    }

    /**
     * 校验场景与模式取值。
     *
     * <p>为什么在 controller 里做而不是数据库约束兜底：约束报错是 500 级别的
     * DataIntegrityViolation，用户只看到「操作失败」；这里返回可读的 400，
     * 且能在写库前就拦住「标签场景配 PAGE 模式」这类语义错误。</p>
     *
     * @return null 表示合法；否则为可读错误信息
     */
    private String validateSceneAndMode(String scene, String mode) {
        if (!PrintTemplateScene.ALL.contains(scene)) {
            return "不支持的打印场景: " + scene + "，可选值: " + PrintTemplateScene.ALL;
        }
        if (!PrintTemplateScene.ALL_MODES.contains(mode)) {
            return "不支持的模板模式: " + mode + "，可选值: " + PrintTemplateScene.ALL_MODES;
        }
        // DOC 只能是 PAGE；标签场景只能是 LABEL。允许反向组合会产出「引擎不认」的模板。
        if (PrintTemplateScene.DOC.equals(scene) && !PrintTemplateScene.MODE_PAGE.equals(mode)) {
            return "单据场景（DOC）只能使用 PAGE 模式";
        }
        if (PrintTemplateScene.LABEL_SCENES.contains(scene) && !PrintTemplateScene.MODE_LABEL.equals(mode)) {
            return "标签场景（" + scene + "）只能使用 LABEL 模式";
        }
        return null;
    }

    /**
     * 清掉同租户 + 同页面 + 同场景下其他模板的「默认」标记。
     *
     * @param excludeId 要保留默认标记的模板 id（创建时传 null）
     */
    private void clearSiblingDefaults(Long tenantId, String pageCode, String scene, Long excludeId) {
        LambdaQueryWrapper<SysPrintTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplate::getTenantId, tenantId)
                .eq(SysPrintTemplate::getPageCode, pageCode)
                .eq(SysPrintTemplate::getScene, scene)
                .eq(SysPrintTemplate::getIsDefault, true);
        if (excludeId != null) {
            wrapper.ne(SysPrintTemplate::getTemplateId, excludeId);
        }
        SysPrintTemplate patch = new SysPrintTemplate();
        patch.setIsDefault(false);
        templateMapper.update(patch, wrapper);
    }

    private PrintTemplateVO toVO(SysPrintTemplate entity) {
        PrintTemplateVO vo = new PrintTemplateVO();
        vo.setTemplateId(entity.getTemplateId());
        vo.setTenantId(entity.getTenantId());
        vo.setPageCode(entity.getPageCode());
        vo.setScene(StrUtil.isBlank(entity.getScene())
                ? PrintTemplateScene.DOC : entity.getScene());
        vo.setTemplateMode(StrUtil.isBlank(entity.getTemplateMode())
                ? PrintTemplateScene.defaultModeFor(entity.getScene()) : entity.getTemplateMode());
        vo.setTemplateName(entity.getTemplateName());
        vo.setPaperSize(entity.getPaperSize());
        vo.setPaperWidth(entity.getPaperWidth());
        vo.setPaperHeight(entity.getPaperHeight());
        vo.setMarginTop(entity.getMarginTop());
        vo.setMarginBottom(entity.getMarginBottom());
        vo.setMarginLeft(entity.getMarginLeft());
        vo.setMarginRight(entity.getMarginRight());
        vo.setStatus(entity.getStatus());
        vo.setIsDefault(entity.getIsDefault());
        vo.setVersion(entity.getVersion());
        vo.setCreatedAt(entity.getCreatedAt());
        vo.setUpdatedAt(entity.getUpdatedAt());

        // 解析 template_json
        try {
            if (StrUtil.isNotBlank(entity.getTemplateJson())) {
                Map<String, Object> json = objectMapper.readValue(
                        entity.getTemplateJson(),
                        new TypeReference<Map<String, Object>>() {});
                vo.setTemplateJson(json);
            }
        } catch (Exception e) {
            log.warn("解析templateJson失败, templateId={}", entity.getTemplateId(), e);
        }

        return vo;
    }
}
