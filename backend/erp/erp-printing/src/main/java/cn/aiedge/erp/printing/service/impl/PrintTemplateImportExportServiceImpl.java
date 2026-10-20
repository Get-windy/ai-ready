package cn.aiedge.erp.printing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateExchangeItem;
import cn.aiedge.erp.printing.dto.v2.PrintTemplateImportResult;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.mapper.PrintTemplateJsonMapper;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
import cn.aiedge.erp.printing.service.PrintTemplateImportExportService;
import cn.aiedge.erp.printing.support.PrintTemplateScene;
import cn.aiedge.erp.printing.support.PrintTenantSupport;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 模板导入/导出实现。
 *
 * <p>导入的几条硬口径：
 * <ul>
 *   <li>pageCode / scene / templateMode / templateName / paperSize 全部校验，非法即整批 400；</li>
 *   <li>新导入与覆盖后的模板统一落 DRAFT：导入不应静默替换线上已发布模板；</li>
 *   <li>冲突键与数据库唯一约束一致：(tenant_id, page_code, scene, template_name)。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PrintTemplateImportExportServiceImpl implements PrintTemplateImportExportService {

    private static final Set<String> PAPER_SIZES = Set.of("A4", "A5", "CUSTOM");
    private static final Set<String> STRATEGIES = Set.of("skip", "overwrite", "rename");
    private static final int MAX_EXPORT_SIZE = 500;

    private final SysPrintTemplateMapper templateMapper;
    private final PrintTemplateJsonMapper templateJsonMapper;
    private final ObjectMapper objectMapper;

    @Override
    public Object exportTemplates(String pageCode, String scene) {
        Long tenantId = PrintTenantSupport.currentTenantId();
        LambdaQueryWrapper<SysPrintTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplate::getTenantId, tenantId);
        if (StringUtils.hasText(pageCode)) {
            wrapper.eq(SysPrintTemplate::getPageCode, pageCode.trim());
        }
        if (StringUtils.hasText(scene)) {
            wrapper.eq(SysPrintTemplate::getScene, PrintTemplateScene.normalizeScene(scene));
        }
        wrapper.orderByAsc(SysPrintTemplate::getTemplateId)
                .last("LIMIT " + MAX_EXPORT_SIZE);

        List<SysPrintTemplate> templates = templateMapper.selectList(wrapper);
        List<PrintTemplateExchangeItem> items = new ArrayList<>(templates.size());
        for (SysPrintTemplate template : templates) {
            items.add(toExchangeItem(template));
        }
        // 契约：单条返回对象，多条返回数组，前端同一套解析逻辑
        return items.size() == 1 ? items.get(0) : items;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PrintTemplateImportResult importTemplates(JsonNode payload, String strategy) {
        String normalizedStrategy = normalizeStrategy(strategy);
        List<PrintTemplateExchangeItem> items = parseItems(payload);
        if (items.isEmpty()) {
            throw BusinessException.badRequest("导入内容为空");
        }

        Long tenantId = PrintTenantSupport.currentTenantId();
        Long userId = PrintTenantSupport.currentUserId();

        // 先全量校验再落库：任一条非法则整批不导入，避免半成功状态
        List<NormalizedItem> normalized = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            normalized.add(normalize(items.get(i), i + 1));
        }

        PrintTemplateImportResult result = new PrintTemplateImportResult();
        result.setTotal(normalized.size());
        for (NormalizedItem item : normalized) {
            SysPrintTemplate existing = findExisting(
                    tenantId, item.pageCode(), item.scene(), item.templateName());
            if (existing == null) {
                insertNew(tenantId, userId, item, item.templateName());
                result.setImported(result.getImported() + 1);
                continue;
            }
            switch (normalizedStrategy) {
                case "overwrite":
                    overwrite(existing, item, userId);
                    result.setUpdated(result.getUpdated() + 1);
                    break;
                case "rename":
                    String newName = uniqueName(tenantId, item.pageCode(), item.scene(), item.templateName());
                    insertNew(tenantId, userId, item, newName);
                    result.setImported(result.getImported() + 1);
                    result.setRenamed(result.getRenamed() + 1);
                    result.getMessages().add("模板「" + item.templateName() + "」重名，已改名为「" + newName + "」");
                    break;
                default:
                    result.setSkipped(result.getSkipped() + 1);
                    result.getMessages().add("模板「" + item.templateName() + "」已存在，已跳过");
                    break;
            }
        }
        return result;
    }

    private String normalizeStrategy(String strategy) {
        String value = StringUtils.hasText(strategy)
                ? strategy.trim().toLowerCase(Locale.ROOT) : "skip";
        if (!STRATEGIES.contains(value)) {
            throw BusinessException.badRequest("不支持的导入策略: " + strategy + "，可选值: skip/overwrite/rename");
        }
        return value;
    }

    private List<PrintTemplateExchangeItem> parseItems(JsonNode payload) {
        if (payload == null || payload.isNull()) {
            throw BusinessException.badRequest("导入内容不能为空");
        }
        List<PrintTemplateExchangeItem> items = new ArrayList<>();
        try {
            if (payload.isArray()) {
                for (JsonNode node : payload) {
                    if (node == null || node.isNull()) {
                        items.add(null);
                    } else {
                        items.add(objectMapper.treeToValue(node, PrintTemplateExchangeItem.class));
                    }
                }
            } else if (payload.isObject()) {
                items.add(objectMapper.treeToValue(payload, PrintTemplateExchangeItem.class));
            } else {
                throw BusinessException.badRequest("导入内容必须是模板对象或 JSON 数组");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw BusinessException.badRequest("导入内容解析失败: " + e.getMessage());
        }
        return items;
    }

    private NormalizedItem normalize(PrintTemplateExchangeItem item, int index) {
        String prefix = "第 " + index + " 条：";
        if (item == null) {
            throw BusinessException.badRequest(prefix + "内容为空");
        }
        String pageCode = trimToNull(item.getPageCode());
        if (pageCode == null) {
            throw BusinessException.badRequest(prefix + "pageCode 不能为空");
        }
        if (pageCode.length() > 100) {
            throw BusinessException.badRequest(prefix + "pageCode 长度不能超过 100");
        }

        String scene = PrintTemplateScene.normalizeScene(item.getScene());
        if (!PrintTemplateScene.ALL.contains(scene)) {
            throw BusinessException.badRequest(prefix + "不支持的打印场景: " + item.getScene()
                    + "，可选值: " + PrintTemplateScene.ALL);
        }
        String mode = StringUtils.hasText(item.getTemplateMode())
                ? PrintTemplateScene.normalizeMode(item.getTemplateMode())
                : PrintTemplateScene.defaultModeFor(scene);
        if (!PrintTemplateScene.ALL_MODES.contains(mode)) {
            throw BusinessException.badRequest(prefix + "不支持的模板模式: " + item.getTemplateMode()
                    + "，可选值: " + PrintTemplateScene.ALL_MODES);
        }
        if (PrintTemplateScene.DOC.equals(scene) && !PrintTemplateScene.MODE_PAGE.equals(mode)) {
            throw BusinessException.badRequest(prefix + "单据场景（DOC）只能使用 PAGE 模式");
        }
        if (PrintTemplateScene.LABEL_SCENES.contains(scene) && !PrintTemplateScene.MODE_LABEL.equals(mode)) {
            throw BusinessException.badRequest(prefix + "标签场景（" + scene + "）只能使用 LABEL 模式");
        }

        String templateName = trimToNull(item.getTemplateName());
        if (templateName == null) {
            throw BusinessException.badRequest(prefix + "templateName 不能为空");
        }
        if (templateName.length() > 200) {
            throw BusinessException.badRequest(prefix + "templateName 长度不能超过 200");
        }

        String paperSize = StringUtils.hasText(item.getPaperSize())
                ? item.getPaperSize().trim().toUpperCase(Locale.ROOT) : "A4";
        if (!PAPER_SIZES.contains(paperSize)) {
            throw BusinessException.badRequest(prefix + "不支持的纸张规格: " + item.getPaperSize()
                    + "，可选值: A4/A5/CUSTOM");
        }
        if ("CUSTOM".equals(paperSize)
                && (item.getPaperWidth() == null || item.getPaperHeight() == null
                    || item.getPaperWidth().compareTo(BigDecimal.ZERO) <= 0
                    || item.getPaperHeight().compareTo(BigDecimal.ZERO) <= 0)) {
            throw BusinessException.badRequest(prefix + "CUSTOM 纸张必须提供正的 paperWidth/paperHeight");
        }

        String templateJson = jsonToString(item.getTemplateJson(), prefix);

        return new NormalizedItem(pageCode, scene, mode, templateName, templateJson, paperSize,
                item.getPaperWidth(), item.getPaperHeight(),
                item.getMarginTop(), item.getMarginBottom(), item.getMarginLeft(), item.getMarginRight(),
                Boolean.TRUE.equals(item.getIsDefault()));
    }

    private String jsonToString(JsonNode node, String prefix) {
        String json;
        if (node == null || node.isNull()) {
            json = "{}";
        } else if (node.isTextual()) {
            // 兼容从旧接口/文本文件导出的「被转义 JSON 字符串」
            json = node.asText();
        } else {
            json = node.toString();
        }
        if (!StringUtils.hasText(json)) {
            json = "{}";
        }
        try {
            JsonNode parsed = objectMapper.readTree(json);
            if (parsed == null || !parsed.isObject()) {
                throw BusinessException.badRequest(prefix + "templateJson 必须是 JSON 对象");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw BusinessException.badRequest(prefix + "templateJson 不是合法 JSON: " + e.getMessage());
        }
        return json;
    }

    private SysPrintTemplate findExisting(Long tenantId, String pageCode, String scene, String name) {
        LambdaQueryWrapper<SysPrintTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplate::getTenantId, tenantId)
                .eq(SysPrintTemplate::getPageCode, pageCode)
                .eq(SysPrintTemplate::getScene, scene)
                .eq(SysPrintTemplate::getTemplateName, name)
                .last("LIMIT 1");
        return templateMapper.selectOne(wrapper);
    }

    private String uniqueName(Long tenantId, String pageCode, String scene, String baseName) {
        for (int i = 1; i <= 1000; i++) {
            String suffix = i == 1 ? " (导入)" : " (导入" + i + ")";
            String candidate = baseName;
            int maxBaseLength = 200 - suffix.length();
            if (candidate.length() > maxBaseLength) {
                candidate = candidate.substring(0, maxBaseLength);
            }
            candidate = candidate + suffix;
            if (findExisting(tenantId, pageCode, scene, candidate) == null) {
                return candidate;
            }
        }
        throw BusinessException.badRequest("无法为重名模板生成新名称: " + baseName);
    }

    private void insertNew(Long tenantId, Long userId, NormalizedItem item, String templateName) {
        SysPrintTemplate entity = new SysPrintTemplate();
        entity.setTenantId(tenantId);
        entity.setPageCode(item.pageCode());
        entity.setScene(item.scene());
        entity.setTemplateMode(item.templateMode());
        entity.setTemplateName(templateName);
        entity.setTemplateJson(item.templateJson());
        entity.setPaperSize(item.paperSize());
        entity.setPaperWidth(item.paperWidth());
        entity.setPaperHeight(item.paperHeight());
        entity.setMarginTop(item.marginTop());
        entity.setMarginBottom(item.marginBottom());
        entity.setMarginLeft(item.marginLeft());
        entity.setMarginRight(item.marginRight());
        entity.setStatus("DRAFT");
        entity.setIsDefault(item.isDefault());
        entity.setVersion(1);
        entity.setCreatedBy(userId);
        if (Boolean.TRUE.equals(entity.getIsDefault())) {
            clearSiblingDefaults(tenantId, item.pageCode(), item.scene(), null);
        }
        // JSONB 列必须显式 CAST，不能走普通 BaseMapper.insert
        templateJsonMapper.insertTemplate(entity);
    }

    private void overwrite(SysPrintTemplate existing, NormalizedItem item, Long userId) {
        LambdaUpdateWrapper<SysPrintTemplate> update = new LambdaUpdateWrapper<>();
        update.eq(SysPrintTemplate::getTemplateId, existing.getTemplateId())
                .eq(SysPrintTemplate::getTenantId, existing.getTenantId())
                // JSONB 列显式 CAST
                .setSql("template_json = CAST({0} AS jsonb)", item.templateJson())
                .set(SysPrintTemplate::getPaperSize, item.paperSize())
                .set(SysPrintTemplate::getPaperWidth, item.paperWidth())
                .set(SysPrintTemplate::getPaperHeight, item.paperHeight())
                .set(SysPrintTemplate::getMarginTop, item.marginTop())
                .set(SysPrintTemplate::getMarginBottom, item.marginBottom())
                .set(SysPrintTemplate::getMarginLeft, item.marginLeft())
                .set(SysPrintTemplate::getMarginRight, item.marginRight())
                .set(SysPrintTemplate::getTemplateMode, item.templateMode())
                .set(SysPrintTemplate::getIsDefault, item.isDefault())
                // 覆盖后回到草稿：避免已发布模板被导入内容静默替换
                .set(SysPrintTemplate::getStatus, "DRAFT")
                .set(SysPrintTemplate::getVersion,
                        (existing.getVersion() == null ? 1 : existing.getVersion()) + 1)
                .set(SysPrintTemplate::getUpdatedBy, userId);
        if (Boolean.TRUE.equals(item.isDefault())) {
            clearSiblingDefaults(existing.getTenantId(), existing.getPageCode(), existing.getScene(),
                    existing.getTemplateId());
        }
        templateMapper.update(null, update);
    }

    private void clearSiblingDefaults(Long tenantId, String pageCode, String scene, Long excludeId) {
        LambdaUpdateWrapper<SysPrintTemplate> update = new LambdaUpdateWrapper<>();
        update.eq(SysPrintTemplate::getTenantId, tenantId)
                .eq(SysPrintTemplate::getPageCode, pageCode)
                .eq(SysPrintTemplate::getScene, scene)
                .eq(SysPrintTemplate::getIsDefault, true)
                .set(SysPrintTemplate::getIsDefault, false);
        if (excludeId != null) {
            update.ne(SysPrintTemplate::getTemplateId, excludeId);
        }
        templateMapper.update(null, update);
    }

    private PrintTemplateExchangeItem toExchangeItem(SysPrintTemplate template) {
        PrintTemplateExchangeItem item = new PrintTemplateExchangeItem();
        item.setPageCode(template.getPageCode());
        item.setScene(PrintTemplateScene.normalizeScene(template.getScene()));
        item.setTemplateMode(StringUtils.hasText(template.getTemplateMode())
                ? PrintTemplateScene.normalizeMode(template.getTemplateMode())
                : PrintTemplateScene.defaultModeFor(template.getScene()));
        item.setTemplateName(template.getTemplateName());
        item.setPaperSize(template.getPaperSize());
        item.setPaperWidth(template.getPaperWidth());
        item.setPaperHeight(template.getPaperHeight());
        item.setMarginTop(template.getMarginTop());
        item.setMarginBottom(template.getMarginBottom());
        item.setMarginLeft(template.getMarginLeft());
        item.setMarginRight(template.getMarginRight());
        item.setIsDefault(Boolean.TRUE.equals(template.getIsDefault()));
        item.setTemplateJson(readJson(template.getTemplateJson()));
        return item;
    }

    private JsonNode readJson(String json) {
        if (!StringUtils.hasText(json)) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node == null ? objectMapper.createObjectNode() : node;
        } catch (Exception e) {
            // 脏数据也照原样导出，交给使用方处理，不因单条解析失败中断整批导出
            log.warn("模板 JSON 解析失败，按字符串导出: {}", e.getMessage());
            return objectMapper.getNodeFactory().textNode(json);
        }
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    /** 校验并归一化后的导入项 */
    private record NormalizedItem(
            String pageCode,
            String scene,
            String templateMode,
            String templateName,
            String templateJson,
            String paperSize,
            BigDecimal paperWidth,
            BigDecimal paperHeight,
            BigDecimal marginTop,
            BigDecimal marginBottom,
            BigDecimal marginLeft,
            BigDecimal marginRight,
            Boolean isDefault) {
    }
}
