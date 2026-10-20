package cn.aiedge.erp.printing.service;

import cn.aiedge.erp.printing.dto.v2.PrintTemplateSeedRow;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.mapper.PrintTemplateSeedMapper;
import cn.aiedge.erp.printing.support.PrintTemplateScene;
import cn.aiedge.erp.printing.support.PrintTenantSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 平台内置打印模板种子服务。
 *
 * <p>口径（用户 2026-10-20 要求）：</p>
 * <ul>
 *   <li><b>租户初始化即预置</b> —— 由 {@code TenantRegistrationService#approve} 调用
 *       {@link #seedForTenant(Long)}，新租户开箱就有各业务单据的打印模板；</li>
 *   <li><b>租户内共享</b> —— 全部落 {@code sys_print_template.tenant_id = 当前租户}，
 *       PC / PDA / 移动端 / 打印客户端读的是同一套数据；</li>
 *   <li><b>一个单据多套模板</b> —— 幂等键是 (tenant_id, page_code, scene, template_name)，
 *       同一 page_code 可以有任意多套模板，种子本身也有多个规格共用一个 page_code；</li>
 *   <li><b>幂等</b> —— 已存在且 overwrite=false 直接跳过；overwrite=true 只覆盖
 *       template_json 与纸型，不改 status / is_default。</li>
 * </ul>
 *
 * <p>JSONB 必须走 {@link PrintTemplateSeedMapper} 里显式的 {@code CAST AS jsonb}，
 * 不能拿普通 BaseMapper 写字符串。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PrintTemplateSeedService {

    /** 内置模板统一使用 DOC 场景（整页单据） */
    public static final String BUILTIN_SCENE = PrintTemplateScene.DOC;
    public static final String STATUS_PUBLISHED = "PUBLISHED";

    private static final String PAPER_SIZE = "A4";
    private static final BigDecimal PAPER_WIDTH = new BigDecimal("210");
    private static final BigDecimal PAPER_HEIGHT = new BigDecimal("297");
    private static final BigDecimal MARGIN = new BigDecimal("10");

    private final PrintTemplateSeedCatalog catalog;
    private final PrintTemplateSeedMapper seedMapper;
    private final ObjectMapper objectMapper;

    /**
     * 租户初始化入口：预置全部内置模板（不覆盖已存在内容）。
     *
     * <p>用 {@code REQUIRES_NEW} 单独开事务：即使模板写入失败，也只回滚种子这一批，
     * 不会把外层「租户开通」事务标记为 rollback-only。调用方仍需要 try-catch，
     * 保证租户开通不被阻断。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public SeedReport seedForTenant(Long tenantId) {
        return doSeed(tenantId, false, null);
    }

    /**
     * 手动/补跑入口。
     *
     * @param overwrite 是否用内置内容覆盖已存在的同名模板（false = 只补缺失）
     * @param pageCode  只处理指定页面编码；为空表示全量
     */
    @Transactional(rollbackFor = Exception.class)
    public SeedReport seed(Long tenantId, boolean overwrite, String pageCode) {
        return doSeed(tenantId, overwrite, pageCode);
    }

    /** 每个 pageCode 的预置覆盖情况（expected / seeded / missing） */
    public List<SeedStatus> status(Long tenantId) {
        Map<String, Set<String>> expected = expectedNamesByPage();
        Map<String, Set<String>> seeded = new LinkedHashMap<>();
        for (PrintTemplateSeedRow row : seedMapper.selectSeeded(tenantId, BUILTIN_SCENE)) {
            if (row.getPageCode() == null || row.getTemplateName() == null) {
                continue;
            }
            seeded.computeIfAbsent(row.getPageCode(), k -> new LinkedHashSet<>())
                    .add(row.getTemplateName());
        }

        List<SeedStatus> result = new ArrayList<>();
        for (Map.Entry<String, Set<String>> entry : expected.entrySet()) {
            Set<String> actual = seeded.getOrDefault(entry.getKey(), Set.of());
            List<String> missing = new ArrayList<>();
            int hit = 0;
            for (String name : entry.getValue()) {
                if (actual.contains(name)) {
                    hit++;
                } else {
                    missing.add(name);
                }
            }
            result.add(new SeedStatus(entry.getKey(), entry.getValue().size(), hit, missing.size(), missing));
        }
        return result;
    }

    // ────────────────────────────────────────────────────────────────
    // 内部实现
    // ────────────────────────────────────────────────────────────────

    private SeedReport doSeed(Long tenantId, boolean overwrite, String pageCode) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId 不能为空");
        }
        Map<String, Map<String, PrintTemplateSeedCatalog.BuiltinSpec>> byPage =
                groupByPage(pageCode);

        Long operatorId = PrintTenantSupport.currentUserId();
        int inserted = 0;
        int updated = 0;
        int skipped = 0;
        int failed = 0;
        List<SeedItem> items = new ArrayList<>();

        for (Map.Entry<String, Map<String, PrintTemplateSeedCatalog.BuiltinSpec>> pageEntry
                : byPage.entrySet()) {
            String code = pageEntry.getKey();
            List<Long> seededIds = new ArrayList<>();

            for (PrintTemplateSeedCatalog.BuiltinSpec spec : pageEntry.getValue().values()) {
                String json;
                try {
                    JsonNode node = spec.templateJson();
                    json = node == null ? "{}" : objectMapper.writeValueAsString(node);

                    SysPrintTemplate existing = seedMapper.selectTemplate(
                            tenantId, code, BUILTIN_SCENE, spec.name());
                    if (existing == null) {
                        SysPrintTemplate entity = buildEntity(tenantId, code, spec, json, operatorId);
                        seedMapper.insertTemplate(entity);
                        seededIds.add(entity.getTemplateId());
                        inserted++;
                        items.add(new SeedItem(code, spec.name(), "INSERTED", null));
                    } else {
                        seededIds.add(existing.getTemplateId());
                        if (overwrite) {
                            // 只覆盖内容与纸型；status / is_default 保持用户现状
                            SysPrintTemplate update = buildEntity(tenantId, code, spec, json, operatorId);
                            update.setTemplateId(existing.getTemplateId());
                            update.setTemplateJson(json);
                            seedMapper.updateTemplateContent(update);
                            updated++;
                            items.add(new SeedItem(code, spec.name(), "UPDATED", null));
                        } else {
                            skipped++;
                            items.add(new SeedItem(code, spec.name(), "SKIPPED", null));
                        }
                    }
                } catch (Exception e) {
                    // 不吞异常：整批回滚比留下「一半模板」更容易补跑（统一由调用方记录）
                    log.error("内置打印模板写入失败: tenantId={}, pageCode={}, templateName={}",
                            tenantId, code, spec.name(), e);
                    failed++;
                    throw new IllegalStateException(
                            "内置打印模板写入失败: " + code + " / " + spec.name(), e);
                }
            }

            ensureDefault(tenantId, code, seededIds);
        }

        SeedReport report = new SeedReport(
                inserted + updated + skipped, inserted, updated, skipped, failed, items);
        log.info("打印模板种子完成: tenantId={}, pageCode={}, 总数={}, 新增={}, 覆盖={}, 跳过={}",
                tenantId, pageCode == null || pageCode.isBlank() ? "ALL" : pageCode,
                report.total(), inserted, updated, skipped);
        return report;
    }

    /**
     * 该 page + scene 没有默认模板时，把本次种子里的第一套设为默认。
     *（已有用户自定义默认模板时不抢）
     */
    private void ensureDefault(Long tenantId, String pageCode, List<Long> seededIds) {
        if (seededIds.isEmpty()) {
            return;
        }
        if (seedMapper.countDefault(tenantId, pageCode, BUILTIN_SCENE) > 0) {
            return;
        }
        Long first = seededIds.get(0);
        seedMapper.markDefault(tenantId, first);
        log.info("打印模板种子设置默认模板: tenantId={}, pageCode={}, templateId={}",
                tenantId, pageCode, first);
    }

    private SysPrintTemplate buildEntity(Long tenantId, String pageCode,
                                         PrintTemplateSeedCatalog.BuiltinSpec spec,
                                         String templateJson, Long operatorId) {
        SysPrintTemplate entity = new SysPrintTemplate();
        entity.setTenantId(tenantId);
        entity.setPageCode(pageCode);
        entity.setScene(BUILTIN_SCENE);
        entity.setTemplateMode(PrintTemplateScene.MODE_PAGE);
        entity.setTemplateName(spec.name());
        entity.setTemplateJson(templateJson);
        entity.setPaperSize(PAPER_SIZE);
        entity.setPaperWidth(PAPER_WIDTH);
        entity.setPaperHeight(PAPER_HEIGHT);
        entity.setMarginTop(MARGIN);
        entity.setMarginBottom(MARGIN);
        entity.setMarginLeft(MARGIN);
        entity.setMarginRight(MARGIN);
        // 种子的目的就是「立刻能打」：直接发布，不能落 DRAFT
        entity.setStatus(STATUS_PUBLISHED);
        entity.setIsDefault(Boolean.FALSE);
        entity.setVersion(1);
        entity.setCreatedBy(operatorId);
        entity.setDeleted(0);
        return entity;
    }

    /** 按 pageCode 分组，并保持规格与 pageCodes 的声明顺序（决定谁是默认模板） */
    private Map<String, Map<String, PrintTemplateSeedCatalog.BuiltinSpec>> groupByPage(String pageCode) {
        String filter = pageCode == null ? null : pageCode.trim();
        boolean onlyOne = filter != null && !filter.isEmpty();

        Map<String, Map<String, PrintTemplateSeedCatalog.BuiltinSpec>> byPage = new LinkedHashMap<>();
        for (PrintTemplateSeedCatalog.BuiltinSpec spec : catalog.getSpecs()) {
            if (spec.pageCodes() == null || spec.pageCodes().isEmpty()) {
                continue;
            }
            if (spec.name() == null || spec.name().isBlank()) {
                log.warn("内置打印模板规格缺少名称，已跳过: specId={}", spec.specId());
                continue;
            }
            for (String code : spec.pageCodes()) {
                if (code == null || code.isBlank()) {
                    continue;
                }
                if (onlyOne && !filter.equals(code)) {
                    continue;
                }
                byPage.computeIfAbsent(code, k -> new LinkedHashMap<>())
                        .putIfAbsent(spec.name(), spec);
            }
        }
        if (onlyOne && byPage.isEmpty()) {
            log.warn("未找到 pageCode={} 对应的内置模板规格", filter);
        }
        return byPage;
    }

    private Map<String, Set<String>> expectedNamesByPage() {
        Map<String, Set<String>> expected = new LinkedHashMap<>();
        for (PrintTemplateSeedCatalog.BuiltinSpec spec : catalog.getSpecs()) {
            if (spec.pageCodes() == null || spec.name() == null) {
                continue;
            }
            for (String code : spec.pageCodes()) {
                expected.computeIfAbsent(code, k -> new LinkedHashSet<>()).add(spec.name());
            }
        }
        return expected;
    }

    // ────────────────────────────────────────────────────────────────
    // 返回结构
    // ────────────────────────────────────────────────────────────────

    public record SeedItem(String pageCode, String templateName, String action, String message) {
    }

    public record SeedReport(int total, int inserted, int updated, int skipped, int failed,
                             List<SeedItem> items) {
    }

    public record SeedStatus(String pageCode, int expected, int seeded, int missing,
                             List<String> missingTemplates) {
    }
}
