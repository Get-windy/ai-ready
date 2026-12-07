package cn.aiedge.integration.service;

import cn.aiedge.common.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 *   <li><b>引擎的生命周期跟随系统平台</b>：后端定期给引擎发**心跳**；后端一停，心跳就断，
 *       引擎自己的看门狗会据此**自行退出**（用户口径 2026-10-15：「外链同步如果系统平台停止了，
 *       这个外链同步也停止，不能让外链同步成为孤儿黑灯进程」）。
 *       —— 本类最初写的是"拉起来就不管它的生死"，那会留下**孤儿进程**（平台都没了，
 *       它还在后台连外部平台拉数据），已按此口径改掉。</li>
 *   <li><b>单飞 + 冷却</b>：并发请求只有一个人真正去拉；拉起失败后 {@value #RETRY_COOLDOWN_MS}ms
 *       内不再重试 —— 否则每次点同步都 spawn 一个必然失败的进程，把日志刷爆。</li>
 *   <li><b>拉不起来不抛异常</b>：返回 false，由调用方给业务提示。热启动是**尽力而为**的便利，
 *       不该把"引擎起不来"升级成 500。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SyncEngineLauncher {

    /** 执行端持久化（production / onprem） */
    private final SyncEngineModeService modeService;

    /** 拉起失败后的冷却窗口：避免每次请求都 spawn 一个注定失败的进程 */
    private static final long RETRY_COOLDOWN_MS = 30_000L;

    /**
     * 在 HTTP 请求线程里**最多**等引擎就绪的秒数。
     *
     * <p>必须远小于前端 30s 的 axios 超时：引擎冷启动/假死恢复慢的时候，宁可让接口
     * 快速返回「引擎不可用」，也不要拖着请求直到前端报 `timeout of 30000ms exceeded`
     * ——那会把"引擎有问题"伪装成"整个接口挂了"（2026-10-29 实报）。</p>
     */
    private static final int MAX_WAIT_IN_REQUEST_SECONDS = 10;

    @Value("${sync-engine.api-url:http://127.0.0.1:9800}")
    private String apiUrl;

    /** 引擎所在目录（热启动时的工作目录）。留空则**不做热启动**，只探活并如实报告 */
    @Value("${sync-engine.home:}")
    private String engineHome;

    @Value("${sync-engine.python:python}")
    private String pythonCmd;

    @Value("${sync-engine.auto-start:true}")
    private boolean autoStart;

    /**
     * 方案 B：远程控制代理地址（本地节点的 supervisor，例如 {@code http://172.17.0.1:9801}）。
     *
     * <p>为空或 {@code control-enabled=false} 时保持原来的"本机热启动"逻辑。
     * 远程节点模式下生产机没有引擎目录，必须靠这个地址启停本地容器。</p>
     */
    @Value("${sync-engine.control-url:}")
    private String controlUrl;

    /** 控制代理共享令牌（请求头 {@code X-Control-Token}）。 */
    @Value("${sync-engine.control-token:}")
    private String controlToken;

    /** 是否启用远程控制代理启停本地节点。 */
    @Value("${sync-engine.control-enabled:false}")
    private boolean controlEnabled;

    // ── 双执行端配置 ──
    // production = 生产 compose 里的 sync-engine；onprem = 本地节点（经 SSH 隧道）。
    // 两个 profile 各自有 api-url / control-url；control-token 共用一把。
    @Value("${sync-engine.production.api-url:}")
    private String productionApiUrl;

    @Value("${sync-engine.production.control-url:}")
    private String productionControlUrl;

    @Value("${sync-engine.production.control-enabled:false}")
    private boolean productionControlEnabled;

    @Value("${sync-engine.onprem.api-url:}")
    private String onpremApiUrl;

    @Value("${sync-engine.onprem.control-url:}")
    private String onpremControlUrl;

    @Value("${sync-engine.onprem.control-enabled:false}")
    private boolean onpremControlEnabled;

    /** 当前生效的执行端（production / onprem） */
    private volatile String activeMode = SyncEngineModeService.PRODUCTION;

    /** 启动时保存的 production profile 默认值，切回 production 时恢复 */
    private boolean defaultAutoStart;
    private String defaultEngineHome;

    @Value("${sync-engine.start-timeout-seconds:60}")
    private int startTimeoutSeconds;

    /**
     * 启动时读取持久化的执行端并应用。读不到（老库未迁移/表缺失）回落 production，
     * 保持改造前行为 —— 一个设置项读不到不该让整个外链同步不可用。
     */
    @PostConstruct
    void initModeProfiles() {
        defaultAutoStart = autoStart;
        defaultEngineHome = engineHome;
        String mode;
        try {
            mode = modeService.getMode();
        } catch (Exception e) {
            log.warn("读取同步引擎执行端失败，回落 production: {}", e.getMessage());
            mode = SyncEngineModeService.PRODUCTION;
        }
        activeMode = SyncEngineModeService.normalize(mode);
        applyMode(activeMode);
    }

    /**
     * 当前执行端的状态（前端切换条与排障用）。
     */
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", activeMode);
        out.put("modeLabel", SyncEngineModeService.ONPREM.equals(activeMode) ? "本地端" : "生产端");
        out.put("running", isHealthy());
        out.put("apiUrl", apiUrl);
        out.put("controlEnabled", controlEnabled);
        out.put("controlUrl", controlEnabled ? controlUrl : "");
        out.put("modes", List.of(
                Map.of("value", SyncEngineModeService.PRODUCTION, "label", "生产端"),
                Map.of("value", SyncEngineModeService.ONPREM, "label", "本地端")));
        return out;
    }

    /**
     * 切换执行端：**先停当前引擎，再切 profile**，不自动启动目标端。
     *
     * <p>为什么不顺手启动：切换请求要走「停引擎 + 停容器」，再启动远端容器并等健康，
     * 很容易超过前端 30s 超时。让用户切换后再点一次「启动同步」，语义也更清楚：
     * 「切换」只负责换执行端，「启动/停止」负责生命周期。</p>
     */
    public synchronized Map<String, Object> switchMode(String mode, Long userId) {
        if (!SyncEngineModeService.isValid(mode)) {
            throw BusinessException.badRequest("执行端只能是 production（生产端）或 onprem（本地端）");
        }
        String target = SyncEngineModeService.normalize(mode);
        if (target.equals(activeMode)) {
            return status();
        }
        if (SyncEngineModeService.ONPREM.equals(target)) {
            if (onpremApiUrl == null || onpremApiUrl.isBlank()) {
                throw BusinessException.badRequest("未配置本地端 API 地址（sync-engine.onprem.api-url）");
            }
            if (onpremControlEnabled && (onpremControlUrl == null || onpremControlUrl.isBlank())) {
                throw BusinessException.badRequest("未配置本地端控制代理地址（sync-engine.onprem.control-url）");
            }
        }
        boolean wasRunning = isHealthy();
        // 即使引擎探活失败，只要启用了控制代理也要让当前容器停掉（可能只是卡死）。
        // 停不住就取消切换 —— 两个引擎同时活着比"切换失败"危险得多。
        if (wasRunning || controlEnabled) {
            if (!shutdown()) {
                throw BusinessException.internalError(
                        "当前执行端停止失败，已取消切换；请重试或检查控制代理");
            }
        }
        modeService.setMode(target, userId);
        activeMode = target;
        applyMode(target);
        Map<String, Object> result = status();
        result.put("success", true);
        result.put("message", "已切换到"
                + (SyncEngineModeService.ONPREM.equals(target) ? "本地端" : "生产端")
                + "，请点击「启动同步」");
        return result;
    }

    /** 把 profile 的 API/控制参数套到当前生效字段上；切换只有这里改字段。 */
    private synchronized void applyMode(String mode) {
        if (SyncEngineModeService.ONPREM.equals(mode)) {
            if (onpremApiUrl != null && !onpremApiUrl.isBlank()) {
                apiUrl = onpremApiUrl.trim();
            }
            controlUrl = onpremControlUrl;
            controlEnabled = onpremControlEnabled;
            // 远程节点：生产机没有引擎目录，绝不能走本机 spawn
            autoStart = false;
            engineHome = "";
        } else {
            if (productionApiUrl != null && !productionApiUrl.isBlank()) {
                apiUrl = productionApiUrl.trim();
            }
            controlUrl = productionControlUrl;
            controlEnabled = productionControlEnabled;
            autoStart = defaultAutoStart;
            engineHome = defaultEngineHome;
        }
        log.warn("同步引擎执行端已应用: mode={} api={} controlEnabled={} controlUrl={}",
                mode, apiUrl, controlEnabled, controlUrl);
    }

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    /** 解析引擎返回的 JSON（目前只有 setRate 用得上） */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 单飞：并发请求只由一个人负责拉起 */
    private final AtomicBoolean launching = new AtomicBoolean(false);

    /** 心跳线程是否已启动（单飞） */
    private final AtomicBoolean heartbeatStarted = new AtomicBoolean(false);

    /**
     * 确保**心跳线程在跑**：定期向**引擎**声明「平台还活着」。
     *
     * <p>引擎侧有个看门狗（`main.py` 的 `backend_watchdog`）：一旦收到过心跳，
     * 就进入"受管模式"，心跳断超过阈值（默认 90s）它**自行退出** ——
     * 这正是用户要的"系统平台停了，外链同步也停，不留孤儿黑灯进程"。</p>
     *
     * <p>反之，**手动** `python main.py` 起的引擎从没收到过心跳，看门狗不管它（调试需要它活着）。</p>
     */
    private void ensureHeartbeat() {
        if (!heartbeatStarted.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(this::heartbeatLoop, "sync-engine-heartbeat");
        thread.setDaemon(true);
        thread.start();
    }

    /** 心跳循环：每 30 秒一次。发不出去（引擎不在/网络抖动）都正常，下一轮再试 */
    private void heartbeatLoop() {
        while (true) {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(apiUrl + "/api/sync/heartbeat"))
                        .timeout(Duration.ofSeconds(5))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build();
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (Exception e) {
                // 引擎不在或网络抖动：忽略，下一轮再试
            }
            try {
                Thread.sleep(30_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** 上次拉起尝试的时间（配合冷却窗口） */
    private volatile long lastAttemptAt = 0L;

    /**
     * 确保引擎在跑；不在就热启动。
     *
     * @return 引擎就绪返回 true；探活不通且（未配置热启动 / 拉起失败 / 超时）返回 false
     */
    public boolean ensureRunning() {
        // 不管引擎在不在，先确保**心跳在发** —— 这是"平台停了、引擎也停"的前提（用户口径 2026-10-15）
        ensureHeartbeat();
        if (isHealthy()) {
            return true;
        }

        // ── 方案 B：先让本地控制代理拉起容器 ──
        // 远程节点模式下 auto-start=false、生产机没有引擎目录；本机热启动这段
        // 不能用于远程节点，否则会在被风控的出口 IP 上又起一个引擎。
        if (controlEnabled) {
            if (System.currentTimeMillis() - lastAttemptAt < RETRY_COOLDOWN_MS) {
                log.warn("远程同步节点仍不可达，且在拉起冷却期内（{}s），本次不再尝试",
                        RETRY_COOLDOWN_MS / 1000);
                return false;
            }
            if (!launching.compareAndSet(false, true)) {
                log.info("另一请求正在拉起远程同步节点，等待就绪…");
                return waitUntilHealthy(waitSeconds());
            }
            lastAttemptAt = System.currentTimeMillis();
            try {
                if (callControl("start")) {
                    return waitUntilHealthy(waitSeconds());
                }
            } finally {
                launching.set(false);
            }
            log.warn("远程同步节点启动失败，继续检查本机热启动配置（通常应为 auto-start=false）");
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
            return waitUntilHealthy(waitSeconds());
        }
        // 端口有人监听但 /health 不通 ⇒ 旧进程假死（事件循环卡死）。
        // 这时再 spawn 只会多一个抢不到端口的空壳进程（2026-10-29 实报：堆了 4 个 python）。
        if (isPortOpen()) {
            log.error("同步引擎端口可连接但 /health 无响应（进程可能已卡死），本次不再拉起: {}", apiUrl);
            return false;
        }
        lastAttemptAt = System.currentTimeMillis();
        try {
            spawnEngine();
            return waitUntilHealthy(waitSeconds());
        } finally {
            launching.set(false);
        }
    }

    /** 请求线程愿意等待的秒数：受配置项约束，但绝不超过 {@value #MAX_WAIT_IN_REQUEST_SECONDS}s */
    private int waitSeconds() {
        return Math.min(Math.max(startTimeoutSeconds, 1), MAX_WAIT_IN_REQUEST_SECONDS);
    }

    /**
     * 端口是否有人监听（只看 TCP 可连接，不看 /health）。
     *
     * <p>用来区分两种"引擎没起来"：<b>没进程</b> ⇒ 应该热启动；
     * <b>有进程但假死</b> ⇒ 再 spawn 也没用，必须如实上报，由看门狗/人工回收。</p>
     */
    private boolean isPortOpen() {
        try {
            URI uri = URI.create(apiUrl);
            String host = uri.getHost() == null ? "127.0.0.1" : uri.getHost();
            int port = uri.getPort() > 0 ? uri.getPort() : 80;
            try (java.net.Socket socket = new java.net.Socket()) {
                socket.connect(new java.net.InetSocketAddress(host, port), 500);
                return true;
            }
        } catch (Exception e) {
            return false;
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
        boolean engineStopped = !isHealthy();
        if (engineStopped) {
            log.info("同步引擎本就不在运行，无需停止");
        } else {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(apiUrl + "/api/sync/shutdown"))
                        // 引擎是"延迟 0.5s 再退"，给它留够响应时间
                        .timeout(Duration.ofSeconds(10))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build();
                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                engineStopped = response.statusCode() == 200;
                if (engineStopped) {
                    log.warn("已请求同步引擎优雅停止: {}", apiUrl);
                } else {
                    log.warn("请求停止同步引擎返回 HTTP {}: {}", response.statusCode(), response.body());
                }
            } catch (Exception e) {
                log.error("请求停止同步引擎失败: {}", e.getMessage());
            }
        }

        // 远程节点：引擎退出后还必须让控制代理停掉容器，否则 restart 策略/守护会把
        // 进程再拉起来。控制 stop 是幂等的（容器已停也返回成功）。
        boolean controlStopped = false;
        if (controlEnabled) {
            controlStopped = callControl("stop");
            if (!controlStopped) {
                // 引擎进程退了，但容器可能被 restart 策略/守护拉回来。不能对调用方
                // 谎报"已停止" —— 切换执行端时那会导致两个引擎同时活着。
                log.warn("远程同步节点控制 stop 失败（引擎退出={}）", engineStopped);
                return false;
            }
        }
        return engineStopped || controlStopped;
    }

    /**
     * 调本地控制代理的固定动作（start / stop）。
     *
     * <p>只允许这两个动作，URL 来自配置，不接受调用方传命令 —— 控制代理是本地
     * Docker 的"小门"，不能被当成任意命令执行入口。</p>
     */
    private boolean callControl(String action) {
        if (!controlEnabled) {
            return false;
        }
        if (controlUrl == null || controlUrl.isBlank()) {
            log.warn("已启用 sync-engine.control-enabled，但 sync-engine.control-url 为空");
            return false;
        }
        try {
            String base = controlUrl.endsWith("/")
                    ? controlUrl.substring(0, controlUrl.length() - 1) : controlUrl;
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/" + action))
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.noBody());
            if (controlToken != null && !controlToken.isBlank()) {
                builder.header("X-Control-Token", controlToken);
            }
            HttpResponse<String> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofString());
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            if (ok) {
                log.warn("远程同步节点控制 {} 成功: {}", action, base);
            } else {
                log.warn("远程同步节点控制 {} 返回 HTTP {}: {}",
                        action, response.statusCode(), response.body());
            }
            return ok;
        } catch (Exception e) {
            log.error("远程同步节点控制 {} 失败: {}", action, e.getMessage());
            return false;
        }
    }

    /**
     * **运行时**调整引擎的对外请求速率（请求/秒）。
     *
     * <p>用户口径（2026-10-15）：「可以动态么！」—— 速率是看对方脸色调的，
     * 而这条反馈只能来自跑的过程中；要重启引擎才生效，等于逼人为了调速中断同步。</p>
     *
     * @return 引擎返回的原始结果；引擎不可达或参数被拒时返回 {@code success=false}
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> setRate(double rps) {
        try {
            String json = "{\"rps\": " + rps + "}";
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/rate"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return objectMapper.readValue(response.body(), Map.class);
        } catch (Exception e) {
            log.warn("调整同步速率失败: {}", e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达：" + e.getMessage());
        }
    }

    /**
     * 触发**基础资料**同步（可只刷指定项；整档时默认增量，跳过最近已成功的项）。
     *
     * <p>基础资料整档要几分钟，因此固定走引擎的**异步模式**（{@code async=true}）：
     * HTTP 只确认"已受理"，进度与结果看「同步历史」里的 {@code master:<kind>} 行。</p>
     *
     * @param kinds       只刷这些资料项（如 {@code goods} / {@code customer}）；
     *                    {@code null}/空 = 按引擎的 {@code MASTER_ORDER} 整档
     * @param incremental 整档时是否跳过最近已成功同步的项；显式 kinds 时无意义
     *                    （用户点名要刷，就必须真刷）
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> triggerMaster(Long configId, List<String> kinds, boolean incremental) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            body.put("async", true);
            body.put("incremental", incremental);
            if (kinds != null && !kinds.isEmpty()) {
                body.put("kinds", kinds);
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/master"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return objectMapper.readValue(response.body(), Map.class);
        } catch (Exception e) {
            log.warn("触发基础资料同步失败: {}", e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达：" + e.getMessage());
        }
    }

    /**
     * **本地补齐**业务表状态（不访问源系统、不重拉）。
     *
     * <p>引擎用 `sync_records` 里保存的原始列表行 JSON 重放最新映射，只 UPDATE 不一致的
     * `status`。用于映射修好后的存量回填 —— 用户口径 2026-10-18：
     * 「只补上遗漏，避免重复大批量导入」。</p>
     *
     * <p><b>安全闸门（2026-10-19）</b>：只回写「同步后本地没改过」的行 ——
     * 业务表 status 必须仍等于 `sync_records.mapped_status`。本地审核/审批/作废改过的行
     * 会被跳过；老数据没有基线也默认跳过。本接口不暴露 `allow_unverified`，
     * 上线后始终走安全模式。</p>
     *
     * <p>20 万行级别可能要跑几分钟，所以超时给足；调用方（页面按钮）需要 loading。</p>
     *
     * @param billType 只补这一种单据（如 "905"）；null/空 = 该配置下所有已登记状态机的类型
     * @param dryRun   true 只统计、不写库
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> repairStatus(Long configId, String billType, boolean dryRun) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            body.put("dry_run", dryRun);
            if (billType != null && !billType.isBlank()) {
                body.put("bill_type", billType.trim());
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/repair"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofMinutes(15))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return objectMapper.readValue(response.body(), Map.class);
        } catch (Exception e) {
            log.warn("本地补齐状态失败: {}", e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达或补齐超时：" + e.getMessage());
        }
    }

    /**
     * **「更新」**——先补本地遗漏，再增量拉新数据（不是全量重拉）。
     *
     * <p>引擎侧两步：① 用 `sync_records` 原始 JSON 重放最新映射，修本地 status 等遗漏；
     * ② 对同一单据类型跑增量同步，只拉水位之后的新增/变更。用户口径 2026-10-18：
     * 「更新补本地数据遗漏和新数据」「这种应该叫更新，不是全量同步」。</p>
     *
     * <p>本地补齐可能跑几分钟（20 万行），所以超时给足；增量拉取由引擎后台执行，
     * 这里只拿 jobId。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> updateBillType(Long configId, String billType) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            body.put("bill_type", billType);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/update"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofMinutes(15))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return objectMapper.readValue(response.body(), Map.class);
        } catch (Exception e) {
            log.warn("更新失败: {}", e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达或更新超时：" + e.getMessage());
        }
    }

    /**
     * **「更新全部」**——对该配置下所有已启用单据类型逐类执行
     * 「补本地遗漏 + 增量拉新」，最后再跑基础资料增量；**不重灌历史**。
     *
     * <p>引擎侧异步执行、立即返回 jobId，所以这里超时不用给太长。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> updateAllBillTypes(Long configId) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/update-all"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofMinutes(2))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return objectMapper.readValue(response.body(), Map.class);
        } catch (Exception e) {
            log.warn("更新全部失败: {}", e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达：" + e.getMessage());
        }
    }

    /**
     * 查询引擎侧异步任务状态（`GET /api/sync/job/{jobId}`）。
     *
     * <p>「更新 / 更新全部」接口只返回 jobId，真正的执行在引擎后台。前端要靠这个
     * 判断**一轮同步是否结束**：status 从 running 变成 success / partial / failed，
     * 同时 progress 里能看到已处理到第几类单据。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getJob(String jobId) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/job/" + jobId))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return Map.of("success", false, "message", "任务不存在或引擎不可用");
            }
            return objectMapper.readValue(response.body(), Map.class);
        } catch (Exception e) {
            log.warn("查询同步任务失败: {}", e.getMessage());
            return Map.of("success", false, "message", "查询同步任务失败：" + e.getMessage());
        }
    }

    /**
     * 回读引擎的**运行期状态**（当前速率 / 是否已暂停）；读不到返回 {@code null}。
     *
     * <p>为什么必须有：页面上的「速率」输入框与「暂停/继续」按钮原先都写死初值、
     * 从不回读（`syncRps = ref(5)` / `syncPaused = ref(false)`），刷新一次就回到默认值。
     * 用户的观感是「我设的东西没了」（2026-10-16 实报：「修改以后应用，重新加载还是
     * 原来的硬编码速率」）；暂停那处更糟 —— 按钮文案由它决定，刷新后恒显示「暂停同步」，
     * <b>用户再也点不到「继续」</b>。</p>
     *
     * <p>读不到时返回 {@code null}，让调用方**保持现值/省略字段**；<b>绝不要回一个
     * 默认值</b> —— 那正好就是用户抱怨的「重新加载还是原来的硬编码速率」。</p>
     *
     * <p>超时给得短（2 秒，同 {@link #isHealthy()}）：它挂在「引擎状态」这类
     * 页面高频调用的接口上，不能因为引擎卡住把接口一起拖垮。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> engineState() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/state"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, Object> body = objectMapper.readValue(response.body(), Map.class);
            // 引擎是旧版本（没有这个读接口 → 405）或返回体不合预期：不算错，
            // 只是这次拿不到，别在日志里刷 warning
            return Boolean.TRUE.equals(body.get("success")) ? body : null;
        } catch (Exception e) {
            log.debug("读取同步引擎状态失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * **按配置**暂停 / 继续（{@code POST /api/sync/pause|resume}，body {@code {"config_id": N}}）。
     *
     * <p>与 {@link #setPaused(boolean)} 的区别：那个发的是**空体**，引擎按「全部配置」处理
     * ——「暂停一个租户等于暂停所有租户」。管理端按配置操作时，必须把 {@code config_id} 带上，
     * 引擎（{@code core/pause.py}）才会把停点收敛到这一条配置。</p>
     *
     * <p>响应结构沿用引擎给的 {@code success/paused/message}，另带 {@code scope}/{@code configId}
     * 两个说明位；引擎不可达时返回 {@code success=false} + 明确 message（绝不抛异常）。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> setPausedForConfig(Long configId, boolean paused) {
        String path = paused ? "/api/sync/pause" : "/api/sync/resume";
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + path))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
            if (response.statusCode() != 200) {
                log.warn("{}配置同步返回 HTTP {}: configId={} body={}",
                        paused ? "暂停" : "继续", response.statusCode(), configId, response.body());
            }
            return result;
        } catch (Exception e) {
            log.warn("{}配置同步失败: configId={} err={}", paused ? "暂停" : "继续", configId, e.getMessage());
            return Map.of("success", false,
                    "message", "同步引擎不可达，无法" + (paused ? "暂停" : "继续") + "该配置：" + e.getMessage());
        }
    }

    /**
     * **取消任务**（{@code POST /api/sync/cancel}，body {@code {"job_id": "..."}}）。
     *
     * <p>引擎侧直接把这次 {@code asyncio.Task} 停掉，作业记 {@code cancelled}；
     * 作业已经结束（success/partial/failed/cancelled/skipped）时引擎回 400，这里原样透传
     * {@code success/message}，让前端能把原因显示出来。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> cancelJob(String jobId) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("job_id", jobId);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/cancel"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
            if (response.statusCode() != 200) {
                // 400 = 作业已结束，没有可取消的任务；这不是「引擎坏了」，如实转述
                log.warn("取消同步任务返回 HTTP {}: jobId={} body={}",
                        response.statusCode(), jobId, response.body());
                Map<String, Object> out = new LinkedHashMap<>(result);
                out.putIfAbsent("success", false);
                return out;
            }
            log.warn("已请求取消同步任务: jobId={}", jobId);
            return result;
        } catch (Exception e) {
            log.warn("取消同步任务失败: jobId={} err={}", jobId, e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达，无法取消任务：" + e.getMessage());
        }
    }

    /**
     * **源端删除对账**（{@code POST /api/sync/reconcile-deleted}，只读 dry-run）。
     *
     * <p>引擎会逐类翻一遍源端单号全集，与本地 {@code sync_records.source_id} 求差集，
     * **只报告、绝不删改**；可能翻几百页，所以超时按「慢接口」给足。</p>
     *
     * @param billType 只对账这一类；{@code null}/空 = 按配置清单
     * @param maxPages 每类最多翻多少页（引擎默认 50）
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> reconcileDeleted(Long configId, String billType, Integer maxPages) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            if (billType != null && !billType.isBlank()) {
                body.put("bill_type", billType.trim());
            }
            if (maxPages != null && maxPages > 0) {
                body.put("max_pages", maxPages);
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/reconcile-deleted"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofMinutes(15))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
            if (response.statusCode() != 200) {
                log.warn("源端删除对账返回 HTTP {}: configId={} body={}",
                        response.statusCode(), configId, response.body());
                Map<String, Object> out = new LinkedHashMap<>(result);
                out.putIfAbsent("success", false);
                return out;
            }
            return result;
        } catch (Exception e) {
            log.warn("源端删除对账失败: configId={} err={}", configId, e.getMessage());
            return Map.of("success", false, "dryRun", true,
                    "message", "同步引擎不可达或对账超时：" + e.getMessage());
        }
    }

    /**
     * **本地回填**（{@code POST /api/sync/repair}）：用 {@code sync_records} 里的原始行 JSON
     * 重放最新映射，只回写不一致的列；**不访问源系统、不重拉**。
     *
     * <p>与 {@link #repairStatus(Long, String, boolean)} 的区别：这里把引擎支持的
     * {@code allow_unverified} 与 {@code columns}（列白名单）也透传出去 ——
     * 管理端要按列精修时，前端必须能指定列；缺省（{@code columns} 为空）时引擎按
     * {@code ["status"]} 处理，与旧行为一致。</p>
     *
     * <p>⚠️ {@code allowUnverified=true} 会绕过「只回写本地没改过的行」这道安全闸门，
     * 只允许在一次性存量补齐时由人显式勾选（见 {@code core/repair.py}）。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> repair(Long configId, String billType, boolean dryRun,
                                      boolean allowUnverified, List<String> columns) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            body.put("dry_run", dryRun);
            body.put("allow_unverified", allowUnverified);
            if (billType != null && !billType.isBlank()) {
                body.put("bill_type", billType.trim());
            }
            if (columns != null && !columns.isEmpty()) {
                body.put("columns", columns);
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/repair"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofMinutes(15))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
            if (response.statusCode() != 200) {
                log.warn("本地回填返回 HTTP {}: configId={} body={}",
                        response.statusCode(), configId, response.body());
                Map<String, Object> out = new LinkedHashMap<>(result);
                out.putIfAbsent("success", false);
                return out;
            }
            return result;
        } catch (Exception e) {
            log.warn("本地回填失败: configId={} err={}", configId, e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达或回填超时：" + e.getMessage());
        }
    }

    /**
     * 引擎**就绪快照**（{@code GET /health} 里的 {@code readiness}）。
     *
     * <p>引擎的 {@code /health} 是「liveness 为准、readiness 附加」：DB 挂掉 HTTP 仍是 200，
     * 但要靠 {@code readiness.db} 区分「进程活着」与「依赖是好的」。管理端据此展示
     * DB 连通性、待处理死信数、最老的 running 作业年龄。</p>
     *
     * <p>与 {@link #isHealthy()} 分开：那个只判 200，不解析响应；这里要把 body 读出来。
     * 超时同样给 2 秒 —— 它挂在页面状态栏上，不能因为引擎卡住把接口拖垮。</p>
     *
     * @return 引擎可达时返回 {@code /health} 的完整响应（含 {@code readiness}）；
     *         不可达返回 {@code reachable=false} + message（**不抛异常**，也不是 500）
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> readiness() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/health"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return Map.of("reachable", false,
                        "message", "同步引擎健康检查返回 HTTP " + response.statusCode());
            }
            Map<String, Object> body = objectMapper.readValue(response.body(), Map.class);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reachable", true);
            out.put("engineUrl", apiUrl);
            // 原有字段（status/version/mode/runningJobs）原样带出，便于对版本
            if (body.get("status") != null) {
                out.put("status", body.get("status"));
            }
            if (body.get("version") != null) {
                out.put("version", body.get("version"));
            }
            if (body.get("mode") != null) {
                out.put("mode", body.get("mode"));
            }
            if (body.get("runningJobs") != null) {
                out.put("runningJobs", body.get("runningJobs"));
            }
            Object readiness = body.get("readiness");
            if (readiness instanceof Map<?, ?> map) {
                out.put("readiness", map);
            } else {
                // 引擎是旧版本（没有 readiness）：如实说明，别假装 DB 正常
                out.put("readiness", null);
                out.put("message", "同步引擎版本较旧，未提供 readiness 明细（请升级引擎）");
            }
            return out;
        } catch (Exception e) {
            log.debug("读取同步引擎就绪状态失败: {}", e.getMessage());
            return Map.of("reachable", false, "engineUrl", apiUrl,
                    "message", "同步引擎不可达（" + apiUrl + "）：" + e.getMessage());
        }
    }

    /**
     * **核对总数**：让引擎对每个单据类型同时报「一次全量的源总数」「按年切片累加的总数」
     * 「本地实际落库行数」，三者互相对账（用户口径 2026-10-15：爬虫核实完整性的基本功）。
     *
     * <p>⚠️ 这个动作会逐类型 × 逐年打源系统，**比一次同步还多请求**，所以超时给足。</p>
     *
     * @param billTypes **只核这些单据类型**（同步历史行内「核对总数」用它 —— 只核用户点的那一条，
     *                  而不是把 28 类逐类 × 逐年全打一遍；null/空 = 按配置的清单核）。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> verifyCounts(Long configId, List<String> billTypes) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            if (billTypes != null && !billTypes.isEmpty()) {
                body.put("bill_types", billTypes);
            }
            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/verify"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofMinutes(10))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return objectMapper.readValue(response.body(), Map.class);
        } catch (Exception e) {
            log.warn("核对总数失败: {}", e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达或核对超时：" + e.getMessage());
        }
    }

    /**
     * **暂停 / 继续**同步（`paused=true` 暂停）。
     *
     * <p>用户口径（2026-10-15，两句话合起来才完整）：</p>
     * <ol>
     *   <li>「把当前正在同步的单据**完整同步并走完所有流程**，但**剩下的记录以后就不再同步**」
     *       ⇒ 停点在<b>页边界</b>，一页里所有单据（含明细、图片、业务表写入）都处理完才停，
     *       不会撂下半个单据；本次到此为止。</li>
     *   <li>「要**记录暂停点信息**…**保证重启以后续传**」
     *       ⇒ 进度落库，<b>重启后点「立即同步」从暂停点接着跑</b>。</li>
     * </ol>
     * <p>合起来：暂停 = 优雅停车 + 记断点 —— 这正是"重启应用加载新代码"的正确姿势：
     * 不留假的"执行中"，重启后一条「立即同步」就接着来。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> setPaused(boolean paused) {
        String path = paused ? "/api/sync/pause" : "/api/sync/resume";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + path))
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return objectMapper.readValue(response.body(), Map.class);
        } catch (Exception e) {
            log.warn("{}同步失败: {}", paused ? "暂停" : "继续", e.getMessage());
            return Map.of("success", false, "message", "同步引擎不可达：" + e.getMessage());
        }
    }

    // ==================== 资料（主数据）删除对账 / 按编码软删 ====================
    // 与上面「单据删除」一族并存、互不影响：单据走 /deletion/soft-delete（按 source_ids），
    // 资料走 /master-deletion/*（按 kind + codes）。表名与「kind → 表」映射都在引擎侧
    // （只有它知道 biz_goods / biz_party 这些），Java 侧只做载荷归一与兜底。

    /**
     * **资料删除对账**（转发引擎 {@code POST /api/sync/master-deletion/scan}，只读）。
     *
     * <p>回答「源端有、本地没有」的资料编码：商品/客户/供应商等档案在对方系统被删，
     * 拉取式同步发现不了 —— 本地照旧拿它算库存与往来。本接口**只报告、绝不删改**，
     * 差异必须先人工确认（「看不见」还可能是权限收窄、分页截断）。</p>
     *
     * <p>超时按「慢接口」给足（引擎要逐类翻完源端档案 + 查本地），与 reconcileDeleted 同口径。</p>
     *
     * @param configId 同步配置（必须由调用方先做租户归属校验）
     * @param kinds    只对账这些资料类型；{@code null}/空 = 引擎按其默认清单
     * @return 引擎回执 {@code {success, results:[{kind, sourceCount, localCount, missingCount,
     *         missingSample, truncated, error}]}}；引擎不可达时 {@code success=false} + message
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> scanMasterDeletion(Long configId, List<String> kinds) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            if (kinds != null && !kinds.isEmpty()) {
                body.put("kinds", kinds);
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/master-deletion/scan"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofMinutes(15))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
            if (response.statusCode() != 200) {
                log.warn("资料删除对账返回 HTTP {}: configId={} body={}",
                        response.statusCode(), configId, response.body());
                Map<String, Object> out = new LinkedHashMap<>(result);
                out.putIfAbsent("success", false);
                out.putIfAbsent("message", "同步引擎返回异常：HTTP " + response.statusCode());
                return out;
            }
            return result;
        } catch (Exception e) {
            log.warn("资料删除对账失败: configId={} err={}", configId, e.getMessage());
            // 不把异常堆栈/内部类名回给前端：只给一句人话 + 引擎地址
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("success", false);
            out.put("results", List.of());
            out.put("message", "同步引擎不可达，无法执行资料删除对账（引擎是独立服务，见 backend/sync-engine）");
            return out;
        }
    }

    /**
     * **资料按编码软删**（转发引擎 {@code POST /api/sync/master-deletion/soft-delete}）。
     *
     * <p>语义是「只按你列出的编码软删，不会删除整个类型」—— 调用方必须给出 {@code kind} 与
     * {@code codes}；{@code codes} 为空时引擎不做任何事（本方法也不发请求）。</p>
     *
     * <p>两段式与单据软删一致：{@code dry_run} 由调用方决定（缺省 true），
     * 真删必须带 {@code confirm=MASTER_SOFT_DELETE}。</p>
     *
     * @param actor   操作人显示名（审计留快照）
     * @param dryRun  true = 只统计匹配/影响行数
     * @param confirm 真删确认词（dry_run=false 时必须为 {@code MASTER_SOFT_DELETE}）
     * @return 引擎回执 {@code {success, auditId, requested, matched, affected, dryRun, dropped}}
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> softDeleteMaster(Long configId, String kind, List<String> codes,
                                                String actor, boolean dryRun, String confirm) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            body.put("kind", kind);
            body.put("codes", codes);
            if (actor != null && !actor.isBlank()) {
                body.put("actor", actor);
            }
            body.put("dry_run", dryRun);
            if (confirm != null && !confirm.isBlank()) {
                body.put("confirm", confirm);
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/sync/master-deletion/soft-delete"))
                    .header("Content-Type", "application/json")
                    // 软删是按编码逐条标记，最多几百条，正常秒级；给 10 分钟防脏数据拖住
                    .timeout(Duration.ofMinutes(10))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
            if (response.statusCode() != 200) {
                log.warn("资料软删返回 HTTP {}: configId={} kind={} body={}",
                        response.statusCode(), configId, kind, response.body());
                Map<String, Object> out = new LinkedHashMap<>(result);
                out.putIfAbsent("success", false);
                out.putIfAbsent("message", "同步引擎返回异常：HTTP " + response.statusCode());
                return out;
            }
            log.warn("资料软删请求: configId={} kind={} codes={} dryRun={}", configId, kind, codes.size(), dryRun);
            return result;
        } catch (Exception e) {
            log.error("资料软删失败（同步引擎不可达 / 返回异常）: configId={} kind={} err={}",
                    configId, kind, e.getMessage());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("success", false);
            out.put("dryRun", dryRun);
            out.put("requested", codes == null ? 0 : codes.size());
            out.put("matched", 0);
            out.put("affected", 0);
            out.put("message", "同步引擎不可达，无法执行资料软删（引擎是独立服务，见 backend/sync-engine）");
            return out;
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

    /** 轮询等待引擎就绪（最多等 {@code seconds} 秒，由调用方保证小于前端超时） */
    private boolean waitUntilHealthy(int seconds) {
        long deadline = System.currentTimeMillis() + seconds * 1000L;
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
                seconds, engineHome, pythonCmd);
        return false;
    }
}
