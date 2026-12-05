package cn.aiedge.base.config;

import cn.aiedge.base.security.PrincipalDomainInterceptor;
import cn.aiedge.base.security.StpInterfaceImpl;
import cn.aiedge.base.security.TenantHeaderInterceptor;
import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Sa-Token 配置类
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Configuration
@RequiredArgsConstructor
public class SaTokenConfig implements WebMvcConfigurer {

    private final StpInterfaceImpl stpInterface;
    private final TenantHeaderInterceptor tenantHeaderInterceptor;
    private final PrincipalDomainInterceptor principalDomainInterceptor;

    /**
     * 注册 Sa-Token 拦截器
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 注册安全拦截器（检查Token黑名单）
        registry.addInterceptor(new SecurityInterceptor(stpInterface))
                .addPathPatterns("/**")
                .excludePathPatterns(
                        "/auth/login",
                        "/api/auth/login",
                        // 统一登录入口的身份发现（只返回数量、限流；认证仍走各自入口）
                        "/api/auth/discover",
                        "/auth/captcha",
                        "/api/auth/captcha",
                        "/auth/captcha/**",
                        "/api/auth/captcha/**",
                        "/auth/check",
                        "/api/auth/check",
                        // 第三方登录（社交登录）：`providers` 取可用方式、`{platform}/authorize-url` 取授权地址、
                        // `{platform}/callback` 接回调、`exchange` 换本系统 token —— **全部发生在登录之前**，
                        // 必须匿名可达。登录页未登录时就会调 `providers`，此前不在白名单 ⇒ 控制台一路 401
                        // （2026-10-03 用户实报）。
                        // ⚠️ 放行的是整个前缀，但同控制器的 `bindings` / `unbind` 自带 `@SaCheckLogin`
                        // ⇒ 仍要求登录：注解才是那两条的真正闸门，白名单只关掉拦截器的兜底。
                        "/auth/social/**",
                        "/api/auth/social/**",
                        "/auth/user/login",
                        "/api/user/login",
                        "/api/user/register",
                        // 租户自助注册（TenantRegistrationController#register）。
                        // ⚠️ 2026-09-27 修：这里原本写的是 `/api/tenant/register` —— **该端点并不存在**
                        //    （TenantController 的前缀虽是 /api/tenant，但没有 /register 映射；
                        //     真实注册入口在 TenantRegistrationController，前缀 /api/tenant-registration）。
                        //    路径写错 ⇒ 白名单形同虚设 ⇒ 注册页提交恒 401「请先登录」，
                        //    **自助注册这条链路从未能走通**，而审批通过后的租户初始化自然也无从发生。
                        //    控制器与前端 `api/tenant.ts#register` 都指向 /tenant-registration/register。
                        "/api/tenant-registration/register",
                        // 推广伙伴门户登录：伙伴是独立身份域（partner:<id>），无员工账号，
                        // 登录本身必须匿名可达；其余 /api/partner/** 仍要求登录并由
                        // PartnerDomainInterceptor 强制「只认伙伴 token」。
                        "/api/partner/auth/login",
                        "/api/temp/reset-password",
                        // Windows 打印客户端：没有用户会话，凭 clientId/authKey 在 Controller 内部认证
                        "/api/v2/print/client/**",
                        // 商品图片内容访问（供 <img> 直接引用，不经 Authorization 头）
                        "/api/erp/md/image/view/**",
                        // 通用文件访问（证件/附件/头像等 <img> 直接引用）
                        "/api/file/view/**",
                        // C 端商城登录（C 端用户无 Sa-Token 会话，必须匿名可达）
                        "/api/v1/mall/auth/**",
                        // 商城商品浏览（B2B 租户商城：允许游客进店看商品）。
                        // ⚠️ 放行的是**可达性**，不是数据范围 —— 真正的准入在
                        // `MallProductServiceImpl#requireShop()`：先确定「逛的是哪家店」
                        // （会话租户 → 其次 X-Tenant-Id 头），再按该店 `tenant_shop_config.allowGuest`
                        // 决定是否允许游客；未开通商城（无配置行）一律拒绝。
                        // 价格是否下发另由同表的 `guestShowPrice` 控制（已登录买家不受该开关影响）。
                        "/api/v1/mall/products/**",
                        // ── 2026-09-26 商城 C 端新增的三条匿名通路（《商城App设计方案》一期）──
                        // 三者都**不是**"放行即可访问"：准入统一收敛在 `MallGuestAccess.requireShop()`
                        // （取不到店铺 → 400；未开放游客 → 403；无配置行 → fail-closed）。
                        // 放行的只是"可达性"，因为商城首屏必须在**未登录**时就能渲染。
                        // ① 店铺配置下发：店铺名/logo/主题色/展示与交易开关。
                        //    返回体是白名单 VO（ShopConfigVO）——appsecret、支付商户密钥等
                        //    凭据类字段**永不**下发；以后往实体加列也不会自动跟着下发。
                        "/api/v1/mall/shop/**",
                        // ② 公告：首页公告滚动条。原端点挂在管理端前缀 /api/erp/mall/notice 且
                        //    注释自称"公开查询"却需登录（审计 P2-4 实测匿名 401），已迁到 C 端前缀。
                        "/api/v1/mall/notice/**",
                        // ③ 商品标签：分类页**最顶部**的标签 Tab 与商品卡角标（用户 2026-09-26 口径）。
                        //    游客进店就要能看到，否则分类页顶部空白。
                        "/api/v1/mall/tags",
                        // ── 2026-09-26 支付渠道回调（真接支付宝/银联时按「启用步骤」放开）──
                        // 放开的前提是**前两步已经做完**（MallPaymentController 类注释的三步）：
                        //   ① 已有 PaymentCallbackVerifier 实现认领渠道（支付宝/微信/银联三家都在）；
                        //   ② 租户已配渠道凭据，isConfigured(tenantId) 才会为 true。
                        // 这些端点【没有】权限注解，安全性**完全**来自：路径带 tenantId（凭据按租户取）
                        //   + 无实现/未配凭据/验签失败一律 fail-closed 拒绝 + 应答体按渠道约定。
                        // 缺任一环都不能放开 —— 那等于把「改单」的口子敞开（审计 P0-2）。
                        "/api/payment/callback/**",
                        "/api/v1/mall/payments/callback/**",
                        // ── ERP → WMS 服务间入站指令（ErpIntegrationController）──
                        // 上游是无会话的机器调用，必须匿名**可达**；此前未放行 ⇒ 共享令牌那一道够不着
                        // （2026-10-05 实测：有会话无令牌 401 / 对令牌 200，加的门只对登录用户生效）。
                        // ⚠️ 放行的只是**可达性**，准入由 `WmsErpSharedTokenInterceptor`（order=3）强制：
                        // 必须携带 `X-WMS-ERP-Token` 并与 `WMS_ERP_SHARED_TOKEN` 常量时间比对通过。
                        // 只放行不校验 = 匿名可建收货/拣货任务；只校验不放行 = 上游永远 401。
                        "/api/wms/erp/**",
                        // PDA(仓库端)登录：登录接口若不放行，未登录就取不到 token（死锁，功能不可用）。
                        // 只放行登录本身 —— /api/v1/warehouse/ 下的业务接口仍需登录。
                        // 该接口 2026-09-20 已由桩实现改为真实鉴权（BCrypt + status + 租户校验）。
                        "/api/v1/warehouse/auth/login",
                        // 前端错误上报：只放行上报端点本身（登录页出错也要能上报）。
                        // 注意不能用 /api/error-report/** —— 那会把 /recent、/query、/statistics
                        // 三个管理端查询接口一起放行，未登录即可读错误日志（含堆栈、SQL、类名）。
                        "/api/error-report",
                        // SSE 连接：EventSource 不支持自定义请求头，token 由查询参数传入，
                        // 控制器内部用 StpUtil.getLoginIdByToken 自行校验（见 SseNotificationController）
                        "/api/sse/**",
                        // 外部运力平台回调（无会话；安全由 HMAC 验签 + 时间戳容差 + nonce 防重放保证，见《渠道管理开发文档》§3.4）
                        "/api/dms/channel/callback",
                        // 开放 API（外部平台对接）：外部系统无 Sa-Token 会话，必须放行；
                        // 安全由 OpenApiAuthInterceptor 的 HMAC-SHA256 验签 + 时间戳容差承担
                        // （密钥取 external_channel_config.app_secret，未配置即一律拒绝）。
                        // ⚠️ 此前这组端点既未放行、又无任何鉴权注解 ⇒ 外部调不通、
                        //    登录用户却能无权限码调用（2026-09-27 审计修复）。
                        "/api/open/**",
                        // AI 集成探活：只放行 health 本身。
                        // 其余 /api/integration/v1/** 仍要求 Sa-Token 登录 —— AI 用普通账号
                        // （POST /api/user/login）拿到 token 后，按该账号在租户内的角色权限调用。
                        // A2A Agent Card：登录前的公开能力发现入口
                        "/.well-known/agent-card.json",
                        "/api/integration/v1/agent-card",
                        // AI 操作员登录：与 /api/user/login 同一套账号密码，只校验 AI 标记；
                        // 其余 /api/integration/v1/**（含 ai-manifest / ai-guide）仍要求登录。
                        "/api/integration/v1/auth/login",
                        "/xxl-job-admin/**",
                        "/doc.html",
                        "/webjars/**",
                        "/swagger-resources/**",
                        "/v3/api-docs/**",
                        "/favicon.ico",
                        "/error",
                        // 探针端点（CI 健康检查 / docker healthcheck / 负载均衡就绪检查）：
                        // 必须匿名可达，否则探针拿到 401 也会被当成"已启动"（见审计 C7）。
                        // 放行的只有 health 本身；`show-details: when_authorized` 保证未授权者
                        // 只能看到 status 汇总，看不到数据库/Redis 的明细。
                        "/actuator/health",
                        "/actuator/health/**"
                )
                .order(0);

        // 注册 Sa-Token 拦截器，校验规则为 StpUtil.checkLogin()。
        registry.addInterceptor(new SaInterceptor(handle -> StpUtil.checkLogin()))
                .addPathPatterns("/**")
                .excludePathPatterns(
                        "/auth/login",
                        "/api/auth/login",
                        // 统一登录入口的身份发现（只返回数量、限流；认证仍走各自入口）
                        "/api/auth/discover",
                        "/auth/captcha",
                        "/api/auth/captcha",
                        "/auth/captcha/**",
                        "/api/auth/captcha/**",
                        "/auth/check",
                        "/api/auth/check",
                        // 第三方登录（社交登录）：`providers` 取可用方式、`{platform}/authorize-url` 取授权地址、
                        // `{platform}/callback` 接回调、`exchange` 换本系统 token —— **全部发生在登录之前**，
                        // 必须匿名可达。登录页未登录时就会调 `providers`，此前不在白名单 ⇒ 控制台一路 401
                        // （2026-10-03 用户实报）。
                        // ⚠️ 放行的是整个前缀，但同控制器的 `bindings` / `unbind` 自带 `@SaCheckLogin`
                        // ⇒ 仍要求登录：注解才是那两条的真正闸门，白名单只关掉拦截器的兜底。
                        "/auth/social/**",
                        "/api/auth/social/**",
                        "/auth/user/login",
                        "/api/user/login",
                        "/api/user/register",
                        // 租户自助注册（TenantRegistrationController#register）。
                        // ⚠️ 2026-09-27 修：这里原本写的是 `/api/tenant/register` —— **该端点并不存在**
                        //    （TenantController 的前缀虽是 /api/tenant，但没有 /register 映射；
                        //     真实注册入口在 TenantRegistrationController，前缀 /api/tenant-registration）。
                        //    路径写错 ⇒ 白名单形同虚设 ⇒ 注册页提交恒 401「请先登录」，
                        //    **自助注册这条链路从未能走通**，而审批通过后的租户初始化自然也无从发生。
                        //    控制器与前端 `api/tenant.ts#register` 都指向 /tenant-registration/register。
                        "/api/tenant-registration/register",
                        // 推广伙伴门户登录：伙伴是独立身份域（partner:<id>），无员工账号，
                        // 登录本身必须匿名可达；其余 /api/partner/** 仍要求登录并由
                        // PartnerDomainInterceptor 强制「只认伙伴 token」。
                        "/api/partner/auth/login",
                        "/api/temp/reset-password",
                        // Windows 打印客户端：没有用户会话，凭 clientId/authKey 在 Controller 内部认证
                        "/api/v2/print/client/**",
                        // 商品图片内容访问（供 <img> 直接引用，不经 Authorization 头）
                        "/api/erp/md/image/view/**",
                        // 通用文件访问（证件/附件/头像等 <img> 直接引用）
                        "/api/file/view/**",
                        // C 端商城登录（C 端用户无 Sa-Token 会话，必须匿名可达）
                        "/api/v1/mall/auth/**",
                        // 商城商品浏览（B2B 租户商城：允许游客进店看商品）。
                        // ⚠️ 放行的是**可达性**，不是数据范围 —— 真正的准入在
                        // `MallProductServiceImpl#requireShop()`：先确定「逛的是哪家店」
                        // （会话租户 → 其次 X-Tenant-Id 头），再按该店 `tenant_shop_config.allowGuest`
                        // 决定是否允许游客；未开通商城（无配置行）一律拒绝。
                        // 价格是否下发另由同表的 `guestShowPrice` 控制（已登录买家不受该开关影响）。
                        "/api/v1/mall/products/**",
                        // ── 2026-09-26 商城 C 端新增的三条匿名通路（《商城App设计方案》一期）──
                        // 三者都**不是**"放行即可访问"：准入统一收敛在 `MallGuestAccess.requireShop()`
                        // （取不到店铺 → 400；未开放游客 → 403；无配置行 → fail-closed）。
                        // 放行的只是"可达性"，因为商城首屏必须在**未登录**时就能渲染。
                        // ① 店铺配置下发：店铺名/logo/主题色/展示与交易开关。
                        //    返回体是白名单 VO（ShopConfigVO）——appsecret、支付商户密钥等
                        //    凭据类字段**永不**下发；以后往实体加列也不会自动跟着下发。
                        "/api/v1/mall/shop/**",
                        // ② 公告：首页公告滚动条。原端点挂在管理端前缀 /api/erp/mall/notice 且
                        //    注释自称"公开查询"却需登录（审计 P2-4 实测匿名 401），已迁到 C 端前缀。
                        "/api/v1/mall/notice/**",
                        // ③ 商品标签：分类页**最顶部**的标签 Tab 与商品卡角标（用户 2026-09-26 口径）。
                        //    游客进店就要能看到，否则分类页顶部空白。
                        "/api/v1/mall/tags",
                        // ── 2026-09-26 支付渠道回调（真接支付宝/银联时按「启用步骤」放开）──
                        // 放开的前提是**前两步已经做完**（MallPaymentController 类注释的三步）：
                        //   ① 已有 PaymentCallbackVerifier 实现认领渠道（支付宝/微信/银联三家都在）；
                        //   ② 租户已配渠道凭据，isConfigured(tenantId) 才会为 true。
                        // 这些端点【没有】权限注解，安全性**完全**来自：路径带 tenantId（凭据按租户取）
                        //   + 无实现/未配凭据/验签失败一律 fail-closed 拒绝 + 应答体按渠道约定。
                        // 缺任一环都不能放开 —— 那等于把「改单」的口子敞开（审计 P0-2）。
                        "/api/payment/callback/**",
                        "/api/v1/mall/payments/callback/**",
                        // ── ERP → WMS 服务间入站指令（ErpIntegrationController）──
                        // 上游是无会话的机器调用，必须匿名**可达**；此前未放行 ⇒ 共享令牌那一道够不着
                        // （2026-10-05 实测：有会话无令牌 401 / 对令牌 200，加的门只对登录用户生效）。
                        // ⚠️ 放行的只是**可达性**，准入由 `WmsErpSharedTokenInterceptor`（order=3）强制：
                        // 必须携带 `X-WMS-ERP-Token` 并与 `WMS_ERP_SHARED_TOKEN` 常量时间比对通过。
                        // 只放行不校验 = 匿名可建收货/拣货任务；只校验不放行 = 上游永远 401。
                        "/api/wms/erp/**",
                        // PDA(仓库端)登录：登录接口若不放行，未登录就取不到 token（死锁，功能不可用）。
                        // 只放行登录本身 —— /api/v1/warehouse/ 下的业务接口仍需登录。
                        // 该接口 2026-09-20 已由桩实现改为真实鉴权（BCrypt + status + 租户校验）。
                        "/api/v1/warehouse/auth/login",
                        // 前端错误上报：只放行上报端点本身（登录页出错也要能上报）。
                        // 注意不能用 /api/error-report/** —— 那会把 /recent、/query、/statistics
                        // 三个管理端查询接口一起放行，未登录即可读错误日志（含堆栈、SQL、类名）。
                        "/api/error-report",
                        // SSE 连接：EventSource 不支持自定义请求头，token 由查询参数传入，
                        // 控制器内部用 StpUtil.getLoginIdByToken 自行校验（见 SseNotificationController）
                        "/api/sse/**",
                        // 外部运力平台回调（无会话；安全由 HMAC 验签 + 时间戳容差 + nonce 防重放保证，见《渠道管理开发文档》§3.4）
                        "/api/dms/channel/callback",
                        // 开放 API（外部平台对接）：外部系统无 Sa-Token 会话，必须放行；
                        // 安全由 OpenApiAuthInterceptor 的 HMAC-SHA256 验签 + 时间戳容差承担
                        // （密钥取 external_channel_config.app_secret，未配置即一律拒绝）。
                        // ⚠️ 此前这组端点既未放行、又无任何鉴权注解 ⇒ 外部调不通、
                        //    登录用户却能无权限码调用（2026-09-27 审计修复）。
                        "/api/open/**",
                        // AI 集成探活：只放行 health 本身。
                        // 其余 /api/integration/v1/** 仍要求 Sa-Token 登录 —— AI 用普通账号
                        // （POST /api/user/login）拿到 token 后，按该账号在租户内的角色权限调用。
                        // A2A Agent Card：登录前的公开能力发现入口
                        "/.well-known/agent-card.json",
                        "/api/integration/v1/agent-card",
                        // AI 操作员登录：与 /api/user/login 同一套账号密码，只校验 AI 标记；
                        // 其余 /api/integration/v1/**（含 ai-manifest / ai-guide）仍要求登录。
                        "/api/integration/v1/auth/login",
                        "/xxl-job-admin/**",
                        "/doc.html",
                        "/webjars/**",
                        "/swagger-resources/**",
                        "/v3/api-docs/**",
                        "/favicon.ico",
                        "/error",
                        // 同 order=0 白名单：探针端点匿名可达（只放行 health）
                        "/actuator/health",
                        "/actuator/health/**"
                )
                .order(1);

        // 身份域隔离（order=2，紧跟在 Sa-Token 登录检查之后）：
        // 商城 token 不能调管理端接口（含无权限码的 login-only 端点），
        // 员工 token 也不能调需要登录的商城接口。判定口径见 PrincipalDomainInterceptor。
        registry.addInterceptor(principalDomainInterceptor)
                .addPathPatterns("/**")
                .order(2);

        // 租户请求头一致性校验（order=2，排在鉴权之后）：
        // 非超管若携带与会话租户不一致的 X-Tenant-Id → 403。
        // 背景：全仓 20+ 文件、100 余处直接消费该头，而它完全由客户端决定
        // （前端原先还默认回落 '1'），这些查询所在表要么在租户插件忽略清单、要么根本不带
        // tenant_id 条件 ⇒ 多租户插件救不了，头是唯一租户判据。详见 TenantHeaderInterceptor。
        registry.addInterceptor(tenantHeaderInterceptor)
                .addPathPatterns("/**")
                .order(2);
    }
}