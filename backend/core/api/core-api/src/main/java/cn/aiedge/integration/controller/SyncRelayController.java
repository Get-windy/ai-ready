package cn.aiedge.integration.controller;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.integration.service.SyncRelayService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 外链同步页的「本地中转同步」开关。
 *
 * <h3>它到底在切什么</h3>
 * <p>外链平台按出口 IP 白名单 / 限流，而同步引擎跑在容器里出网 IP 对不上，于是要在
 * 本地机器起一个 Docker 中转（7890），让引擎的出网流量经它走。本接口只是把
 * 「开 / 关」写进 {@code sync_relay_config}（单行表，id=1）。</p>
 *
 * <p><b>浏览器只负责触发，实际出口在本地代理</b>：这里不做任何流量转发，
 * 也不调用引擎；引擎自己每 5 秒轮询这张表，读到 enabled 就切换出网方式。
 * 因此本接口的返回只代表「意图已落库」，不代表「链路已生效」—— 真正确认要看
 * 随后的一次同步是否成功。</p>
 *
 * <h3>租户维度</h3>
 * <p>中转是**整个引擎实例共用的一个出口**，不按租户区分：两个租户一个开一个关，
 * 物理上无法各走一条出口。所以这里刻意不做租户过滤 —— 权限由
 * {@code system:dataimport:*} 动作码把关，只给能配同步的人用。</p>
 *
 * @author AI-Ready Team
 */
@RestController
@RequestMapping("/api/v1/sync-config/relay")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "同步本地中转", description = "外链同步是否经本地代理出网（引擎每 5 秒轮询）")
public class SyncRelayController {

    private final SyncRelayService syncRelayService;

    /**
     * 当前开关状态：{@code enabled / proxyUrl / reachable / clientIp}。
     *
     * <p>{@code reachable} 是服务端视角的 TCP 探测结果，前端用它决定「开关能不能打开」
     * 以及要不要提示「请先启动本地中转」。</p>
     */
    @SaCheckPermission("system:dataimport:list")
    @GetMapping({"", "/"})
    @Operation(summary = "查询本地中转开关状态（含 7890 可达性探测）")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status() {
        return ResponseEntity.ok(ApiResponse.success(syncRelayService.status()));
    }

    /**
     * 开启 / 关闭本地中转。
     *
     * <p>请求体只用 {@code enabled} 一个字段（缺失按 false = 关闭处理，
     * 即「没说开就是不开」，避免请求体写错时把出口悄悄切到代理上）。
     * 开启前服务层会先探测 7890，不通直接 400，不会把开关写进库。</p>
     *
     * <p>客户端 IP 记 {@code X-Forwarded-For} 的第一个非空值（多层代理时它才是来源），
     * 取不到再退回 {@code getRemoteAddr()}；用途是出问题时能回答「当时是哪台机器开的」。</p>
     */
    @SaCheckPermission("system:dataimport:sync")
    @PostMapping({"", "/"})
    @Operation(summary = "开启/关闭本地中转（开启前会探测 7890 可达性）")
    public ResponseEntity<ApiResponse<Map<String, Object>>> setEnabled(
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request) {

        Map<String, Object> payload = body == null ? Map.of() : body;
        // 缺字段 / 类型不对一律按关闭：宁可切回直连，也不要误把流量导向不存在的代理
        boolean enabled = payload.get("enabled") instanceof Boolean
                && Boolean.TRUE.equals(payload.get("enabled"));

        Long userId = StpUtil.getLoginIdAsLong();
        return ResponseEntity.ok(ApiResponse.success(
                syncRelayService.setEnabled(enabled, resolveClientIp(request), userId)));
    }

    /**
     * 解析客户端 IP：{@code X-Forwarded-For} 逗号分隔，取第一个非空值（真实来源在最前），
     * 取不到再退回直连地址。
     */
    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null) {
            for (String part : forwarded.split(",")) {
                String candidate = part.trim();
                if (!candidate.isEmpty() && !"unknown".equalsIgnoreCase(candidate)) {
                    return candidate;
                }
            }
        }
        return request.getRemoteAddr();
    }
}
