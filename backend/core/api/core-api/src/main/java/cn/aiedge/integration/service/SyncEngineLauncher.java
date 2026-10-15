package cn.aiedge.integration.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 同步引擎的**热启动**：引擎不在就把它拉起来，而不是让人去重启整套系统。
 *
 * <p>用户口径（2026-10-15）：「以后出现这个问题就要重启系统吗？不能热启动吗」——
 * 同步引擎是后端能力的一部分，不该要求人记着去 `python main.py`，
 * 更不该因为"引擎没起"就让人以为整套系统坏了。</p>
 *
 * <h3>它做什么</h3>
 * <ol>
 *   <li>先探活（{@code GET /health}，2 秒超时）；在跑就直接放行；</li>
 *   <li>不在跑 → 在 {@code sync-engine.home} 目录下 spawn {@code python main.py}；</li>
 *   <li>轮询探活直到就绪（上限见 {@code sync-engine.start-timeout-seconds}）。</li>
 * </ol>
 *
 * <h3>三个刻意的取舍</h3>
 * <ul>
 *   <li><b>拉起来就不管它的生死</b>：引擎是独立常驻进程，后端重启**不该**把它带走 ——
 *       否则"后端重启 ⇒ 引擎被杀 ⇒ 再拉起"会变成每次重启都抖一下，而且把引擎和业务后端的
 *       生命周期绑死会引出"谁先谁后"的一堆问题。</li>
 *   <li><b>单飞 + 冷却</b>：并发请求只有一个人真正去拉；拉起失败后 {@value #RETRY_COOLDOWN_MS}ms
 *       内不再重试 —— 否则每次点同步都 spawn 一个必然失败的进程，把日志刷爆。</li>
 *   <li><b>拉不起来不抛异常</b>：返回 false，由调用方给业务提示。热启动是**尽力而为**的便利，
 *       不该把"引擎起不来"升级成 500。</li>
 * </ul>
 */
@Slf4j
@Component
public class SyncEngineLauncher {

    /** 拉起失败后的冷却窗口：避免每次请求都 spawn 一个注定失败的进程 */
    private static final long RETRY_COOLDOWN_MS = 30_000L;

    @Value("${sync-engine.api-url:http://127.0.0.1:9800}")
    private String apiUrl;

    /** 引擎所在目录（热启动时的工作目录）。留空则**不做热启动**，只探活并如实报告 */
    @Value("${sync-engine.home:}")
    private String engineHome;

    @Value("${sync-engine.python:python}")
    private String pythonCmd;

    @Value("${sync-engine.auto-start:true}")
    private boolean autoStart;

    @Value("${sync-engine.start-timeout-seconds:60}")
    private int startTimeoutSeconds;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    /** 单飞：并发请求只由一个人负责拉起 */
    private final AtomicBoolean launching = new AtomicBoolean(false);

    /** 上次拉起尝试的时间（配合冷却窗口） */
    private volatile long lastAttemptAt = 0L;

    /**
     * 确保引擎在跑；不在就热启动。
     *
     * @return 引擎就绪返回 true；探活不通且（未配置热启动 / 拉起失败 / 超时）返回 false
     */
    public boolean ensureRunning() {
        if (isHealthy()) {
            return true;
        }
        if (!autoStart || engineHome == null || engineHome.isBlank()) {
            log.warn("同步引擎不可达，且未启用热启动（sync-engine.home 为空或 auto-start=false）");
            return false;
        }
        if (System.currentTimeMillis() - lastAttemptAt < RETRY_COOLDOWN_MS) {
            log.warn("同步引擎仍不可达，且在拉起冷却期内（{}s），本次不再尝试", RETRY_COOLDOWN_MS / 1000);
            return false;
        }
        if (!launching.compareAndSet(false, true)) {
            // 别的请求正在拉：等它出结果即可，别跟着再起一个
            log.info("另一请求正在拉起同步引擎，等待就绪…");
            return waitUntilHealthy();
        }
        lastAttemptAt = System.currentTimeMillis();
        try {
            spawnEngine();
            return waitUntilHealthy();
        } finally {
            launching.set(false);
        }
    }

    /**
     * **优雅停止**引擎（"用完了就停"）。
     *
     * <p>用户口径（2026-10-15）：「外链同步不是大部分时间都使用，使用的时候要能启动，
     * 使用结束要能停止」—— 所以必须有一条**正常的下车通道**，而不是只能 kill 进程
     * （kill 会留下跑了一半的作业和半截状态）。</p>
     *
     * <p>走引擎的 {@code POST /api/sync/shutdown}：由它自己收尾（关调度器、断连接池）。
     * 引擎已不在跑时视为"已经停了"，返回 true。</p>
     */
    public boolean shutdown() {
        if (!isHealthy()) {
            log.info("同步引擎本就不在运行，无需停止");
            return true;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/shutdown"))
                    // 引擎是"延迟 0.5s 再退"，给它留够响应时间
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            boolean ok = response.statusCode() == 200;
            if (ok) {
                log.warn("已请求同步引擎优雅停止: {}", apiUrl);
            } else {
                log.warn("请求停止同步引擎返回 HTTP {}: {}", response.statusCode(), response.body());
            }
            return ok;
        } catch (Exception e) {
            log.error("请求停止同步引擎失败: {}", e.getMessage());
            return false;
        }
    }

    /** 引擎健康检查（2 秒超时，够短，不会拖累请求） */
    public boolean isHealthy() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/health"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    /** 拉起引擎进程（**不接管它的生命**，见类注释的取舍说明） */
    private void spawnEngine() {
        File home = new File(engineHome);
        if (!home.isDirectory()) {
            log.error("同步引擎目录不存在，无法热启动: {}", engineHome);
            return;
        }
        try {
            log.warn("同步引擎不在运行，正在热启动: {} {} (cwd={})", pythonCmd, "main.py", engineHome);
            ProcessBuilder pb = new ProcessBuilder(pythonCmd, "main.py");
            pb.directory(home);
            pb.redirectErrorStream(true);
            // 输出落到文件而不是管道：**管道没人读会把子进程写阻塞**，
            // 引擎日志量不小，一旦阻塞它就会卡死在那里，表现成"起了但一直不可达"。
            File logFile = new File(home, "logs/engine-stdout.log");
            File parent = logFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                log.warn("引擎日志目录建不出来，改写到引擎目录下: {}", parent);
                logFile = new File(home, "engine-stdout.log");
            }
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile));
            pb.start();
        } catch (Exception e) {
            log.error("同步引擎热启动失败: {}", e.getMessage(), e);
        }
    }

    /** 轮询等待引擎就绪 */
    private boolean waitUntilHealthy() {
        long deadline = System.currentTimeMillis() + startTimeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (isHealthy()) {
                log.info("同步引擎已就绪: {}", apiUrl);
                return true;
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        log.error("同步引擎热启动超时（{}s 内未就绪），请检查 {} 下能否手动运行 {} main.py",
                startTimeoutSeconds, engineHome, pythonCmd);
        return false;
    }
}
