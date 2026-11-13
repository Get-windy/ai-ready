package cn.aiedge.trade.channel;

import cn.aiedge.trade.dto.ExternalOrderDTO;
import cn.aiedge.trade.dto.InventoryQueryResult;
import cn.aiedge.trade.dto.ProductSyncResult;
import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.crypto.digest.HmacAlgorithm;
import cn.hutool.http.HttpRequest;
import cn.hutool.json.JSONUtil;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * ERP 对接渠道适配器。
 *
 * <h2>接入方向</h2>
 * <p>本渠道是<b>被动接入</b>：外部 ERP 把订单推到本系统 {@code /api/open/order/**}
 * （由 {@code OpenApiAuthInterceptor} 做 HMAC 验签），本系统不主动去外部系统拉单。
 * 反向的「状态/库存/价格通知」通过外部 ERP 提供的 webhook 地址推送，
 * 地址取自渠道配置 {@code config_json} 的 {@code webhookUrl}（也可用 {@code apiEndpoint}）。</p>
 *
 * <h2>为什么不再恒成功</h2>
 * <p>此前 {@code isConnected/verifyCallbackSignature} 恒 true，{@code pushInventory} 不发送
 * 任何请求就返回 {@code status=1}，{@code queryInventory} 返回 {@code success=true} 但库存为
 * null。现在：未配置 webhook ⇒ 明确失败；未配置 appSecret ⇒ 验签拒绝；库存查询不在本适配器
 * 职责内 ⇒ 如实说明。</p>
 */
@Component
public class ErpApiChannelAdapter implements ExternalChannelAdapter {

    private static final String CHANNEL_CODE = "ERP_API";
    private static final int HTTP_TIMEOUT_MS = 10_000;

    private final AtomicReference<ErpConfig> config = new AtomicReference<>();

    private record ErpConfig(String webhookUrl, String appId, String appSecret) {
    }

    @Override
    public String getChannelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public String getChannelName() {
        return "ERP对接";
    }

    @Override
    public String getChannelType() {
        return "ERP";
    }

    /**
     * 保存对接配置。被动接入没有「连接」对象，能校验的是凭据是否齐全：
     * 验签需要 appSecret，反向通知需要 webhookUrl（可以后置，但推送时会明确失败）。
     */
    @Override
    public void initialize(Map<String, String> configMap) {
        String appId = trim(configMap.get("appId"));
        String appSecret = trim(configMap.get("appSecret"));
        String webhookUrl = StrUtil.blankToDefault(trim(configMap.get("webhookUrl")),
                trim(configMap.get("apiEndpoint")));
        if (appSecret == null) {
            throw new IllegalStateException("ERP 对接渠道缺少 appSecret，无法校验回调签名");
        }
        config.set(new ErpConfig(webhookUrl, appId, appSecret));
    }

    @Override
    public boolean isConnected() {
        ErpConfig cfg = config.get();
        // 被动接入：凭据齐全即视为「可对接」，不代表外部系统在线
        return cfg != null && StrUtil.isNotBlank(cfg.appSecret());
    }

    @Override
    public void refreshToken() {
        // ERP 对接使用长期 API 密钥，无令牌刷新流程
    }

    @Override
    public List<ExternalOrderDTO> pullOrders(String startTime, String endTime, Integer pageSize) {
        // 外部 ERP 主动推送订单到本系统；本系统不反拉，返回空列表是真实语义，不是占位
        return Collections.emptyList();
    }

    @Override
    public ExternalOrderDTO pullOrderDetail(String externalOrderId) {
        // 无主动查询接口：详情随推送报文一起进入 external_order_raw
        return null;
    }

    @Override
    public void pushOrderStatus(String internalOrderId, String externalOrderId,
                                String status, Map<String, String> extra) {
        pushOrThrow("order.status", Map.of(
                "internalOrderId", internalOrderId,
                "externalOrderId", externalOrderId,
                "status", status,
                "extra", extra == null ? Map.of() : extra));
    }

    @Override
    public void pushLogistics(String externalOrderId, String logisticsCompany, String logisticsNo) {
        pushOrThrow("order.logistics", Map.of(
                "externalOrderId", externalOrderId,
                "logisticsCompany", logisticsCompany,
                "logisticsNo", logisticsNo));
    }

    @Override
    public InventoryQueryResult queryInventory(String skuCode) {
        InventoryQueryResult result = new InventoryQueryResult();
        result.setSkuCode(skuCode);
        result.setSuccess(false);
        result.setErrorMsg("ERP 对接渠道不提供平台库存查询：外部系统应调用本系统 /api/open/inventory/query");
        return result;
    }

    @Override
    public Map<String, InventoryQueryResult> batchQueryInventory(List<String> skuCodes) {
        Map<String, InventoryQueryResult> results = new LinkedHashMap<>();
        for (String sku : skuCodes) {
            results.put(sku, queryInventory(sku));
        }
        return results;
    }

    @Override
    public ProductSyncResult pushInventory(String skuCode, Integer quantity) {
        return notify("inventory.changed", Map.of("skuCode", skuCode, "quantity", quantity), skuCode);
    }

    @Override
    public Map<String, ProductSyncResult> batchPushInventory(Map<String, Integer> skuQuantities) {
        Map<String, ProductSyncResult> results = new LinkedHashMap<>();
        skuQuantities.forEach((sku, qty) -> results.put(sku, pushInventory(sku, qty)));
        return results;
    }

    @Override
    public ProductSyncResult pushProduct(Map<String, Object> productInfo) {
        Object sku = productInfo == null ? null : productInfo.get("skuCode");
        return notify("product.changed", productInfo == null ? Map.of() : productInfo,
                sku == null ? null : String.valueOf(sku));
    }

    @Override
    public ProductSyncResult updatePrice(String skuCode, BigDecimal price) {
        return notify("product.price", Map.of("skuCode", skuCode, "price", price), skuCode);
    }

    @Override
    public ProductSyncResult updateStatus(String skuCode, Integer status) {
        return notify("product.status", Map.of("skuCode", skuCode, "status", status), skuCode);
    }

    @Override
    public ExternalOrderDTO handleOrderCallback(String callbackData) {
        // 解析 ERP 推送的订单 JSON（字段契约见 CallbackPayloadParser）
        ExternalOrderDTO dto = CallbackPayloadParser.apply(new ExternalOrderDTO(), callbackData);
        dto.setChannelCode(getChannelCode());
        return dto;
    }

    @Override
    public Map<String, Object> handleRefundCallback(String callbackData) {
        if (StrUtil.isBlank(callbackData)) {
            throw new IllegalArgumentException("退款回调报文为空");
        }
        return new LinkedHashMap<>(JSONUtil.parseObj(callbackData));
    }

    /**
     * 回调验签：{@code HEX(HMAC-SHA256(appSecret, body))}，兼容 {@code sha256=} 前缀。
     * 与开放 API 的 HMAC 口径一致，接入方复用同一份签名代码。
     */
    @Override
    public boolean verifyCallbackSignature(String callbackData, String signature) {
        ErpConfig cfg = config.get();
        if (cfg == null || StrUtil.isBlank(cfg.appSecret()) || StrUtil.isBlank(signature)) {
            return false;
        }
        String provided = signature.trim();
        if (provided.regionMatches(true, 0, "sha256=", 0, 7)) {
            provided = provided.substring(7);
        }
        String expected = DigestUtil.hmac(HmacAlgorithm.HmacSHA256, cfg.appSecret().getBytes(StandardCharsets.UTF_8))
                .digestHex(callbackData);
        return MessageDigest.isEqual(
                expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                provided.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    // ========== 工具 ==========

    private void pushOrThrow(String event, Map<String, Object> payload) {
        ProductSyncResult result = notify(event, payload, null);
        if (!Integer.valueOf(1).equals(result.getStatus())) {
            throw new IllegalStateException(result.getErrorMsg());
        }
    }

    /**
     * 向外部 ERP 的 webhook 推送事件。未配置地址时返回失败（{@code WEBHOOK_NOT_CONFIGURED}），
     * 不假装推送成功。
     */
    private ProductSyncResult notify(String event, Map<String, Object> payload, String skuCode) {
        ProductSyncResult result = new ProductSyncResult();
        result.setSkuCode(skuCode);
        result.setSyncTimestamp(System.currentTimeMillis());

        ErpConfig cfg = config.get();
        if (cfg == null || StrUtil.isBlank(cfg.webhookUrl())) {
            result.setStatus(0);
            result.setErrorCode("WEBHOOK_NOT_CONFIGURED");
            result.setErrorMsg("ERP 对接渠道未配置 webhookUrl，无法推送 " + event);
            return result;
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("event", event);
        body.put("timestamp", System.currentTimeMillis());
        body.put("payload", payload);

        try {
            String response = HttpRequest.post(cfg.webhookUrl())
                    .header("Content-Type", "application/json")
                    .header("X-Api-Key", StrUtil.nullToEmpty(cfg.appId()))
                    .body(JSONUtil.toJsonStr(body))
                    .timeout(HTTP_TIMEOUT_MS)
                    .execute()
                    .body();
            result.setStatus(1);
            result.setStatusMsg("成功");
            result.setResponse(StrUtil.maxLength(response, 2000));
        } catch (Exception e) {
            result.setStatus(0);
            result.setErrorCode("WEBHOOK_FAILED");
            result.setErrorMsg("推送 " + event + " 到外部 ERP 失败: " + e.getMessage());
        }
        return result;
    }

    private static String trim(String value) {
        return StrUtil.isBlank(value) ? null : value.trim();
    }
}
