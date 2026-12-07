package cn.aiedge.integration.service;

import cn.aiedge.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外链同步的**本地中转（本地代理）开关**。
 *
 * <h3>为什么需要它</h3>
 * <p>外链平台按**出口 IP** 限流 / 白名单。同步引擎跑在容器里时，容器出网 IP 与「已在平台
 * 备案的那个 IP」不一致，于是同步被拒。解法是在用户本地机器上起一个 Docker 中转（7890），
 * 让引擎的出网流量经它走一遍。本服务只负责把「开 / 关」这个意图**落到库里**。</p>
 *
 * <h3>为什么开启前要先探测 7890</h3>
 * <p>开关写进库后，引擎每 5 秒就会读到并**立刻切换出网方式**。如果中转当时没起，
 * 引擎的每一次外链请求都会连不上，用户看到的是「同步全面失败」，而界面上那个开关却
 * 显示「已开启」—— 排查方向会被彻底带偏。所以在落库之前先用一次 1 秒的 TCP connect
 * 验证「服务端到 proxy_url 的 host:port 确实通」，不通就直接拒绝并给出可执行的提示
 * （去把本地 Docker 中转和隧道起起来），而不是让库里的开关和现实脱节。</p>
 *
 * <p>注意探测的**视角限制**：探测的是「服务端（Java 应用所在主机）能否连上该地址」，
 * 不等于「用户浏览器那台机器能不能连上」。这也是本表保留 {@code client_ip} 的原因 ——
 * 出问题时能回答「当时是哪台机器开的」。</p>
 *
 * <h3>边界</h3>
 * <p>本服务**不调用引擎 HTTP 接口**：引擎自己轮询这张表，Java 侧只管配置。
 * 少一条同步链路，就少一处「Java 以为切了、引擎其实没收到」的不一致。</p>
 *
 * @author AI-Ready Team
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SyncRelayService {

    /** 单行表的固定主键（表上有 CHECK (id = 1) 约束） */
    private static final int ROW_ID = 1;

    /** proxy_url 缺省值：与引擎侧硬编码的默认值保持一致（Docker 桥网关上宿主机） */
    private static final String DEFAULT_PROXY_URL = "http://172.17.0.1:7890";

    /** TCP 探测超时（毫秒）。1 秒够用：本地 / 同网段中转要么秒通要么就是没起 */
    private static final int PROBE_TIMEOUT_MS = 1000;

    private static final String SELECT_SQL =
            "SELECT enabled, proxy_url, client_ip FROM sync_relay_config WHERE id = ?";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 当前开关状态（前端进页面就调这个）。
     *
     * @return {@code enabled / proxyUrl / reachable / clientIp}；
     *         行不存在时按「关闭 + 默认地址 + 不可达」返回，不抛异常
     */
    public Map<String, Object> status() {
        Boolean enabled = Boolean.FALSE;
        String proxyUrl = DEFAULT_PROXY_URL;
        String clientIp = null;

        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(SELECT_SQL, ROW_ID);
            if (!rows.isEmpty()) {
                Map<String, Object> row = rows.get(0);
                Object rawEnabled = row.get("enabled");
                enabled = rawEnabled instanceof Boolean ? (Boolean) rawEnabled : Boolean.FALSE;
                String rawUrl = asText(row.get("proxy_url"));
                // 库里被清成空串时也回退默认值，避免前端显示一个空白代理地址
                proxyUrl = rawUrl.isEmpty() ? DEFAULT_PROXY_URL : rawUrl;
                clientIp = asTextOrNull(row.get("client_ip"));
            }
        } catch (Exception e) {
            // 表还没建 / 库抖动时，状态接口本身不该 500：前端只需要知道「现在是关的」
            log.warn("[sync-relay] 读取中转配置失败，按默认关闭返回: {}", e.getMessage());
        }

        return buildStatus(enabled, proxyUrl, clientIp);
    }

    /**
     * 开启 / 关闭本地中转。
     *
     * <p>开启时**先探测再落库**（理由见类注释）；关闭不需要探测 —— 关掉是「回到直连」，
     * 直连是否可用不取决于中转，强行探测只会让用户在急着关掉时被挡住。</p>
     *
     * @param enabled  目标状态
     * @param clientIp 触发本次操作的客户端 IP（可空）
     * @param userId   操作人（可空：接口用 Sa-Token 登录态取，非必填语境下允许缺）
     * @return 写入后的最新状态（与 {@link #status()} 同结构，前端可直接刷新）
     */
    public Map<String, Object> setEnabled(boolean enabled, String clientIp, Long userId) {
        String proxyUrl = DEFAULT_PROXY_URL;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(SELECT_SQL, ROW_ID);
        if (!rows.isEmpty()) {
            String rawUrl = asText(rows.get(0).get("proxy_url"));
            proxyUrl = rawUrl.isEmpty() ? DEFAULT_PROXY_URL : rawUrl;
        }

        if (enabled) {
            // 探测失败必须拦住：开关一旦写进库，引擎 5 秒内就会真的改走出网方式
            if (!probe(proxyUrl)) {
                throw BusinessException.badRequest(
                        "未检测到本地中转服务：服务端 7890 不可达，请先启动本地 Docker 中转并检查隧道");
            }
        }

        int updated = jdbcTemplate.update(
                "UPDATE sync_relay_config SET enabled = ?, client_ip = ?, updated_by = ?, updated_at = now() WHERE id = ?",
                enabled, clientIp, userId, ROW_ID);
        if (updated == 0) {
            // 单行种子行缺失（历史库未执行迁移）：补一行，不让开关静默失效
            log.warn("[sync-relay] 单行配置不存在，补种一行（enabled={}）", enabled);
            jdbcTemplate.update(
                    "INSERT INTO sync_relay_config (id, enabled, proxy_url, client_ip, updated_by, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, now()) ON CONFLICT (id) DO NOTHING",
                    ROW_ID, enabled, proxyUrl, clientIp, userId);
        }

        log.info("[sync-relay] 本地中转开关已设置为 {}（proxyUrl={}, clientIp={}, userId={}）",
                enabled, proxyUrl, clientIp, userId);
        return buildStatus(enabled, proxyUrl, clientIp);
    }

    // ==================== 内部 ====================

    /** 组装状态回执；键顺序固定，便于前端与日志对照 */
    private Map<String, Object> buildStatus(boolean enabled, String proxyUrl, String clientIp) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("enabled", enabled);
        map.put("proxyUrl", proxyUrl);
        map.put("reachable", probe(proxyUrl));
        map.put("clientIp", clientIp);
        return map;
    }

    /**
     * 对 proxyUrl 的 host:port 做一次 TCP connect。
     *
     * <p>任何解析 / 连接异常都只折算成 {@code false}：探测是「辅助信息」，
     * 不能因为它本身出错（地址写歪了、DNS 挂了）就往接口上抛 500。</p>
     */
    private boolean probe(String proxyUrl) {
        String host;
        int port;
        try {
            URI uri = URI.create(proxyUrl == null ? "" : proxyUrl.trim());
            host = uri.getHost();
            port = uri.getPort();
            if (host == null || host.isEmpty()) {
                return false;
            }
            // 未显式写端口时按协议取默认端口（http=80 / https=443）
            if (port <= 0) {
                port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            }
        } catch (Exception e) {
            log.debug("[sync-relay] proxy_url 无法解析: {} ({})", proxyUrl, e.getMessage());
            return false;
        }

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), PROBE_TIMEOUT_MS);
            return true;
        } catch (Exception e) {
            log.debug("[sync-relay] 中转不可达 {}:{} —— {}", host, port, e.getMessage());
            return false;
        }
    }

    /** 取文本，null 视为空串 */
    private String asText(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** 取文本，空串归一为 null（避免前端拿到 "" 当成真实 IP） */
    private String asTextOrNull(Object value) {
        String text = asText(value).trim();
        return text.isEmpty() ? null : text;
    }
}
