package cn.aiedge.base.log;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 错误日志服务 — 将错误记录到 JSONL 格式文件
 *
 * <p>设计参考 AtCode 的 errorLogSink 机制：</p>
 * <ul>
 *   <li>按日期分文件: &lt;根&gt;/errors/YYYY-MM-DD.jsonl（后端自身异常）
 *       / &lt;根&gt;/reports/YYYY-MM-DD.jsonl（外部上报，强制匿名）</li>
 *   <li>缓冲写入: 1s 刷新间隔 + 50 条批量</li>
 *   <li>内存环形缓冲区: 保留最近 200 条</li>
 *   <li>自动清理: 超过 30 天的日志</li>
 * </ul>
 *
 * <p><b>目录分流（2026-10-04 统一根改造）</b>：外部上报与后端自身异常分目录存放 ——
 * 外部上报由 {@link ErrorReportController#reportError} 进来（前端不可信输入，强制匿名）；
 * 后端自身异常由 {@code GlobalExceptionHandler} 的 {@code logException} 进来。
 * 两条链路都落在一个统一根 {@code app.log.root} 之下，不再按 JVM 工作目录漂移。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@Primary
public class ErrorLogService {

    /**
     * 后端**自身**异常日志目录（&lt;根&gt;/errors）。
     *
     * <p>⚠️【历史坑，保留】2026-09-29 实测：默认值曾是相对路径 `logs/errors`，按 JVM 工作目录解析
     * ⇒ 同机多实例从不同 cwd 启动时，`logs/errors/` 与 `backend/logs/errors/` 各有一份
     * （「日志去哪了」变成猜谜）。2026-10-04 起默认值改为从统一根 `app.log.root` 派生
     * （`${app.log.root}/errors`），与 `storage.local.base-path` 同口径（按 profile 给绝对默认值 +
     * 环境变量覆盖）。需要单点覆盖时仍可用 `app.error-log.dir` 显式指定（绝对路径优先）。</p>
     */
    @Value("${app.error-log.dir:${app.log.root:./log}/errors}")
    private String logDir = "./log/errors";

    /**
     * 外部**上报**目录（&lt;根&gt;/reports）。
     *
     * <p>与后端自身异常分目录：前端错误上报量大且不可信，混在一起会把真实后端故障淹没。
     * 单点覆盖键 `app.log.reports.dir`；默认从统一根派生。</p>
     */
    @Value("${app.log.reports.dir:${app.log.root:./log}/reports}")
    private String reportsDir = "./log/reports";

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final int MAX_IN_MEMORY_ERRORS = 200;
    private static final int BUFFER_FLUSH_SIZE = 50;
    private static final long BUFFER_FLUSH_INTERVAL_MS = 1000;
    private static final long CLEANUP_OLDER_THAN_DAYS = 30;

    /**
     * /query 未显式给 pageSize（也未给旧参数 limit）时的每页大小。
     * 取 200 是**刻意与历史 limit 默认值对齐**：不传分页参数的老调用方行为不变。
     */
    private static final int DEFAULT_PAGE_SIZE = 200;
    /** 每页大小硬上限：防止一次拉取过大（前端分页选项最大 100） */
    private static final int MAX_PAGE_SIZE = 1000;

    /**
     * 单次查询 / 单次统计最多扫描的条目数。
     *
     * <p>为什么要有上限：查询/统计需要给出准确的 total，就必须扫完整个日期区间
     * （不再像旧实现那样命中 limit 就提前退出）。若某天文件异常膨胀，无上限扫描会把
     * 请求线程与堆内存拖垮。到顶即停，并在返回体里用 {@code truncated=true} 如实标注
     * 「total 是已扫描条数（下限）」，不做静默截断。</p>
     */
    private static final int MAX_SCAN_ENTRIES = 20000;

    /** /statistics 聚合窗口默认天数（近 N 天，含今天） */
    private static final int DEFAULT_TREND_DAYS = 7;
    /** 聚合窗口天数上限（与日志保留 30 天口径一致） */
    private static final int MAX_TREND_DAYS = 30;
    /** 同错聚合默认 Top N */
    private static final int DEFAULT_TOP_N = 10;
    /** 同错聚合 Top N 上限 */
    private static final int MAX_TOP_N = 100;
    /** 聚合结果里代表条目 message 的最大展示长度（避免响应体被超长消息撑爆） */
    private static final int AGG_MESSAGE_MAX_LEN = 300;

    // ── 指纹归一化用正则（规则与依据见 normalizeForFingerprint 的注释） ──
    /** ISO-8601 日期/时间（2026-10-04T12:30:45.123Z / 2026-10-04 12:30:45 / 纯日期） */
    private static final Pattern FP_ISO_TIME = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}([t ]\\d{2}:\\d{2}(:\\d{2})?(\\.\\d+)?(z|[+-]\\d{2}:?\\d{2})?)?");
    /** UUID（8-4-4-4-12 十六进制） */
    private static final Pattern FP_UUID = Pattern.compile(
            "\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b");
    /** 十六进制字面量 / 对象哈希（0x1f、0xdeadbeef） */
    private static final Pattern FP_HEX = Pattern.compile("\\b0x[0-9a-f]+\\b");
    /** 引号包裹的可变值（'abc' / "abc"） */
    private static final Pattern FP_QUOTED = Pattern.compile("'[^']*'|\"[^\"]*\"");
    /** 连续数字（自增 ID / 端口 / 计数 / 行号 / 耗时） */
    private static final Pattern FP_NUMBER = Pattern.compile("\\d+");
    /** 连续空白（统一成单空格，避免换行差异把同一错误拆开） */
    private static final Pattern FP_WHITESPACE = Pattern.compile("\\s+");
    /** 归一化后的文本参与指纹计算的最大长度（防止超长消息导致指纹计算开销不可控） */
    private static final int FP_TEXT_MAX_LEN = 500;

    /**
     * 外部上报必须匿名：这些键（归一化后，忽略大小写/_/-）一律从客户端载荷的 context 中剥离，
     * 且 {@link ErrorLogEntry#getUserId()}/{@link ErrorLogEntry#getTenantId()}/{@link ErrorLogEntry#getIp()}
     * 对外部上报强制置空（绝不落盘）。
     *
     * <p>依据：外部上报是**前端不可信输入**，客户端可以在 extra/context 里塞任何字段；
     * 「不携带用户身份、不泄露隐私」是硬口径，因此在服务端单点剥离，而不是指望客户端不传。</p>
     */
    private static final Set<String> ANONYMOUS_STRIP_KEYS = Set.of(
            // 身份标识
            "userid", "uid", "tenantid", "username", "loginname", "realname", "nickname",
            // 联系方式 / 证件
            "phone", "mobile", "email", "idcard",
            // 网络定位
            "ip", "clientip", "remoteaddr", "remoteaddress", "forwardedfor",
            // 凭据
            "token", "authorization", "password", "sessionid", "cookie"
    );

    private final ObjectMapper objectMapper;
    /** 内存环形缓冲区：errors 与 reports 共用，供 /recent 快速返回（两目录都覆盖） */
    private final LinkedList<ErrorLogEntry> inMemoryRing = new LinkedList<>();
    /** 待写入队列按落点分离：外部上报绝不敢混进后端异常队列 */
    private final ConcurrentLinkedQueue<ErrorLogEntry> errorBuffer = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<ErrorLogEntry> reportBuffer = new ConcurrentLinkedQueue<>();
    private final AtomicInteger writeErrorCount = new AtomicInteger(0);

    private ScheduledExecutorService scheduler;
    /** 后端自身异常目录 */
    private Path logDirPath;
    /** 外部上报目录 */
    private Path reportsDirPath;
    private PrintWriter errorWriter;
    private PrintWriter reportWriter;
    private String errorDateStr;
    private String reportDateStr;

    @Value("${app.error-log.enabled:true}")
    private boolean enabled;

    @Value("${app.error-log.cleanup-days:30}")
    private int cleanupDays;

    public ErrorLogService() {
        this.objectMapper = new ObjectMapper();
        this.objectMapper.registerModule(new JavaTimeModule());
        this.objectMapper.disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @PostConstruct
    public void init() {
        if (!enabled) {
            log.info("[ErrorLogService] 错误日志记录已禁用");
            return;
        }

        try {
            logDirPath = resolveAndCreate(logDir, "后端自身异常");
            reportsDirPath = resolveAndCreate(reportsDir, "外部上报");
        } catch (IOException e) {
            log.error("[ErrorLogService] 创建日志目录失败: {}", e.getMessage());
            enabled = false;
            return;
        }

        // 打开今天的日志文件（errors 与 reports 各一份）
        openDailyFile(false, LocalDate.now());
        openDailyFile(true, LocalDate.now());

        // 启动定时刷新线程
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "error-log-flusher");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(this::flushBuffer, BUFFER_FLUSH_INTERVAL_MS, BUFFER_FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);

        // 启动每日清理（每天凌晨 3 点执行，首次延迟 1 小时）
        scheduler.scheduleWithFixedDelay(this::cleanupOldLogs, 1, 24, TimeUnit.HOURS);

        log.info("[ErrorLogService] 错误日志服务已初始化（errors={}, reports={}）",
                logDirPath.toAbsolutePath(), reportsDirPath.toAbsolutePath());
    }

    @PreDestroy
    public void destroy() {
        flushBuffer();
        closeWriter(false);
        closeWriter(true);
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }

    // ==================== 公共 API ====================

    /**
     * 记录一条错误日志（默认归入**后端自身异常**）。
     */
    public void logError(ErrorLogEntry entry) {
        enqueue(entry, false);
    }

    /**
     * 记录异常到错误日志（后端自身异常 → errors/）
     */
    public void logException(Throwable throwable, String source, Map<String, Object> context) {
        ErrorLogEntry entry = new ErrorLogEntry();
        entry.setLevel("ERROR");
        entry.setSource(source);
        entry.setType(throwable.getClass().getName());
        entry.setMessage(throwable.getMessage());
        entry.setStackTrace(getStackTraceAsString(throwable));
        entry.setContext(context);
        enqueue(entry, false);
    }

    /**
     * 记录前端上报的错误（外部上报 → reports/，**强制匿名**）
     *
     * <p>外部上报是前端不可信输入：这里会把 context 里的身份/凭据字段整体剥离，
     * 并强制清零 userId/tenantId/ip，绝不落盘（详见 {@link #sanitizeForAnonymous}）。</p>
     */
    public void logFrontendError(String type, String message, String stack,
                                  String url, String userAgent,
                                  Map<String, Object> extra) {
        ErrorLogEntry entry = new ErrorLogEntry();
        entry.setLevel("ERROR");
        entry.setSource("frontend");
        entry.setType(type);
        entry.setMessage(message);
        entry.setStackTrace(stack);
        entry.setUrl(url);
        entry.setUserAgent(userAgent);
        entry.setContext(sanitizeForAnonymous(extra));
        // 硬口径：外部上报不带用户身份、不记 IP
        entry.setUserId(null);
        entry.setTenantId(null);
        entry.setIp(null);
        enqueue(entry, true);
    }

    /**
     * 获取最近的内存错误列表
     */
    public List<ErrorLogEntry> getRecentErrors(int limit) {
        synchronized (inMemoryRing) {
            return inMemoryRing.stream()
                    .skip(Math.max(0, inMemoryRing.size() - limit))
                    .collect(Collectors.toList());
        }
    }

    /**
     * 按日期范围查询错误日志文件（**同时覆盖 errors 与 reports 两个目录**）。
     *
     * <p><b>向后兼容</b>：{@code level}/{@code source}/{@code keyword} 全部为可选，
     * 关键字为可选（匹配 message / type / stackTrace，大小写不敏感）。
     * 不传分页参数时由控制器以「page=1 + 历史 limit 默认 200」调用，筛选语义与历史一致。</p>
     *
     * <p><b>与旧实现的差异（有意为之，已在返回体中用字段体现）</b>：
     * 为了给出准确的 {@code total}，不再「命中 limit 即提前退出」，而是扫完整个区间后再分页；
     * 结果统一按时间**新→旧**排序（分页需要稳定全序，且日志台账按「最近优先」更符合直觉）。</p>
     *
     * @return records 为当前页数据，total 为命中总数，truncated=true 表示扫描到上限（total 为下限）
     */
    public ErrorLogQueryResult queryErrors(LocalDate startDate, LocalDate endDate,
                                            String level, String source, String keyword,
                                            int page, int pageSize) {
        int safePage = Math.max(1, page);
        int safeSize = pageSize <= 0 ? DEFAULT_PAGE_SIZE : Math.min(pageSize, MAX_PAGE_SIZE);
        if (!enabled) {
            return new ErrorLogQueryResult(Collections.emptyList(), 0, safePage, safeSize);
        }

        List<ErrorLogEntry> matched = new ArrayList<>();
        LocalDate current = startDate;
        while (!current.isAfter(endDate)) {
            String fileName = current.format(DATE_FMT) + ".jsonl";
            // 先后端自身异常（errors），再外部上报（reports）—— 分流后若只扫一个目录，
            // 上报「存了却查不到」，故两处都要覆盖。
            collectFromDir(logDirPath, fileName, level, source, keyword, matched);
            collectFromDir(reportsDirPath, fileName, level, source, keyword, matched);
            if (matched.size() >= MAX_SCAN_ENTRIES) break;
            current = current.plusDays(1);
        }

        boolean truncated = matched.size() >= MAX_SCAN_ENTRIES;

        // 新→旧：null 时间戳排最后（正常不会有，enqueue 时会补时间戳）
        matched.sort(Comparator.comparing(ErrorLogEntry::getTimestamp,
                Comparator.nullsLast(Comparator.<Date>reverseOrder())));

        int total = matched.size();
        int from = (safePage - 1) * safeSize;
        List<ErrorLogEntry> paged;
        if (from >= total) {
            paged = Collections.emptyList();
        } else {
            paged = new ArrayList<>(matched.subList(from, Math.min(from + safeSize, total)));
        }

        ErrorLogQueryResult result = new ErrorLogQueryResult(paged, total, safePage, safeSize);
        result.setTruncated(truncated);
        return result;
    }

    /**
     * 获取错误统计（同时反映 errors 与 reports 两个目录）。
     *
     * <p>保留无参重载：不传聚合参数时用默认窗口（近 7 天）与默认 Top 10，行为与历史字段兼容。</p>
     */
    public Map<String, Object> getStatistics() {
        return getStatistics(DEFAULT_TREND_DAYS, DEFAULT_TOP_N);
    }

    /**
     * 获取错误统计（历史字段全部保留 + 新增聚合视图）。
     *
     * <p><b>聚合口径（2026-10-04 新增）</b>：用户已定「聚合只在查询/统计侧做，不改 JSONL 写入格式」——
     * 磁盘上原始记录依旧逐条落盘、逐条可查，聚合仅体现在本方法返回的视图里。</p>
     * <ul>
     *   <li>{@code levelDistribution}：近 {@code trendDays} 天（含今天）errors+reports 的 level 分布；</li>
     *   <li>{@code trend}：近 {@code trendDays} 天按天计数（无数据的日期补 {@code total=0}，
     *       便于前端画连续趋势，不必自己补洞）；</li>
     *   <li>{@code topErrors}：同指纹聚合 Top {@code topN}，**同一指纹只出一条代表 + 出现次数 +
     *       首末时间**，解决「同错逐条刷屏」（指纹规则见 {@link #fingerprintOf(ErrorLogEntry)}）；</li>
     *   <li>{@code aggregation}：本次聚合的口径元信息（窗口天数 / 实际扫描条数 / 是否触顶 / 指纹规则），
     *       让前端能如实解释「为什么 total 看起来偏小」。</li>
     * </ul>
     *
     * @param trendDays 趋势窗口天数（≤0 用默认 7，上限 30）
     * @param topN      同错聚合返回条数（≤0 用默认 10，上限 100）
     */
    public Map<String, Object> getStatistics(int trendDays, int topN) {
        Map<String, Object> stats = new HashMap<>();
        stats.put("enabled", enabled);
        stats.put("logDirectory", logDirPath != null ? logDirPath.toAbsolutePath().toString() : null);
        stats.put("reportsDirectory", reportsDirPath != null ? reportsDirPath.toAbsolutePath().toString() : null);
        stats.put("inMemoryCount", inMemoryRing.size());
        stats.put("writeErrorCount", writeErrorCount.get());

        // 当天文件大小/条数：errors 与 reports 分别给（保持 todayFileSize/todayEntryCount 旧字段不变）
        putTodayFileStats(stats, logDirPath, "today");
        putTodayFileStats(stats, reportsDirPath, "reportsToday");

        stats.put("logFiles", listJsonlFiles(logDirPath, 30));
        stats.put("reportFiles", listJsonlFiles(reportsDirPath, 30));

        // ── 聚合视图（近 N 天） ──
        int days = trendDays <= 0 ? DEFAULT_TREND_DAYS : Math.min(trendDays, MAX_TREND_DAYS);
        int top = topN <= 0 ? DEFAULT_TOP_N : Math.min(topN, MAX_TOP_N);

        LocalDate today = LocalDate.now();
        LocalDate from = today.minusDays(days - 1L);
        List<ErrorLogEntry> window = scanRange(from, today);

        stats.put("trendDays", days);
        stats.put("levelDistribution", buildLevelDistribution(window));
        stats.put("trend", buildTrend(window, from, days));
        stats.put("topErrors", buildTopErrors(window, top));
        stats.put("aggregation", Map.<String, Object>of(
                "days", days,
                "scannedEntries", window.size(),
                "truncated", window.size() >= MAX_SCAN_ENTRIES,
                "fingerprintRule", "sha256(type + 归一化message + 栈首帧) 取前 16 位；"
                        + "归一化去掉时间戳/UUID/十六进制/引号值/数字并压缩空白"
        ));

        return stats;
    }

    // ==================== 内部方法 ====================

    /**
     * 入队一条日志：置时间戳/ID、进内存环、按落点进对应缓冲队列。
     *
     * @param external true=外部上报（reports），false=后端自身异常（errors）
     */
    private void enqueue(ErrorLogEntry entry, boolean external) {
        if (!enabled) return;

        entry.setTimestamp(entry.getTimestamp() != null ? entry.getTimestamp() : new Date());
        if (entry.getId() == null) {
            entry.setId(UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        }

        // 加入内存环形缓冲区（errors / reports 共用，供 /recent 覆盖两目录）
        synchronized (inMemoryRing) {
            inMemoryRing.addLast(entry);
            if (inMemoryRing.size() > MAX_IN_MEMORY_ERRORS) {
                inMemoryRing.removeFirst();
            }
        }

        // 加入对应写入缓冲区
        ConcurrentLinkedQueue<ErrorLogEntry> queue = external ? reportBuffer : errorBuffer;
        queue.add(entry);

        // 缓冲区达到阈值立即刷新
        if (queue.size() >= BUFFER_FLUSH_SIZE) {
            flushQueue(external);
        }
    }

    /**
     * 外部上报匿名剥离：递归删除身份/凭据字段，客户端传了也不落盘。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> sanitizeForAnonymous(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return source;
        }
        Map<String, Object> clean = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : source.entrySet()) {
            String key = e.getKey();
            if (key == null || isSensitiveKey(key)) {
                continue; // 身份/凭据字段整条剥离
            }
            Object value = e.getValue();
            if (value instanceof Map) {
                clean.put(key, sanitizeForAnonymous((Map<String, Object>) value));
            } else if (value instanceof List) {
                clean.put(key, sanitizeAnonymousList((List<Object>) value));
            } else {
                clean.put(key, value);
            }
        }
        return clean;
    }

    @SuppressWarnings("unchecked")
    private List<Object> sanitizeAnonymousList(List<Object> source) {
        List<Object> clean = new ArrayList<>(source.size());
        for (Object item : source) {
            if (item instanceof Map) {
                clean.add(sanitizeForAnonymous((Map<String, Object>) item));
            } else if (item instanceof List) {
                clean.add(sanitizeAnonymousList((List<Object>) item));
            } else {
                clean.add(item);
            }
        }
        return clean;
    }

    /** 归一化键名后判断是否为需剥离的身份/凭据字段（忽略大小写与 _ / -）。 */
    private boolean isSensitiveKey(String key) {
        String normalized = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        return ANONYMOUS_STRIP_KEYS.contains(normalized);
    }

    /** 解析为绝对规范路径并建目录，同时打一次日志（相对路径会明确提示）。 */
    private Path resolveAndCreate(String configured, String label) throws IOException {
        Path relativeOrAbsolute = Paths.get(configured);
        boolean relative = !relativeOrAbsolute.isAbsolute();
        Path abs = relativeOrAbsolute.toAbsolutePath().normalize();
        Files.createDirectories(abs);
        if (relative) {
            log.warn("[ErrorLogService] {}目录配置为相对路径 {}，按 JVM 工作目录 {} 解析为 {}；"
                            + "建议通过 app.log.root 配置绝对路径（生产应为 /app/log）",
                    label, configured, System.getProperty("user.dir"), abs);
        } else {
            log.info("[ErrorLogService] {}目录: {}", label, abs);
        }
        return abs;
    }

    /**
     * 按 UTF-8 读取错误日志；遇到历史遗留的非 UTF-8 文件则回退 GB18030 重读。
     *
     * <p>为什么需要回退：2026-09-29 之前本类用 `new FileWriter(file)` 写入，
     * 编码是**平台默认**（本机 Windows = GBK）；而读取侧默认按 UTF-8 解码
     * ⇒ 老文件（如 2026-09-29 当天那份）用 UTF-8 读会抛 {@link MalformedInputException}。
     * 直接换成「只按 UTF-8 读」会把历史日志变成读不出来的死文件，故保留回退。</p>
     */
    private List<String> readAllLinesTolerant(Path file) throws IOException {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (MalformedInputException e) {
            log.warn("[ErrorLogService] {} 不是 UTF-8（2026-09-29 之前的文件为平台默认编码），改用 GB18030 重读",
                    file.getFileName());
            return Files.readAllLines(file, Charset.forName("GB18030"));
        }
    }

    /**
     * 把 2026-09-29 之前用**平台默认编码**（本机 = GBK）写出来的当天日志文件就地转成 UTF-8。
     *
     * <p>为什么必须先转：写入侧已固定 UTF-8，若直接往 GBK 老文件里追加，同一个文件会变成
     * 「前半 GBK、后半 UTF-8」—— 读取侧不论按哪种编码解都有一半是乱码，而且**不会报错**
     * （比读不出来更糟）。转换后当天文件统一 UTF-8。</p>
     *
     * <p>历史日期（09-26~09-28）的老文件不做批量转换，由
     * {@link #readAllLinesTolerant} 读取时按 GB18030 回退兜住。</p>
     *
     * <p>errors 与 reports 两个目录都走这里，转码逻辑不丢。</p>
     */
    private void transcodeLegacyFileToUtf8(Path file) {
        if (!Files.exists(file)) {
            return;
        }
        try {
            Files.readAllLines(file, StandardCharsets.UTF_8);
            return; // 能按 UTF-8 读通（含空文件）⇒ 无需转换
        } catch (MalformedInputException notUtf8) {
            // 落到下面转换
        } catch (IOException e) {
            log.warn("[ErrorLogService] 校验 {} 编码失败: {}", file.getFileName(), e.getMessage());
            return;
        }
        try {
            List<String> lines = Files.readAllLines(file, Charset.forName("GB18030"));
            Files.write(file, lines, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            log.warn("[ErrorLogService] {} 原为平台默认编码（GBK），已就地转为 UTF-8（{} 行）",
                    file.getFileName(), lines.size());
        } catch (IOException e) {
            log.error("[ErrorLogService] 转换 {} 编码失败，将按原样追加（可能产生混合编码）: {}",
                    file.getFileName(), e.getMessage());
        }
    }

    /**
     * 打开（或切换）当天日志文件。
     *
     * @param external true=reports，false=errors
     */
    private synchronized void openDailyFile(boolean external, LocalDate date) {
        Path dir = external ? reportsDirPath : logDirPath;
        String dateStr = date.format(DATE_FMT);
        PrintWriter current = external ? reportWriter : errorWriter;
        String currentStr = external ? reportDateStr : errorDateStr;
        if (dateStr.equals(currentStr) && current != null) {
            return; // 已打开当天文件
        }

        closeWriter(external);

        try {
            Path filePath = dir.resolve(dateStr + ".jsonl");
            boolean isNew = !Files.exists(filePath);
            // ⚠️ 必须显式 UTF-8：原实现用 `new FileWriter(file)`，写的是**平台默认编码**
            //（本机 Windows ⇒ GBK），而读取侧 `Files.readAllLines(path)` 默认按 **UTF-8** 解码
            // ⇒ 写读编码不一致，MalformedInputException 又被 catch 吞掉，
            //「查看错误日志 / 统计」在本机**静默失效**（返回空 / todayEntryCount=-1）。
            // 2026-09-29 实修。
            // 追加前先把遗留的老编码文件转成 UTF-8，否则同一个文件会「半 GBK 半 UTF-8」。
            transcodeLegacyFileToUtf8(filePath);
            PrintWriter writer = new PrintWriter(Files.newBufferedWriter(filePath, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND));
            if (external) {
                reportWriter = writer;
                reportDateStr = dateStr;
            } else {
                errorWriter = writer;
                errorDateStr = dateStr;
            }
            log.debug("[ErrorLogService] 打开{}日志文件: {} (新文件: {}, 编码: UTF-8)",
                    external ? "上报" : "异常", filePath, isNew);
        } catch (IOException e) {
            log.error("[ErrorLogService] 打开日志文件失败: {}", e.getMessage());
        }
    }

    private synchronized void flushBuffer() {
        flushQueue(false);
        flushQueue(true);
    }

    /**
     * 刷新指定落点的缓冲区。
     *
     * @param external true=上报队列，false=自身异常队列
     */
    private synchronized void flushQueue(boolean external) {
        ConcurrentLinkedQueue<ErrorLogEntry> queue = external ? reportBuffer : errorBuffer;
        PrintWriter writer = external ? reportWriter : errorWriter;
        String currentStr = external ? reportDateStr : errorDateStr;

        if (queue.isEmpty() || writer == null) return;

        // 检查是否需要切换日期文件
        String today = LocalDate.now().format(DATE_FMT);
        if (!today.equals(currentStr)) {
            openDailyFile(external, LocalDate.now());
            writer = external ? reportWriter : errorWriter;
            if (writer == null) return;
        }

        List<ErrorLogEntry> batch = new ArrayList<>();
        ErrorLogEntry entry;
        while ((entry = queue.poll()) != null && batch.size() < BUFFER_FLUSH_SIZE) {
            batch.add(entry);
        }

        if (batch.isEmpty()) return;

        try {
            for (ErrorLogEntry e : batch) {
                String json = objectMapper.writeValueAsString(e);
                writer.println(json);
            }
            writer.flush();
        } catch (IOException e) {
            writeErrorCount.incrementAndGet();
            log.error("[ErrorLogService] 写入错误日志失败: {}", e.getMessage());
        }
    }

    private synchronized void closeWriter(boolean external) {
        PrintWriter writer = external ? reportWriter : errorWriter;
        if (writer != null) {
            writer.flush();
            writer.close();
            if (external) {
                reportWriter = null;
                reportDateStr = null;
            } else {
                errorWriter = null;
                errorDateStr = null;
            }
        }
    }

    /**
     * 从单个目录收集某一天中**所有**匹配的日志条目（不再命中 limit 提前退出）。
     *
     * <p>为什么改为全量收集：/query 要给出准确 total、/statistics 要做同错聚合，
     * 都要求扫完数据而不是「够 limit 就停」。上限由 {@link #MAX_SCAN_ENTRIES} 兜底，
     * 到顶后多读一行即返回（配合调用方置 truncated）。</p>
     */
    private void collectFromDir(Path dir, String fileName, String level, String source,
                                String keyword, List<ErrorLogEntry> results) {
        if (dir == null || results.size() >= MAX_SCAN_ENTRIES) return;
        Path filePath = dir.resolve(fileName);
        if (!Files.exists(filePath)) return;
        try {
            // 必须流式读：MAX_SCAN_ENTRIES 的承诺是「到顶即停」，而 readAllLines 会先把
            // 整个文件读进内存 —— 某天文件异常膨胀时，上限根本拦不住（可能直接 OOM）。
            try (Stream<String> lines = Files.lines(filePath, StandardCharsets.UTF_8)) {
                collectLines(lines.iterator(), level, source, keyword, results);
            }
        } catch (UncheckedIOException e) {
            if (!(e.getCause() instanceof MalformedInputException)) {
                log.warn("[ErrorLogService] 读取错误日志失败: {}@{} —— {}", fileName, dir, e.getMessage());
                return;
            }
            // 2026-09-29 之前的文件是平台默认编码（GBK），UTF-8 流式解码会失败；
            // 这类历史文件数量有限，回退整读并容忍另一种编码。
            try {
                collectLines(readAllLinesTolerant(filePath).iterator(), level, source, keyword, results);
            } catch (IOException ex) {
                log.warn("[ErrorLogService] 读取错误日志失败: {}@{} —— {}", fileName, dir, ex.getMessage());
            }
        } catch (IOException e) {
            // ⚠️ 原先这里是 `catch (IOException ignored) {}`：文件读不出来也照样返回空列表，
            // 调用方完全看不出「空」是「真没错误」还是「读失败」。2026-09-29 改为留痕。
            log.warn("[ErrorLogService] 读取错误日志失败: {}@{} —— {}", fileName, dir, e.getMessage());
        }
    }

    private void collectLines(Iterator<String> lines, String level, String source,
                              String keyword, List<ErrorLogEntry> results) {
        while (lines.hasNext()) {
            if (results.size() >= MAX_SCAN_ENTRIES) return;
            String line = lines.next();
            if (line == null || line.isBlank()) continue;
            try {
                ErrorLogEntry entry = objectMapper.readValue(line, ErrorLogEntry.class);
                if (matchesFilter(entry, level, source) && matchesKeyword(entry, keyword)) {
                    results.add(entry);
                }
            } catch (Exception ignored) {
                // 单行解析失败（半截行 / 字段类型变更）跳过即可
            }
        }
    }

    /** 扫描 [startDate, endDate] 区间内 errors+reports 的全部条目（供统计聚合用），上限 MAX_SCAN_ENTRIES。 */
    private List<ErrorLogEntry> scanRange(LocalDate startDate, LocalDate endDate) {
        List<ErrorLogEntry> all = new ArrayList<>();
        if (!enabled) return all;
        LocalDate current = startDate;
        while (!current.isAfter(endDate)) {
            String fileName = current.format(DATE_FMT) + ".jsonl";
            collectFromDir(logDirPath, fileName, null, null, null, all);
            collectFromDir(reportsDirPath, fileName, null, null, null, all);
            if (all.size() >= MAX_SCAN_ENTRIES) break;
            current = current.plusDays(1);
        }
        return all;
    }

    /** 把某目录当天文件的大小/条数写入统计（prefix 为空 = 旧字段名）。 */
    private void putTodayFileStats(Map<String, Object> stats, Path dir, String prefix) {
        String sizeKey = "today".equals(prefix) ? "todayFileSize" : prefix + "FileSize";
        String countKey = "today".equals(prefix) ? "todayEntryCount" : prefix + "EntryCount";
        if (dir == null) {
            stats.put(sizeKey, 0);
            stats.put(countKey, 0);
            return;
        }
        try {
            Path todayFile = dir.resolve(LocalDate.now().format(DATE_FMT) + ".jsonl");
            if (Files.exists(todayFile)) {
                stats.put(sizeKey, Files.size(todayFile));
                // 流式计数：统计接口不该为了一个数字把当天整个文件读进堆内存
                stats.put(countKey, countLinesTolerant(todayFile));
            } else {
                stats.put(sizeKey, 0);
                stats.put(countKey, 0);
            }
        } catch (IOException e) {
            // 原来只塞个 -1 就完事，调用方看到 -1 也不知道为什么；把原因一起留下
            log.warn("[ErrorLogService] 统计当天错误日志失败: {} —— {}", dir, e.getMessage());
            stats.put(sizeKey, -1);
        }
    }

    /** 流式统计行数；历史 GBK 文件回退整读（与 collectFromDir 同一套兼容口径）。 */
    private long countLinesTolerant(Path file) throws IOException {
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            return lines.count();
        } catch (UncheckedIOException e) {
            if (e.getCause() instanceof MalformedInputException) {
                return readAllLinesTolerant(file).size();
            }
            // 调用方（putTodayFileStats）只捕获 IOException；这里把运行时包装还原成
            // 受检异常，避免统计接口因一次读失败直接 500。
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IOException(e);
        }
    }

    /** 列出目录下最近的 jsonl 文件名。 */
    private List<String> listJsonlFiles(Path dir, int max) {
        if (dir == null) return Collections.emptyList();
        try (Stream<Path> paths = Files.list(dir)) {
            return paths
                    .filter(p -> p.toString().endsWith(".jsonl"))
                    .map(p -> p.getFileName().toString())
                    .sorted(Comparator.reverseOrder())
                    .limit(max)
                    .collect(Collectors.toList());
        } catch (IOException e) {
            log.warn("[ErrorLogService] 列出日志文件失败: {} —— {}", dir, e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 清理超过指定天数的旧日志（errors 与 reports 两个目录都清）
     */
    private void cleanupOldLogs() {
        log.debug("[ErrorLogService] 清理 {} 天前的旧日志...", cleanupDays);
        cleanupDir(logDirPath);
        cleanupDir(reportsDirPath);
    }

    private void cleanupDir(Path dir) {
        if (dir == null) return;
        LocalDate cutoff = LocalDate.now().minusDays(cleanupDays);
        try (Stream<Path> paths = Files.list(dir)) {
            paths.filter(p -> p.toString().endsWith(".jsonl"))
                    .forEach(p -> {
                        try {
                            String fileName = p.getFileName().toString();
                            String dateStr = fileName.replace(".jsonl", "");
                            LocalDate fileDate = LocalDate.parse(dateStr, DATE_FMT);
                            if (fileDate.isBefore(cutoff)) {
                                Files.delete(p);
                                log.info("[ErrorLogService] 删除旧日志: {}@{}", fileName, dir.getFileName());
                            }
                        } catch (Exception ignored) {
                        }
                    });
        } catch (IOException e) {
            log.warn("[ErrorLogService] 清理旧日志失败: {} —— {}", dir, e.getMessage());
        }
    }

    private boolean matchesFilter(ErrorLogEntry entry, String level, String source) {
        if (level != null && !level.isEmpty() && !level.equalsIgnoreCase(entry.getLevel())) {
            return false;
        }
        if (source != null && !source.isEmpty() && !source.equalsIgnoreCase(entry.getSource())) {
            return false;
        }
        return true;
    }

    /** 关键字过滤：匹配 message / type / stackTrace（大小写不敏感的子串匹配），空关键字恒真。 */
    private boolean matchesKeyword(ErrorLogEntry entry, String keyword) {
        if (keyword == null || keyword.isBlank()) return true;
        String kw = keyword.trim().toLowerCase(Locale.ROOT);
        return containsIgnoreCase(entry.getMessage(), kw)
                || containsIgnoreCase(entry.getType(), kw)
                || containsIgnoreCase(entry.getStackTrace(), kw);
    }

    private boolean containsIgnoreCase(String text, String lowerKeyword) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }

    // ==================== 聚合辅助（level 分布 / 趋势 / 同错 Top N） ====================

    /** level 分布：null/空级别归入 UNKNOWN，键统一大写。 */
    private Map<String, Long> buildLevelDistribution(List<ErrorLogEntry> entries) {
        Map<String, Long> dist = new LinkedHashMap<>();
        for (ErrorLogEntry e : entries) {
            dist.merge(normalizeLevel(e.getLevel()), 1L, Long::sum);
        }
        return dist;
    }

    /**
     * 按天趋势：返回窗口内**每一天**一条，无数据的日期补 total=0，
     * 避免前端为了画连续趋势自己补洞时口径不一（例如把周末当成没有数据源）。
     */
    private List<Map<String, Object>> buildTrend(List<ErrorLogEntry> entries, LocalDate from, int days) {
        // 先按「日期 → level → 条数」聚合
        Map<String, Map<String, Long>> byDate = new HashMap<>();
        for (ErrorLogEntry e : entries) {
            LocalDate date = entryDate(e);
            if (date == null) continue; // 无时间戳的条目无法归入某天，跳过（正常不会出现）
            byDate.computeIfAbsent(date.format(DATE_FMT), k -> new LinkedHashMap<>())
                    .merge(normalizeLevel(e.getLevel()), 1L, Long::sum);
        }

        List<Map<String, Object>> trend = new ArrayList<>(days);
        for (int i = 0; i < days; i++) {
            String date = from.plusDays(i).format(DATE_FMT);
            Map<String, Long> levels = byDate.getOrDefault(date, Collections.emptyMap());
            long total = levels.values().stream().mapToLong(Long::longValue).sum();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", date);
            point.put("total", total);
            point.put("levels", levels);
            trend.add(point);
        }
        return trend;
    }

    /**
     * 同错聚合 Top N：按 {@link #fingerprintOf(ErrorLogEntry)} 分组，
     * 同一指纹只保留一条代表 + 出现次数 + 首末时间（解决「同错逐条刷屏」）。
     * 排序：次数降序 → 最近出现时间降序。
     */
    private List<Map<String, Object>> buildTopErrors(List<ErrorLogEntry> entries, int topN) {
        Map<String, ErrorAggregate> aggregates = new LinkedHashMap<>();
        for (ErrorLogEntry e : entries) {
            aggregates.computeIfAbsent(fingerprintOf(e), ErrorAggregate::new).accept(e);
        }
        return aggregates.entrySet().stream()
                .sorted((a, b) -> {
                    int byCount = Long.compare(b.getValue().count, a.getValue().count);
                    if (byCount != 0) return byCount;
                    long ta = a.getValue().lastMillis;
                    long tb = b.getValue().lastMillis;
                    return Long.compare(tb, ta);
                })
                .limit(topN)
                .map(en -> en.getValue().toMap())
                .collect(Collectors.toList());
    }

    /** 取条目所属日期（按 JVM 默认时区，与「按天分文件」的本地日期口径一致）。 */
    private LocalDate entryDate(ErrorLogEntry entry) {
        if (entry.getTimestamp() == null) return null;
        return entry.getTimestamp().toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
    }

    private String normalizeLevel(String level) {
        return (level == null || level.isBlank()) ? "UNKNOWN" : level.toUpperCase(Locale.ROOT);
    }

    /**
     * 计算「同错指纹」。
     *
     * <p><b>口径</b>：{@code sha256(type + \u0001 + 归一化message + \u0001 + 栈首帧)} 取前 16 位十六进制。
     * 三段用不可见分隔符拼接，避免「type 结尾 + message 开头」跨段拼出歧义串。</p>
     *
     * <p><b>为什么要归一化 message</b>：同一种错误每次触发时消息里常带着会变的值
     * （时间戳、请求 ID、订单号、耗时），不归一化就会把「同一错误」拆成成百上千条，
     * 聚合视图失去意义。归一化只管**参与指纹计算**，不改写入磁盘的原始 message。</p>
     *
     * <p><b>为什么带 type 与栈首帧</b>：不同异常类可能抛出相似消息（如多处的 "null"）；
     * 而同一个异常类 + 同一条消息可能来自完全不同的代码位置。type + 栈首帧能把
     * 「跨类型误合并」与「同消息不同位置误合并」两个方向都收住。</p>
     *
     * <p><b>为什么用哈希而非原文当键</b>：归一化后的消息可能很长（栈/上下文），
     * 直接当 Map key 占用大且暴露原文；哈希定长、便于前端当 row-key。</p>
     *
     * <p>注意：栈首帧优先取 Java 风格的 {@code at ...} 行；浏览器栈若为
     * Firefox/Safari 的 {@code fn@url:line:col} 格式则取不到帧，此时指纹退化为
     * type + 归一化 message —— 仍是稳定口径，只是粒度略粗。</p>
     */
    private String fingerprintOf(ErrorLogEntry entry) {
        String material = normalizeForFingerprint(entry.getType())
                + '\u0001' + normalizeForFingerprint(entry.getMessage())
                + '\u0001' + normalizeForFingerprint(firstStackFrame(entry.getStackTrace()));
        return sha256Hex(material).substring(0, 16);
    }

    /**
     * 指纹归一化规则（顺序敏感，先替换「更具体、含数字」的模式，再统一替换纯数字）。
     *
     * <ol>
     *   <li>转小写；</li>
     *   <li>ISO 日期/时间 → {@code <ts>}（如 2026-10-04T12:30:45.123Z、2026-10-04 12:30:45、2026-10-04）；</li>
     *   <li>UUID → {@code <uuid>}；</li>
     *   <li>十六进制字面量 → {@code <hex>}；</li>
     *   <li>单/双引号包裹的值 → {@code <str>}；</li>
     *   <li>剩余连续数字 → {@code <n>}（覆盖自增 ID、端口、耗时、行号、计数）；</li>
     *   <li>连续空白压成单空格并 trim；</li>
     *   <li>截断到 {@link #FP_TEXT_MAX_LEN} 字符。</li>
     * </ol>
     *
     * <p>顺序依据：若先做第 6 步，UUID 里的数字会被拆成 {@code <n>-<n>-...}，
     * 不同 UUID 归一化后虽然相同（仍可合并），但会丢失「这里是 UUID」的语义，
     * 也让规则更难读；先做 2/3/4/5 能让替换结果可读且稳定。</p>
     */
    private String normalizeForFingerprint(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.toLowerCase(Locale.ROOT);
        s = FP_ISO_TIME.matcher(s).replaceAll("<ts>");
        s = FP_UUID.matcher(s).replaceAll("<uuid>");
        s = FP_HEX.matcher(s).replaceAll("<hex>");
        s = FP_QUOTED.matcher(s).replaceAll("<str>");
        s = FP_NUMBER.matcher(s).replaceAll("<n>");
        s = FP_WHITESPACE.matcher(s).replaceAll(" ").trim();
        if (s.length() > FP_TEXT_MAX_LEN) {
            s = s.substring(0, FP_TEXT_MAX_LEN);
        }
        return s;
    }

    /** 取栈里的第一帧（Java 风格 {@code at ...} 行）；取不到返回空串。 */
    private String firstStackFrame(String stackTrace) {
        if (stackTrace == null || stackTrace.isBlank()) return "";
        for (String line : stackTrace.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("at ")) {
                return trimmed;
            }
        }
        return "";
    }

    /** SHA-256 十六进制（小写）。SHA-256 为 JDK 必备算法，兜底分支仅为不把异常抛穿调用方。 */
    private String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    /**
     * 同一指纹的聚合桶：累积次数、首末时间，并挑一条「代表条目」。
     * 代表条目选取优先级：带堆栈的优先（展开行能看到更多信息）；
     * 同等条件下取**最近出现**的那条（代表值更贴近当前故障现场）。
     */
    private static final class ErrorAggregate {
        private static final long NO_TIME = Long.MIN_VALUE;
        private final String fingerprint;
        private String type;
        private String message;
        private String level;
        private String source;
        private String sampleId;
        private long count;
        private long firstMillis = Long.MAX_VALUE;
        private long lastMillis = NO_TIME;
        private long sampleMillis = NO_TIME;
        private Date firstTime;
        private Date lastTime;
        private boolean hasStack;

        ErrorAggregate(String fingerprint) {
            this.fingerprint = fingerprint;
        }

        void accept(ErrorLogEntry entry) {
            count++;
            Date ts = entry.getTimestamp();
            long millis = ts == null ? NO_TIME : ts.getTime();
            if (ts != null) {
                if (millis < firstMillis) {
                    firstMillis = millis;
                    firstTime = ts;
                }
                if (millis > lastMillis) {
                    lastMillis = millis;
                    lastTime = ts;
                }
            }

            boolean stack = entry.getStackTrace() != null && !entry.getStackTrace().isBlank();
            boolean better;
            if (sampleId == null) {
                better = true;
            } else if (stack != hasStack) {
                better = stack;               // 带堆栈的优先
            } else {
                better = millis > sampleMillis; // 同等条件下取最近出现的那条
            }
            if (better) {
                type = entry.getType();
                message = entry.getMessage();
                level = entry.getLevel();
                source = entry.getSource();
                sampleId = entry.getId();
                sampleMillis = millis;
                hasStack = stack;
            }
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("fingerprint", fingerprint);
            map.put("type", type);
            map.put("message", message == null ? null
                    : (message.length() <= AGG_MESSAGE_MAX_LEN ? message
                    : message.substring(0, AGG_MESSAGE_MAX_LEN) + "…"));
            map.put("level", level);
            map.put("source", source);
            map.put("count", count);
            map.put("firstTime", firstTime);
            map.put("lastTime", lastTime);
            map.put("sampleId", sampleId);
            return map;
        }
    }

    // ==================== DTO ====================

    /**
     * /query 返回结构：records + total + page + pageSize（+ truncated）。
     *
     * <p><b>兼容性说明</b>：旧版 /query 返回裸 {@code List<ErrorLogEntry>}（扁平数组、无总数，
     * 前端只能本地分页）。为支持服务端分页与 total，改为本结构。
     * 全仓唯一消费方是前端错误日志页（已同步改造），无其他调用方，故直接切换而非新开端点。</p>
     */
    @Data
    public static class ErrorLogQueryResult {
        /** 当前页条目 */
        private List<ErrorLogEntry> records;
        /** 命中总条数 */
        private long total;
        /** 当前页码（从 1 开始） */
        private int page;
        /** 每页大小 */
        private int pageSize;
        /** 扫描达到上限时为 true，此时 total 是已扫描条数（下限），页面应如实提示 */
        private boolean truncated;

        public ErrorLogQueryResult(List<ErrorLogEntry> records, long total, int page, int pageSize) {
            this.records = records;
            this.total = total;
            this.page = page;
            this.pageSize = pageSize;
        }
    }

    private String getStackTraceAsString(Throwable throwable) {
        StringBuilder sb = new StringBuilder();
        sb.append(throwable.toString()).append("\n");
        for (StackTraceElement element : throwable.getStackTrace()) {
            sb.append("\tat ").append(element.toString()).append("\n");
        }
        if (throwable.getCause() != null) {
            sb.append("Caused by: ").append(getStackTraceAsString(throwable.getCause()));
        }
        return sb.toString();
    }
}
