package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateCreateRequest;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateVO;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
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

    /**
     * 从 Sa-Token 会话或请求头获取 tenantId
     */
    private Long resolveTenantId(Long headerTenantId) {
        if (headerTenantId != null) {
            return headerTenantId;
        }
        try {
            Object sessionTenantId = StpUtil.getSession().get("tenantId");
            if (sessionTenantId instanceof Number) {
                return ((Number) sessionTenantId).longValue();
            }
        } catch (Exception e) {
            log.warn("无法从Sa-Token会话获取tenantId: {}", e.getMessage());
        }
        return 1L; // 默认租户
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
        // 校验重名
        LambdaQueryWrapper<SysPrintTemplate> nameCheck = new LambdaQueryWrapper<>();
        nameCheck.eq(SysPrintTemplate::getTenantId, resolvedTenantId)
                .eq(SysPrintTemplate::getPageCode, request.getPageCode())
                .eq(SysPrintTemplate::getTemplateName, request.getTemplateName());
        if (templateMapper.selectCount(nameCheck) > 0) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板名称已存在: " + request.getTemplateName()));
        }

        SysPrintTemplate entity = new SysPrintTemplate();
        entity.setTenantId(resolvedTenantId);
        entity.setPageCode(request.getPageCode());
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

        // 校验重名（排除自身）
        LambdaQueryWrapper<SysPrintTemplate> nameCheck = new LambdaQueryWrapper<>();
        nameCheck.eq(SysPrintTemplate::getTenantId, resolvedTenantId)
                .eq(SysPrintTemplate::getPageCode, request.getPageCode())
                .eq(SysPrintTemplate::getTemplateName, request.getTemplateName())
                .ne(SysPrintTemplate::getTemplateId, id);
        if (templateMapper.selectCount(nameCheck) > 0) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板名称已存在: " + request.getTemplateName()));
        }

        if (StrUtil.isNotBlank(request.getPageCode())) entity.setPageCode(request.getPageCode());
        if (StrUtil.isNotBlank(request.getTemplateName())) entity.setTemplateName(request.getTemplateName());
        if (request.getTemplateJson() != null) entity.setTemplateJson(request.getTemplateJson());
        if (request.getPaperSize() != null) entity.setPaperSize(request.getPaperSize());
        entity.setPaperWidth(request.getPaperWidth());
        entity.setPaperHeight(request.getPaperHeight());
        entity.setMarginTop(request.getMarginTop());
        entity.setMarginBottom(request.getMarginBottom());
        entity.setMarginLeft(request.getMarginLeft());
        entity.setMarginRight(request.getMarginRight());
        entity.setVersion(entity.getVersion() + 1);
        templateMapper.updateById(entity);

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
            @RequestParam(required = false) String status,
            @RequestHeader(required = false) Long tenantId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        Page<SysPrintTemplate> pageObj = new Page<>(page, size);
        LambdaQueryWrapper<SysPrintTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplate::getTenantId, resolvedTenantId);
        if (StrUtil.isNotBlank(pageCode)) {
            wrapper.eq(SysPrintTemplate::getPageCode, pageCode);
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
            @RequestParam String newName,
            @RequestHeader(required = false) Long tenantId,
            @RequestHeader(required = false) Long userId) {
        Long resolvedTenantId = resolveTenantId(tenantId);
        Long resolvedUserId = resolveUserId(userId);
        SysPrintTemplate source = templateMapper.selectById(id);
        if (source == null || !source.getTenantId().equals(resolvedTenantId)) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("模板不存在"));
        }

        SysPrintTemplate copy = new SysPrintTemplate();
        copy.setTenantId(resolvedTenantId);
        copy.setPageCode(source.getPageCode());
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

    private PrintTemplateVO toVO(SysPrintTemplate entity) {
        PrintTemplateVO vo = new PrintTemplateVO();
        vo.setTemplateId(entity.getTemplateId());
        vo.setTenantId(entity.getTenantId());
        vo.setPageCode(entity.getPageCode());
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
