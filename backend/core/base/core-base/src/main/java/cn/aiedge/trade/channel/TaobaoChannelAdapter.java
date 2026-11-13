package cn.aiedge.trade.channel;

import cn.aiedge.trade.dto.ExternalOrderDTO;
import cn.aiedge.trade.dto.InventoryQueryResult;
import cn.aiedge.trade.dto.ProductSyncResult;
import cn.aiedge.trade.entity.ExternalSkuMapping;
import cn.aiedge.trade.mapper.ExternalSkuMappingMapper;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.http.HttpUtil;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 淘宝/天猫渠道适配器（淘宝开放平台 TOP 网关实现）。
 *
 * <h2>配置来源</h2>
 * <p>全部取自 {@code external_channel_config}：</p>
 * <ul>
 *   <li>{@code app_id} → TOP app_key</li>
 *   <li>{@code app_secret} → TOP app_secret（签名密钥）</li>
 *   <li>{@code access_token} → 店铺授权 session key（拉单/发货/改库存必须有）</li>
 *   <li>{@code api_endpoint} → 网关地址，默认 {@code https://eco.taobao.com/router/rest}</li>
 * </ul>
 *
 * <h2>为什么不再返回假成功</h2>
 * <p>本类此前是一组 TODO 桩：{@code isConnected()} 恒 true、{@code pushInventory/updatePrice}
 * 不调用任何接口就返回 {@code status=1}、{@code verifyCallbackSignature} 恒 true。
 * 调用方据此以为「已推到淘宝」，实际平台侧什么都没发生（库存超卖时无法回溯）。
 * 现在每个方法要么真实调用 TOP 接口并返回平台结果，要么明确返回失败（{@code status=0} +
 * {@code errorCode/errorMsg}）或抛异常；<b>绝不在未调用平台的情况下返回成功</b>。</p>
 *
 * <h2>商品定位</h2>
 * <p>库存/价格/上下架需要平台 {@code num_iid}（+ 可选 {@code sku_id}），本地只有
 * {@code sku_code}。映射来自 {@code external_sku_mapping}；缺映射时明确失败
 * （{@code SKU_MAPPING_MISSING}），而不是拿商家编码猜。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaobaoChannelAdapter implements ExternalChannelAdapter {

    private static final String CHANNEL_CODE = "TAOBAO";
    private static final String DEFAULT_ENDPOINT = "https://eco.taobao.com/router/rest";
    private static final int HTTP_TIMEOUT_MS = 10_000;

    /** 单次拉单最多翻多少页，防止分页游标异常时无限循环 */
    private static final int MAX_PULL_PAGES = 20;

    /** 拉单/详情返回的订单字段（TOP 要求显式列出 fields） */
    private static final String TRADE_FIELDS = String.join(",",
            "tid", "status", "payment", "total_fee", "discount_fee", "post_fee",
            "created", "pay_time", "buyer_nick", "buyer_open_uid",
            "receiver_name", "receiver_mobile", "receiver_state", "receiver_city",
            "receiver_district", "receiver_address", "buyer_message",
            "orders");

    private static final String ORDER_ITEM_FIELDS = String.join(",",
            "num_iid", "sku_id", "outer_sku_id", "outer_iid", "title", "num",
            "price", "payment", "pic_path");

    private final ExternalSkuMappingMapper skuMappingMapper;

    /** 最近一次 initialize 的配置快照；volatile 保证并发拉单读到完整配置 */
    private volatile TopConfig config;
    private volatile boolean connected;

    /**
     * TOP 渠道配置快照。
     *
     * <p>注意：适配器是单例，而该接口按 {@code channelCode} 取适配器。当前渠道模型里
     * 同一 {@code channel_code} 只支持一个店铺配置（管理端按编码唯一管理）；
     * 若未来要「一个渠道多个店铺」，需要把配置改为按 {@code channelConfigId} 传入，
     * 不能继续复用本单例。</p>
     */
    private record TopConfig(String endpoint, String appKey, String appSecret, String sessionKey) {
    }

    @Override
    public String getChannelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public String getChannelName() {
        return "淘宝/天猫";
    }

    @Override
    public String getChannelType() {
        return "ECOMMERCE";
    }

    /**
     * 初始化渠道连接：保存配置 → 校验必填项 → 用店铺 session 调 {@code taobao.user.seller.get}。
     *
     * <p>校验通过才置 {@code connected=true}；任何一步失败都抛异常并把原因带回调用方
     * （{@code ChannelConfigService.initializeChannel} 会把它变成可读的业务错误）。</p>
     */
    @Override
    public void initialize(Map<String, String> configMap) {
        this.connected = false;
        String appKey = trim(configMap.get("appId"));
        String appSecret = trim(configMap.get("appSecret"));
        String sessionKey = trim(configMap.get("accessToken"));
        String endpoint = StrUtil.blankToDefault(trim(configMap.get("apiEndpoint")), DEFAULT_ENDPOINT);

        if (appKey == null || appSecret == null) {
            throw new IllegalStateException("淘宝渠道缺少 appKey/appSecret，请在渠道配置中填写应用信息");
        }
        if (sessionKey == null) {
            throw new IllegalStateException("淘宝渠道缺少店铺授权 accessToken（session key），请先完成店铺授权");
        }

        this.config = new TopConfig(endpoint, appKey, appSecret, sessionKey);

        // 真正打一次网关：既验证 appKey/appSecret 签名，也验证 session 是否仍有效。
        // 未调用平台就置 connected=true 正是此前「连接测试恒成功」的根因。
        call("taobao.user.seller.get", Map.of("fields", "nick,user_id"));
        this.connected = true;
        log.info("淘宝渠道初始化成功: appKey={}", mask(appKey));
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    /**
     * 校验并刷新店铺授权状态。
     *
     * <p>淘宝 session 的续期走 OAuth 授权页/令牌端点（{@code oauth.taobao.com}），
     * 不是 TOP 网关方法，无法在本适配器内静默完成。这里只做「当前 session 是否仍有效」的
     * 校验：有效则返回，失效则抛出可读异常提示重新授权——不假装刷新成功。</p>
     */
    @Override
    public void refreshToken() {
        TopConfig cfg = requireConfig();
        call("taobao.user.seller.get", Map.of("fields", "nick,user_id"));
        this.connected = true;
        log.info("淘宝会话校验通过: appKey={}", mask(cfg.appKey()));
    }

    // ========== 订单 ==========

    /**
     * 拉取订单：{@code taobao.trades.sold.get}，按创建时间分页翻页。
     *
     * <p>订单行优先用 {@code outer_sku_id}（商家编码=本地 SKU）作为 {@code skuCode}；
     * 没有商家编码时按 {@code external_sku_id} 查映射表。两者都没有时保留平台 ID，
     * 由转换环节明确报「商品未映射」，不静默丢弃。</p>
     */
    @Override
    public List<ExternalOrderDTO> pullOrders(String startTime, String endTime, Integer pageSize) {
        requireConfig();
        int size = pageSize == null || pageSize <= 0 ? 100 : Math.min(pageSize, 100);
        List<ExternalOrderDTO> result = new ArrayList<>();

        for (int pageNo = 1; pageNo <= MAX_PULL_PAGES; pageNo++) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("fields", TRADE_FIELDS);
            params.put("start_created", startTime);
            params.put("end_created", endTime);
            params.put("page_no", pageNo);
            params.put("page_size", size);
            params.put("use_has_next", true);

            JSONObject resp = call("taobao.trades.sold.get", params);
            JSONObject body = resp.getJSONObject("trades_sold_get_response");
            if (body == null) {
                break;
            }
            List<JSONObject> trades = asObjectList(body.getJSONObject("trades"), "trade");
            for (JSONObject trade : trades) {
                result.add(toOrderDto(trade));
            }
            if (trades.size() < size) {
                break;
            }
        }

        log.info("淘宝订单拉取完成: start={}, end={}, count={}", startTime, endTime, result.size());
        return result;
    }

    @Override
    public ExternalOrderDTO pullOrderDetail(String externalOrderId) {
        requireConfig();
        JSONObject resp = call("taobao.trade.fullinfo.get", Map.of(
                "fields", TRADE_FIELDS,
                "tid", externalOrderId));
        JSONObject body = resp.getJSONObject("trade_fullinfo_get_response");
        JSONObject trade = body == null ? null : body.getJSONObject("trade");
        if (trade == null) {
            throw new IllegalStateException("淘宝未返回订单详情: tid=" + externalOrderId);
        }
        return toOrderDto(trade);
    }

    /**
     * 推送订单状态。当前只支持「已发货」→ {@code taobao.logistics.offline.send}；
     * 取消订单淘宝没有卖家主动取消的开放接口，明确拒绝而不是假装成功。
     *
     * <p>{@code extra} 需带 {@code logisticsNo}（运单号）与 {@code logisticsCompany}
     * （淘宝物流公司编码，如 YTO/ZTO）。</p>
     */
    @Override
    public void pushOrderStatus(String internalOrderId, String externalOrderId,
                                String status, Map<String, String> extra) {
        String normalized = StrUtil.blankToDefault(status, "").toUpperCase(Locale.ROOT);
        if (!"SHIPPED".equals(normalized) && !"DELIVERED".equals(normalized)) {
            throw new UnsupportedOperationException(
                    "淘宝渠道不支持主动推送订单状态「" + status + "」：仅支持已发货状态推送");
        }
        String logisticsNo = extra == null ? null : extra.get("logisticsNo");
        String company = extra == null ? null : extra.get("logisticsCompany");
        pushShipping(externalOrderId, company, logisticsNo);
        log.info("淘宝发货推送成功: internal={}, tid={}, waybill={}", internalOrderId, externalOrderId, logisticsNo);
    }

    @Override
    public void pushLogistics(String externalOrderId, String logisticsCompany, String logisticsNo) {
        pushShipping(externalOrderId, logisticsCompany, logisticsNo);
    }

    private void pushShipping(String tid, String companyCode, String waybillNo) {
        requireConfig();
        if (StrUtil.hasBlank(tid, companyCode, waybillNo)) {
            throw new IllegalArgumentException("淘宝发货缺少参数：tid / logisticsCompany / logisticsNo 均不能为空");
        }
        call("taobao.logistics.offline.send", Map.of(
                "tid", tid,
                "company_code", companyCode,
                "out_sid", waybillNo));
    }

    // ========== 库存 ==========

    /** 淘宝不提供库存查询 API（只能由卖家推送），如实返回失败。 */
    @Override
    public InventoryQueryResult queryInventory(String skuCode) {
        InventoryQueryResult result = new InventoryQueryResult();
        result.setSkuCode(skuCode);
        result.setSuccess(false);
        result.setErrorMsg("淘宝开放平台不提供库存查询接口，库存只能由卖家推送");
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

    /**
     * 推送库存：{@code taobao.item.quantity.update}（全量覆盖）。
     * 无可用的平台映射时返回失败，不再返回假成功。
     */
    @Override
    public ProductSyncResult pushInventory(String skuCode, Integer quantity) {
        ProductSyncResult result = new ProductSyncResult();
        result.setSkuCode(skuCode);
        result.setSyncTimestamp(System.currentTimeMillis());
        try {
            ExternalSkuMapping mapping = requireMapping(skuCode);
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("num_iid", mapping.getExternalProductId());
            if (StrUtil.isNotBlank(mapping.getExternalSkuId())) {
                params.put("sku_id", mapping.getExternalSkuId());
            }
            params.put("quantity", quantity);
            // type=1 全量覆盖：内部库存是权威值，增量更新会因漏推而漂移
            params.put("type", 1);
            JSONObject resp = call("taobao.item.quantity.update", params);
            return success(result, resp.toString());
        } catch (Exception e) {
            return failure(result, e);
        }
    }

    @Override
    public Map<String, ProductSyncResult> batchPushInventory(Map<String, Integer> skuQuantities) {
        Map<String, ProductSyncResult> results = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : skuQuantities.entrySet()) {
            results.put(entry.getKey(), pushInventory(entry.getKey(), entry.getValue()));
        }
        return results;
    }

    // ========== 商品 ==========

    /**
     * 淘宝商品发布需要类目、图片、属性、SKU 结构等完整档案，本系统当前没有这些数据的
     * 采编入口（{@code productInfo} 只是本地商品字段）。如实返回失败，避免产生空壳商品。
     */
    @Override
    public ProductSyncResult pushProduct(Map<String, Object> productInfo) {
        ProductSyncResult result = new ProductSyncResult();
        Object sku = productInfo == null ? null : productInfo.get("skuCode");
        result.setSkuCode(sku == null ? null : String.valueOf(sku));
        result.setStatus(0);
        result.setErrorCode("NOT_SUPPORTED");
        result.setErrorMsg("淘宝商品发布需要类目/图片/属性等平台档案，当前未接入商品发布能力；请先在平台建品并配置 external_sku_mapping");
        result.setSyncTimestamp(System.currentTimeMillis());
        return result;
    }

    @Override
    public ProductSyncResult updatePrice(String skuCode, BigDecimal price) {
        ProductSyncResult result = new ProductSyncResult();
        result.setSkuCode(skuCode);
        result.setSyncTimestamp(System.currentTimeMillis());
        try {
            ExternalSkuMapping mapping = requireMapping(skuCode);
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("num_iid", mapping.getExternalProductId());
            params.put("price", price.toPlainString());
            String method = "taobao.item.price.update";
            if (StrUtil.isNotBlank(mapping.getExternalSkuId())) {
                params.put("sku_id", mapping.getExternalSkuId());
                method = "taobao.item.sku.price.update";
            }
            JSONObject resp = call(method, params);
            return success(result, resp.toString());
        } catch (Exception e) {
            return failure(result, e);
        }
    }

    @Override
    public ProductSyncResult updateStatus(String skuCode, Integer status) {
        ProductSyncResult result = new ProductSyncResult();
        result.setSkuCode(skuCode);
        result.setSyncTimestamp(System.currentTimeMillis());
        try {
            ExternalSkuMapping mapping = requireMapping(skuCode);
            String method = Integer.valueOf(1).equals(status)
                    ? "taobao.item.update.listing"
                    : "taobao.item.update.delisting";
            JSONObject resp = call(method, Map.of("num_iid", mapping.getExternalProductId()));
            return success(result, resp.toString());
        } catch (Exception e) {
            return failure(result, e);
        }
    }

    // ========== 回调 ==========

    @Override
    public ExternalOrderDTO handleOrderCallback(String callbackData) {
        // 解析订单回调 JSON（字段契约见 CallbackPayloadParser）；
        // TOP 消息服务的 XML/签名包裹接入时在此扩展，未识别键忽略而非报错
        ExternalOrderDTO dto = CallbackPayloadParser.apply(new ExternalOrderDTO(), callbackData);
        dto.setChannelCode(getChannelCode());
        return dto;
    }

    @Override
    public Map<String, Object> handleRefundCallback(String callbackData) {
        if (StrUtil.isBlank(callbackData)) {
            throw new IllegalArgumentException("退款回调报文为空");
        }
        JSONObject json;
        try {
            json = JSONUtil.parseObj(callbackData);
        } catch (Exception e) {
            throw new IllegalArgumentException("退款回调报文不是合法 JSON: " + e.getMessage(), e);
        }
        return new LinkedHashMap<>(json);
    }

    /**
     * 淘宝消息服务回调签名校验。
     *
     * <p>口径：取消息体第一层字段，按字段名升序拼成 {@code key+value}，前后各拼一次
     * app_secret，MD5 后转大写（与 TOP 文档一致）。<b>未配置 app_secret 时一律拒绝</b>。</p>
     */
    @Override
    public boolean verifyCallbackSignature(String callbackData, String signature) {
        if (StrUtil.isBlank(callbackData) || StrUtil.isBlank(signature)) {
            return false;
        }
        TopConfig cfg = this.config;
        if (cfg == null || StrUtil.isBlank(cfg.appSecret())) {
            log.warn("淘宝回调验签失败：适配器尚未初始化为该渠道配置（无 appSecret）");
            return false;
        }
        JSONObject json;
        try {
            json = JSONUtil.parseObj(callbackData);
        } catch (Exception e) {
            log.warn("淘宝回调验签失败：报文不是 JSON");
            return false;
        }
        String expected = callbackSign(json, cfg.appSecret());
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    // ========== TOP 网关 ==========

    /**
     * 调用 TOP 网关。
     *
     * <p>签名：参数按 key 升序拼 {@code key+value}，前后加 app_secret，MD5 转大写。
     * 平台返回 {@code error_response} 时抛 {@link TaobaoApiException}（带 code/msg），
     * 不做「失败也当成功」的兜底。</p>
     */
    private JSONObject call(String method, Map<String, ?> bizParams) {
        TopConfig cfg = requireConfig();

        TreeMap<String, String> params = new TreeMap<>();
        params.put("app_key", cfg.appKey());
        params.put("method", method);
        params.put("format", "json");
        params.put("v", "2.0");
        params.put("sign_method", "md5");
        params.put("timestamp", DateUtil.format(new Date(), "yyyy-MM-dd HH:mm:ss"));
        params.put("session", cfg.sessionKey());
        bizParams.forEach((key, value) -> {
            if (value != null) {
                params.put(key, String.valueOf(value));
            }
        });

        params.put("sign", topSign(params, cfg.appSecret()));

        String response;
        try {
            Map<String, Object> form = new LinkedHashMap<>();
            params.forEach(form::put);
            response = HttpUtil.post(cfg.endpoint(), form, HTTP_TIMEOUT_MS);
        } catch (Exception e) {
            throw new TaobaoApiException("TOP_NETWORK_ERROR",
                    "调用淘宝网关失败: method=" + method + ", error=" + e.getMessage(), e);
        }
        if (StrUtil.isBlank(response)) {
            throw new TaobaoApiException("TOP_EMPTY_RESPONSE", "淘宝网关返回空响应: method=" + method, null);
        }

        JSONObject json;
        try {
            json = JSONUtil.parseObj(response);
        } catch (Exception e) {
            throw new TaobaoApiException("TOP_BAD_RESPONSE",
                    "淘宝网关返回无法解析: method=" + method + ", body=" + StrUtil.maxLength(response, 500), e);
        }

        JSONObject error = json.getJSONObject("error_response");
        if (error != null) {
            String code = StrUtil.blankToDefault(error.getStr("sub_code"), error.getStr("code"));
            String message = StrUtil.blankToDefault(error.getStr("sub_msg"), error.getStr("msg"));
            throw new TaobaoApiException(code, "淘宝接口返回错误: method=" + method + ", " + message, null);
        }
        return json;
    }

    /**
     * TOP MD5 签名：参数名升序拼 {@code key+value}，前后各加一次 app_secret，MD5 转大写。
     * 包级可见以便单测锁定排序/拼接规则（签名错一个字符，平台全部接口都会失败）。
     */
    static String topSign(TreeMap<String, String> params, String appSecret) {
        StringBuilder beforeSign = new StringBuilder(appSecret);
        params.forEach((key, value) -> beforeSign.append(key).append(value));
        beforeSign.append(appSecret);
        return DigestUtil.md5Hex(beforeSign.toString()).toUpperCase(Locale.ROOT);
    }

    /** 淘宝消息服务回调签名：取第一层字段（排除 sign）按名升序，规则同 TOP MD5。 */
    static String callbackSign(Map<String, ?> payload, String appSecret) {
        TreeMap<String, String> sorted = new TreeMap<>();
        payload.forEach((key, value) -> {
            if (!"sign".equals(key) && value != null) {
                sorted.put(key, String.valueOf(value));
            }
        });
        return topSign(sorted, appSecret);
    }

    /** TOP 网关错误：code 来自平台（如 isv.invalid-app-key），调用方可直接展示/告警。 */
    public static class TaobaoApiException extends RuntimeException {
        private final String code;

        public TaobaoApiException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    // ========== 解析/工具 ==========

    private TopConfig requireConfig() {
        TopConfig cfg = this.config;
        if (cfg == null) {
            throw new IllegalStateException("淘宝渠道尚未初始化：请先保存渠道配置并执行「测试连接」");
        }
        return cfg;
    }

    private ExternalSkuMapping requireMapping(String skuCode) {
        if (StrUtil.isBlank(skuCode)) {
            throw new IllegalArgumentException("SKU 编码不能为空");
        }
        ExternalSkuMapping mapping = skuMappingMapper.selectOne(new LambdaQueryWrapper<ExternalSkuMapping>()
                .eq(ExternalSkuMapping::getChannelCode, CHANNEL_CODE)
                .eq(ExternalSkuMapping::getSkuCode, skuCode)
                .last("LIMIT 1"));
        if (mapping == null || StrUtil.isBlank(mapping.getExternalProductId())) {
            throw new IllegalStateException("SKU 未配置淘宝平台映射: skuCode=" + skuCode
                    + "，请先在 external_sku_mapping 配置平台商品ID");
        }
        return mapping;
    }

    private ProductSyncResult success(ProductSyncResult result, String response) {
        result.setStatus(1);
        result.setStatusMsg("成功");
        result.setResponse(StrUtil.maxLength(response, 2000));
        result.setSyncTimestamp(System.currentTimeMillis());
        return result;
    }

    private ProductSyncResult failure(ProductSyncResult result, Exception e) {
        result.setStatus(0);
        result.setStatusMsg("失败");
        result.setErrorMsg(e.getMessage());
        if (e instanceof TaobaoApiException tae) {
            result.setErrorCode(tae.getCode());
        } else {
            result.setErrorCode("SYNC_FAILED");
        }
        result.setSyncTimestamp(System.currentTimeMillis());
        log.warn("淘宝渠道推送失败: sku={}, error={}", result.getSkuCode(), e.getMessage());
        return result;
    }

    private ExternalOrderDTO toOrderDto(JSONObject trade) {
        ExternalOrderDTO dto = new ExternalOrderDTO();
        dto.setChannelCode(CHANNEL_CODE);
        dto.setExternalOrderId(trade.getStr("tid"));
        dto.setExternalOrderNo(trade.getStr("tid"));
        dto.setExternalStatus(trade.getStr("status"));
        dto.setOrderAmount(trade.getBigDecimal("total_fee"));
        dto.setPaidAmount(trade.getBigDecimal("payment"));
        dto.setDiscountAmount(trade.getBigDecimal("discount_fee"));
        dto.setShippingFee(trade.getBigDecimal("post_fee"));
        dto.setBuyerId(trade.getStr("buyer_open_uid"));
        dto.setBuyerName(trade.getStr("buyer_nick"));
        dto.setReceiverName(trade.getStr("receiver_name"));
        dto.setReceiverPhone(trade.getStr("receiver_mobile"));
        dto.setProvince(trade.getStr("receiver_state"));
        dto.setCity(trade.getStr("receiver_city"));
        dto.setDistrict(trade.getStr("receiver_district"));
        dto.setReceiverAddress(trade.getStr("receiver_address"));
        dto.setBuyerRemark(trade.getStr("buyer_message"));
        dto.setOrderTime(parseTime(trade.getStr("created")));
        dto.setPayTime(parseTime(trade.getStr("pay_time")));

        List<ExternalOrderDTO.ExternalOrderItemDTO> items = new ArrayList<>();
        for (JSONObject order : asObjectList(trade.getJSONObject("orders"), "order")) {
            ExternalOrderDTO.ExternalOrderItemDTO item = new ExternalOrderDTO.ExternalOrderItemDTO();
            item.setExternalProductId(order.getStr("num_iid"));
            item.setExternalSkuId(order.getStr("sku_id"));
            item.setProductTitle(order.getStr("title"));
            item.setProductImage(order.getStr("pic_path"));
            item.setQuantity(order.getInt("num"));
            item.setUnitPrice(order.getBigDecimal("price"));
            item.setPaidPrice(order.getBigDecimal("payment"));
            // 商家编码=本地 SKU：优先 outer_sku_id；单品无 SKU 时用 outer_iid
            String skuCode = StrUtil.blankToDefault(order.getStr("outer_sku_id"), order.getStr("outer_iid"));
            if (StrUtil.isBlank(skuCode)) {
                skuCode = resolveSkuByExternalId(order.getStr("sku_id"), order.getStr("num_iid"));
            }
            item.setSkuCode(skuCode);
            items.add(item);
        }
        dto.setItems(items);
        dto.setRawJson(trade.toString());
        return dto;
    }

    /**
     * 平台行没有商家编码时，用 {@code external_sku_mapping} 反查本地 SKU。
     * 查不到返回 null（转换环节会明确报「商品未映射」）。
     */
    private String resolveSkuByExternalId(String externalSkuId, String externalProductId) {
        if (StrUtil.isBlank(externalSkuId) && StrUtil.isBlank(externalProductId)) {
            return null;
        }
        LambdaQueryWrapper<ExternalSkuMapping> wrapper = new LambdaQueryWrapper<ExternalSkuMapping>()
                .eq(ExternalSkuMapping::getChannelCode, CHANNEL_CODE);
        if (StrUtil.isNotBlank(externalSkuId)) {
            wrapper.eq(ExternalSkuMapping::getExternalSkuId, externalSkuId);
        } else {
            wrapper.eq(ExternalSkuMapping::getExternalProductId, externalProductId);
        }
        ExternalSkuMapping mapping = skuMappingMapper.selectOne(wrapper.last("LIMIT 1"));
        return mapping == null ? null : mapping.getSkuCode();
    }

    /**
     * 兼容 TOP 返回「单对象 vs 数组」两种形态：只返回一条时 {@code order} 是对象而不是数组。
     */
    private static List<JSONObject> asObjectList(JSONObject holder, String key) {
        if (holder == null) {
            return List.of();
        }
        Object raw = holder.get(key);
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof JSONArray array) {
            List<JSONObject> list = new ArrayList<>(array.size());
            for (Object element : array) {
                if (element instanceof JSONObject obj) {
                    list.add(obj);
                } else if (element instanceof Map<?, ?> map) {
                    list.add(JSONUtil.parseObj(map));
                }
            }
            return list;
        }
        if (raw instanceof JSONObject obj) {
            return List.of(obj);
        }
        if (raw instanceof Map<?, ?> map) {
            return List.of(JSONUtil.parseObj(map));
        }
        return List.of();
    }

    private static LocalDateTime parseTime(String value) {
        if (StrUtil.isBlank(value)) {
            return null;
        }
        try {
            return LocalDateTime.parse(value.trim(), DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        } catch (Exception e) {
            return null;
        }
    }

    private static String trim(String value) {
        return StrUtil.isBlank(value) ? null : value.trim();
    }

    /** 日志脱敏：只保留前 4 位 */
    private static String mask(String value) {
        if (StrUtil.isBlank(value) || value.length() <= 4) {
            return "****";
        }
        return value.substring(0, 4) + "****";
    }
}
