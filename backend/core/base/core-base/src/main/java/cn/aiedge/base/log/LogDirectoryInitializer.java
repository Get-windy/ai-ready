package cn.aiedge.base.log;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 日志目录启动诊断器 —— 把「日志到底落在哪」在启动时一次性说清楚。
 *
 * <p>背景：改造前日志路径分散在 logback（{@code LOG_PATH} 环境变量）、
 * {@code app.error-log.dir}、{@code app.log.structured.dir} 三处，且都是相对路径，
 * 按 JVM 工作目录解析 ⇒ 同机多实例会写到不同目录，排查时只能猜。
 * 2026-10-04 统一到单一根 {@code app.log.root} 后，由本类在启动时把根与各子目录
 * 解析成**绝对规范路径**、{@code Files.createDirectories} 建好并打印一次（前缀 {@code [日志目录]}）。</p>
 *
 * <p>目录结构（均在根之下）：</p>
 * <pre>
 * &lt;根&gt;/app/         应用日志（logback：ai-ready.log / -error / -audit / -slow-query）
 * &lt;根&gt;/structured/  结构化全量 JSONL（logback 的 JsonFileAppender：app.jsonl，含 traceId）
 * &lt;根&gt;/errors/      后端**自身**异常 JSONL（按天，ErrorLogService）
 * &lt;根&gt;/reports/     外部**上报**数据 JSONL（前端错误上报，强制匿名，ErrorLogService）
 * </pre>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
public class LogDirectoryInitializer {

    /** 统一日志根。dev 默认 I:/AI-Ready/backend/log，prod 默认 /app/log，环境变量 LOG_PATH 可覆盖。 */
    @Value("${app.log.root:./log}")
    private String logRoot;

    /** 根之下的标准子目录（与 logback-spring.xml / ErrorLogService / StructuredLogController 的落点一致）。 */
    private static final String[] SUB_DIRS = {"app", "structured", "errors", "reports"};

    @PostConstruct
    public void init() {
        Path configured = Paths.get(logRoot);
        boolean relative = !configured.isAbsolute();
        Path absRoot = configured.toAbsolutePath().normalize();

        List<Path> dirs = new ArrayList<>();
        for (String sub : SUB_DIRS) {
            Path dir = absRoot.resolve(sub);
            try {
                Files.createDirectories(dir);
                dirs.add(dir);
            } catch (IOException e) {
                log.error("[日志目录] 创建失败: {} —— {}", dir, e.getMessage());
            }
        }

        log.info("[日志目录] 根目录={}（配置项 app.log.root；环境变量 LOG_PATH 可覆盖）", absRoot);
        log.info("[日志目录] 子目录: app={} structured={} errors={} reports={}",
                absRoot.resolve("app"), absRoot.resolve("structured"),
                absRoot.resolve("errors"), absRoot.resolve("reports"));

        if (relative) {
            log.warn("[日志目录] app.log.root 是相对路径「{}」，按 JVM 工作目录 {} 解析为 {}；"
                            + "生产环境必须配置绝对路径（默认 /app/log），否则不同启动目录/多实例会写到不同位置",
                    logRoot, System.getProperty("user.dir"), absRoot);
        }
    }
}
