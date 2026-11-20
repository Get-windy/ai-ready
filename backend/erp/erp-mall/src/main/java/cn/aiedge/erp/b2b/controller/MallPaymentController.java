package cn.aiedge.erp.b2b.controller;

import cn.aiedge.base.payment.PaymentCallbackContext;
import cn.aiedge.base.payment.PaymentCallbackResult;
import cn.aiedge.base.payment.PaymentCallbackVerificationException;
import cn.aiedge.base.payment.PaymentCallbackVerifier;
import cn.aiedge.erp.b2b.dto.ApiResponse;
import cn.aiedge.erp.b2b.dto.OfflinePaymentCreateRequest;
import cn.aiedge.erp.b2b.dto.OfflinePaymentDTO;
import cn.aiedge.erp.b2b.service.MallOfflinePaymentService;
import cn.aiedge.erp.b2b.service.MallPaymentService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商城支付控制器。
 *
 * <h2>2026-09-21 回调端点重做（原实现有两个问题）</h2>
 * <ol>
 *   <li><b>无验签</b>：原 {@code POST /callback} 直接吃 {@code Map} 报文，
 *       只要 {@code out_trade_no} + {@code trade_status=SUCCESS} 就把订单标成已支付。
 *       该端点当时因未登录被 Sa-Token 拦成 401 而不可利用，但**一旦有人为「让网关能回调」
 *       把它加进匿名白名单，就立刻变成「任何人 POST 一个单号即可白嫖」**。</li>
 *   <li><b>应答体不符合渠道要求</b>：原实现返回平台自己的 {@code ApiResponse} JSON，
 *       而微信要求应答 {@code SUCCESS}、支付宝要求 {@code success}，
 *       否则网关会当成失败**无限重推**。</li>
 * </ol>
 *
 * <h2>现在的口径</h2>
 * <ul>
 *   <li>回调路径携带 <b>租户 + 渠道</b>：{@code POST /api/v1/mall/payments/callback/{tenantId}/{channel}}。
 *       渠道由租户自选（微信 / 支付宝 / 都接），凭据按租户取 —— 故租户必须出现在路径上
 *       （同时也让每个租户可以配置各自的 notify_url）。</li>
 *   <li>验签交给 {@link PaymentCallbackVerifier} 的某个实现；
 *       **没有任何实现认领该渠道 → 一律拒绝**（fail-closed），不会「默认放行」。</li>
 *   <li>验签失败 → 401；业务失败（订单不存在 / 金额不符）→ 返回该渠道的**失败应答**，
 *       让网关按自己的策略重推。</li>
 * </ul>
 *
 * <h2>⚠️ 启用步骤（三步，缺一不可）</h2>
 * <ol>
 *   <li>在 {@code core-payment} 实现 {@link PaymentCallbackVerifier}（微信 APIv3 或 支付宝 RSA2），
 *       注册成 Spring Bean；</li>
 *   <li>为租户配置该渠道的商户号与密钥，并让 {@code isConfigured(tenantId)} 返回 true；</li>
 *   <li><b>最后</b>才把 {@code /api/v1/mall/payments/callback/**} 加进
 *       {@code SaTokenConfig} 的匿名白名单 —— 顺序反过来就是在没有验签的前提下敞开端点。</li>
 * </ol>
 * 当前处于第 0 步（无任何实现），故本端点**故意不在白名单里**，外部不可达。
 *
 * <h2>2026-11-19 新增：线下付款 / 账期确认闭环（真实可用）</h2>
 * <p>在线渠道没有商户凭据时，不再返回「支付通道建设中」的空提示，而是走线下付款单：</p>
 * <ol>
 *   <li>{@code POST /offline}：买家发起付款意向，建/复用 PENDING 支付单，订单<b>保持待付款</b>；</li>
 *   <li>{@code GET /{id}/status}、{@code GET /order/{orderId}}：买家查询支付单与订单状态；</li>
 *   <li>{@code POST /{id}/confirm}：财务确认到账，支付单 CONFIRMED 且订单 paymentStatus=2、status=1（待审批）。</li>
 * </ol>
 * <p>原 {@code POST /} 的「假成功」（只打日志却返回创建成功）已删除；
 * 在线下单入口应等渠道实现与凭据就绪后再开。</p>
 */
@Slf4j
@Tag(name = "商城支付", description = "线下付款、支付回调等接口")
@RestController
@RequestMapping("/api/v1/mall/payments")
@RequiredArgsConstructor
public class MallPaymentController {

    private final MallPaymentService mallPaymentService;
    private final MallOfflinePaymentService mallOfflinePaymentService;

    /** 平台提供的验签实现集合；按渠道分发（无实现 ⇒ 拒绝） */
    private final List<PaymentCallbackVerifier> verifiers;

    @Operation(summary = "发起线下付款", description = "买家发起付款意向（线下转账/业务员代收）；同一订单复用 PENDING 支付单")
    @PostMapping("/offline")
    public ApiResponse<OfflinePaymentDTO> createOfflinePayment(
            @RequestBody OfflinePaymentCreateRequest request) {
        OfflinePaymentDTO payment = mallOfflinePaymentService.createOfflinePayment(request);
        return ApiResponse.success("已生成线下付款单，等待财务确认收款", payment);
    }

    @Operation(summary = "查询支付单状态", description = "返回支付单状态与关联订单支付状态；买家本人或商城订单管理员可查")
    @GetMapping("/{id}/status")
    public ApiResponse<OfflinePaymentDTO> getPaymentStatus(
            @Parameter(description = "支付单ID") @PathVariable Long id) {
        return ApiResponse.success("查询成功", mallOfflinePaymentService.getPaymentStatus(id));
    }

    @Operation(summary = "查询订单最近支付单", description = "没有支付单时 data 为 null（订单是否已付款仍以订单状态为准）")
    @GetMapping("/order/{orderId}")
    public ApiResponse<OfflinePaymentDTO> getLatestOrderPayment(
            @Parameter(description = "订单ID") @PathVariable Long orderId) {
        return ApiResponse.success("查询成功", mallOfflinePaymentService.getLatestOrderPayment(orderId));
    }

    @SaCheckPermission("mall:order:payment")
    @Operation(summary = "待确认收款列表", description = "当前租户 PENDING 线下支付单，供财务批量核对")
    @GetMapping("/pending")
    public ApiResponse<List<OfflinePaymentDTO>> pendingPayments(
            @RequestParam(defaultValue = "100") int limit) {
        return ApiResponse.success("查询成功", mallOfflinePaymentService.listPending(limit));
    }

    /**
     * 财务/管理员确认收款。
     *
     * <p><b>权限选择</b>：复用商城管理端已有的收款权限 {@code mall:order:payment}
     * （见 {@code MallAdminController#payOrder/receiveOrder}），不新造权限码。
     * 该权限只有后台角色拥有；C 端买家调用会被 403 拒绝，无法自行把订单改成已支付。</p>
     */
    @SaCheckPermission("mall:order:payment")
    @Operation(summary = "确认线下收款", description = "财务/管理员核对到账后确认；幂等，成功则订单支付状态=已支付、订单状态=待审批")
    @PostMapping("/{id}/confirm")
    public ApiResponse<OfflinePaymentDTO> confirmOfflinePayment(
            @Parameter(description = "支付单ID") @PathVariable Long id) {
        OfflinePaymentDTO payment = mallOfflinePaymentService.confirmReceipt(id);
        return ApiResponse.success(payment.isReused() ? "该支付单已确认收款" : "确认收款成功", payment);
    }

    /**
     * 支付渠道回调。
     *
     * <p>返回类型是 {@code ResponseEntity<String>} 而非 {@code ApiResponse} ——
     * 应答体必须由渠道实现决定（微信 {@code SUCCESS} / 支付宝 {@code success}），
     * 包成平台自己的 JSON 会被网关当成失败。</p>
     */
    @Operation(summary = "支付回调", description = "支付系统回调处理（需携带租户与渠道）")
    @PostMapping("/callback/{tenantId}/{channel}")
    public ResponseEntity<String> paymentCallback(
            @Parameter(description = "租户ID（渠道由租户自选，凭据按租户取）") @PathVariable Long tenantId,
            @Parameter(description = "渠道码，如 WECHAT / ALIPAY") @PathVariable String channel,
            @RequestBody byte[] rawBody,
            HttpServletRequest request) {

        PaymentCallbackVerifier verifier = verifiers.stream()
                .filter(v -> v.channelCode() != null && v.channelCode().equalsIgnoreCase(channel))
                .findFirst()
                .orElse(null);

        if (verifier == null) {
            // fail-closed：没有任何实现认领该渠道。绝不「默认放行」——
            // 那正是原实现「无验签即改单」的翻版。
            log.error("收到未实现渠道的支付回调，已拒绝：tenantId={}, channel={}", tenantId, channel);
            return ResponseEntity.status(401).body("UNSUPPORTED_CHANNEL");
        }
        if (!verifier.isConfigured(tenantId)) {
            log.error("渠道未配置凭据，已拒绝回调：tenantId={}, channel={}", tenantId, channel);
            return ResponseEntity.status(401).body(verifier.ackBody(false));
        }

        PaymentCallbackContext context = new PaymentCallbackContext(
                tenantId, channel, rawBody, headersOf(request), request.getRemoteAddr());

        try {
            PaymentCallbackResult result = verifier.verify(context);
            mallPaymentService.handleVerifiedCallback(tenantId, result);
            return ResponseEntity.ok(verifier.ackBody(true));
        } catch (PaymentCallbackVerificationException e) {
            // 验签失败：可能是伪造，也可能是我方密钥配错。两种都不该改单。
            log.warn("支付回调验签失败：tenantId={}, channel={}, reason={}", tenantId, channel, e.getMessage());
            return ResponseEntity.status(401).body(verifier.ackBody(false));
        } catch (Exception e) {
            // 业务失败（订单不存在 / 金额不符）：返回失败应答让网关重推。
            // ⚠️ 不能返回 ackBody(true) —— 那会让网关认为已处理成功而不再重试，订单永远停在未支付。
            log.error("支付回调业务处理失败：tenantId={}, channel={}", tenantId, channel, e);
            return ResponseEntity.ok(verifier.ackBody(false));
        }
    }

    private Map<String, String> headersOf(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            headers.put(name, request.getHeader(name));
        }
        return headers;
    }
}
