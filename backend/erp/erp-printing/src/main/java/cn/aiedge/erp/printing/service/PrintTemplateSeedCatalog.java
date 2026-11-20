package cn.aiedge.erp.printing.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 平台内置打印模板目录。
 *
 * <p>数据源是 classpath 下的 {@code print/builtin-templates.json}，由前端
 * {@code seed-templates.ts} 的 48 套规格离线生成并固化为最终的 sections 模板 JSON。
 * 后端不再复刻任何拼装逻辑，运行时只读取、落库。</p>
 *
 * <p>目录只加载一次（volatile 双检）；加载失败会抛出带明确信息的异常，
 * 调用方（租户初始化 hook / seed 接口）据此记录日志。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PrintTemplateSeedCatalog {

    /** 资源路径：与 erp-printing 模块一起打包，core-api 通过 classpath 读取。 */
    public static final String RESOURCE_PATH = "print/builtin-templates.json";

    private final ObjectMapper objectMapper;

    private volatile Catalog cached;

    public List<BuiltinSpec> getSpecs() {
        List<BuiltinSpec> specs = load().specs();
        return specs == null ? Collections.emptyList() : specs;
    }

    public String getScene() {
        return load().scene();
    }

    private Catalog load() {
        Catalog local = cached;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            if (cached != null) {
                return cached;
            }
            ClassPathResource resource = new ClassPathResource(RESOURCE_PATH);
            if (!resource.exists()) {
                log.error("内置打印模板资源缺失: classpath:{}（租户初始化将跳过模板预置，可修复后调用 seed 接口补跑）",
                        RESOURCE_PATH);
                throw new IllegalStateException("内置打印模板资源缺失: " + RESOURCE_PATH);
            }
            try (InputStream in = resource.getInputStream()) {
                Catalog catalog = objectMapper.readValue(in, Catalog.class);
                if (catalog.specs() == null || catalog.specs().isEmpty()) {
                    log.error("内置打印模板资源为空: classpath:{}", RESOURCE_PATH);
                    throw new IllegalStateException("内置打印模板资源为空: " + RESOURCE_PATH);
                }
                cached = catalog;
                log.info("内置打印模板资源加载完成: {} 套规格, {} 个页面编码",
                        catalog.specs().size(),
                        catalog.specs().stream()
                                .filter(s -> s.pageCodes() != null)
                                .flatMap(s -> s.pageCodes().stream())
                                .distinct()
                                .count());
                return catalog;
            } catch (IOException e) {
                log.error("解析内置打印模板资源失败: classpath:{}", RESOURCE_PATH, e);
                throw new IllegalStateException("解析内置打印模板资源失败: " + RESOURCE_PATH, e);
            }
        }
    }

    /** 目录根节点 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Catalog(Integer version, String description, String scene, List<BuiltinSpec> specs) {
    }

    /**
     * 一套模板规格。
     *
     * <p>{@code pageCodes} 是同一业务页面可能使用的多个路由；每个 pageCode 都会落一条模板，
     * 因此同一个业务单据可以拥有多套模板（同名键仍然是唯一的）。</p>
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BuiltinSpec(
            String specId,
            String name,
            String businessType,
            String docTitle,
            String docNoField,
            List<String> pageCodes,
            List<Map<String, Object>> fields,
            List<Map<String, Object>> columns,
            String tableDataSource,
            List<Map<String, Object>> listColumns,
            List<Map<String, Object>> totalFields,
            JsonNode templateJson,
            /** 场景：缺省取目录根节点的 scene（DOC）；标签规格显式声明 BOX / LOGISTICS / … */
            String scene,
            /** 渲染模式：缺省按场景推断（DOC → PAGE，标签 → LABEL） */
            String templateMode,
            String paperSize,
            BigDecimal paperWidth,
            BigDecimal paperHeight,
            BigDecimal marginTop,
            BigDecimal marginBottom,
            BigDecimal marginLeft,
            BigDecimal marginRight) {
    }
}
