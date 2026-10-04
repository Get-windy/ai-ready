package cn.aiedge.base.security;

import cn.aiedge.base.vo.Result;
import cn.hutool.json.JSONUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * `/api/wms/erp/**` 的**服务间鉴权**拦截器（待办 #32）。
 *
 * <p><b>为什么需要它</b>：这组端点是「ERP → WMS 入站指令」（采购订单下达、销售订单下达、
 * 销售出库单下达、商品同步、盘点指令）。它们既无用户权限注解、也无验签，落在 Sa-Token
 * 登录拦截范围内 ⇒ 当前形态是「任何已登录用户都能无权限码调用」，且写入面在 #30 之后变大
 * （可直接建拣货任务/发货任务与明细）。正确修法是补一层**服务间共享令牌**校验，
 * 而不是塞权限码（ERP 侧没有用户会话）或塞白名单（会让外部匿名可达）。
 *
 * <p><b>为什么落在 core-base 而不是 core-api / wms</b>：本类不依赖任何业务服务，
 * 只需读环境变量并做常量时间比较。放在 core-base 与既有鉴权组件（{@code SaTokenConfig}、
 * {@code SecurityInterceptor}）同域，且不会引入 wms → core-api 的反向依赖
 * （wms 模块只依赖 core-base，Running 应用 {@code AiReadyApplication} 在 core-api）。
 *
 * <p><b>令牌来源</b>：环境变量 {@code WMS_ERP_SHARED_TOKEN}（也接受配置项
 * {@code wms.erp.shared-token} 覆盖）。**刻意不落 `sys_config`** —— 落库密钥会随
 * `pg_dump` 进备份/开发库，而这里是平台级、跨服务、固定不变的预共享密钥，
 * 与环境变量注入的诉求一致（参考 {@code docker-compose.yml} 的 {@code DB_PASSWORD}）。
 * 也**不复用**打印客户端的 {@code auth_key}：那是按客户端注册、落在 `sys_print_client`
 * 表里的**每设备凭据**，形态与本处「平台级 env 注入」不符。
 *
 * <p><b>缺配置时的行为</b>（用户 2026-10-04 裁定）：
 * <ul>
 *   <li>prod：视为部署错误，构造期直接抛异常 ⇒ **应用启动失败**（fail-closed，
 *       与 application-prod.yml 的 {@code ${DB_PASSWORD}} 无默认值同口径）；</li>
 *   <li>dev/test 等非生产：回落到本地默认令牌并打 {@code WARN}，明确提示「这是待配项」。
 *       否则本地联调会全 401，人会去动 SaToken 白名单绕过 ⇒ 反而制造匿名可达。</li>
 * </ul>
 *
 * <p><b>与 Sa-Token 的关系（2026-10-05 订正）</b>：`/api/wms/erp/**` 已加入 `SaTokenConfig` 的
 * **白名单**。放行的是**可达性**，不是数据范围 —— 本拦截器**是这条路径唯一的准入门**：
 * 上游是无会话的机器调用，Sa-Token 那两道（order=0/1）对它本就不适用，
 * 准入完全由这里的 `X-WMS-ERP-Token` 承担。
 *
 * <p>⚠️ 订正前的注释写的是「该路径不在白名单 ⇒ 无凭证请求在 order=0/1 就已 401，本拦截器是在
 * 『已登录』之上再加一道」。那个假设是反的：正因为它不在白名单，纯 M2M 调用方在 order=0/1
 * 就被 401，共享令牌**永远够不着**（2026-10-05 实测）。现口径与商城 `/api/v1/mall/**`、
 * 支付回调同一体例 —— **白名单只开可达性、准入由内层强制**。
 * 因此「摘掉本拦截器」或「把它移出白名单」都等于把该端点变成匿名可写，
 * 守卫断言见 `WmsErpSharedTokenGuardTest`。
 *
 * <p><b>失败响应</b>：HTTP 401 + 与 {@code SecurityInterceptor} 一致的
 * {@code {"code":401,"message":...,"data":null}} 响应体；日志与响应体都**不打印令牌值**。
 */
@Slf4j
@Component
public class WmsErpSharedTokenInterceptor implements HandlerInterceptor {

    /** 服务间共享令牌的请求头名（ERP 侧调用方按此传入）。 */
    public static final String HEADER_NAME = "X-WMS-ERP-Token";

    /** 覆盖用配置项名（优先于环境变量）。 */
    public static final String PROPERTY_NAME = "wms.erp.shared-token";

    /** 环境变量名（生产编排按此注入）。 */
    public static final String ENV_NAME = "WMS_ERP_SHARED_TOKEN";

    /**
     * 非生产环境的本地默认令牌。
     *
     * <p>仅用于本地联调/自动化脚本，**绝不能**作为生产令牌；生产未注入环境变量会启动失败。</p>
     */
    public static final String DEV_DEFAULT_TOKEN = "dev-wms-erp-shared-token";

    private final String sharedToken;

    public WmsErpSharedTokenInterceptor(
            Environment environment,
            @Value("${" + PROPERTY_NAME + ":${" + ENV_NAME + ":}}") String configuredToken) {
        // 生产判定只看 profile（docker-compose 以 SPRING_PROFILES_ACTIVE=prod 启动）
        boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
        if (StringUtils.hasText(configuredToken)) {
            this.sharedToken = configuredToken.trim();
        } else if (prod) {
            // fail-closed：宁可启动失败，也不要用可猜默认值把生产端点敞开
            throw new IllegalStateException(
                    "[WMS-ERP] 生产环境必须注入 " + ENV_NAME + "（或配置 " + PROPERTY_NAME + "）："
                            + "该密钥用于 /api/wms/erp/** 的服务间鉴权，缺失时拒绝启动。");
        } else {
            this.sharedToken = DEV_DEFAULT_TOKEN;
            log.warn("[WMS-ERP] 未配置 {}（或 {}），已回落到本地默认令牌；"
                            + "这是**待配项** —— 生产环境必须注入环境变量，否则拒绝启动。",
                    ENV_NAME, PROPERTY_NAME);
        }
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        String provided = request.getHeader(HEADER_NAME);
        if (provided == null || provided.isBlank()) {
            log.warn("[WMS-ERP] 拒绝 /api/wms/erp 调用：缺少 {} 请求头，path={}",
                    HEADER_NAME, request.getRequestURI());
            return reject(response);
        }
        // 常量时间比较：避免按字符提前返回造成时序侧信道（不用 String.equals）
        if (!MessageDigest.isEqual(
                sharedToken.getBytes(StandardCharsets.UTF_8),
                provided.trim().getBytes(StandardCharsets.UTF_8))) {
            log.warn("[WMS-ERP] 拒绝 /api/wms/erp 调用：{} 不匹配，path={}",
                    HEADER_NAME, request.getRequestURI());
            return reject(response);
        }
        return true;
    }

    /** 统一拒绝响应（HTTP 401，响应体与 SecurityInterceptor 同格式；不回显令牌内容）。 */
    private boolean reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        PrintWriter writer = response.getWriter();
        writer.write(JSONUtil.toJsonStr(Result.fail(401, "服务间鉴权失败：缺少或无效的内部令牌")));
        writer.flush();
        return false;
    }
}
