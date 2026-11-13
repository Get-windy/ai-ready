package cn.aiedge.trade.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.PageResult;
import cn.aiedge.common.utils.TimeParsers;
import cn.aiedge.trade.channel.CallbackPayloadParser;
import cn.aiedge.trade.channel.ExternalChannelAdapter;
import cn.aiedge.trade.dto.ExternalOrderDTO;
import cn.aiedge.trade.entity.ExternalChannelConfig;
import cn.aiedge.trade.entity.ExternalOrderRaw;
import cn.aiedge.trade.mapper.ExternalChannelConfigMapper;
import cn.aiedge.trade.mapper.ExternalOrderRawMapper;
import cn.aiedge.trade.service.ExternalOrderService;
import cn.aiedge.trade.spi.ExternalOrderConverter;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ExternalOrderServiceImpl implements ExternalOrderService {

    private final ExternalOrderRawMapper rawMapper;
    private final ExternalChannelConfigMapper configMapper;
    private final List<ExternalChannelAdapter> adapters;
    /**
     * 销售订单转换器（erp-sales 提供实现）。可选注入：模块缺失时 getIfAvailable() 返回 null，
     * 转换会明确失败，而不是继续伪造 internalOrderId。
     */
    private final ObjectProvider<ExternalOrderConverter> orderConverterProvider;

    private Map<String, ExternalChannelAdapter> adapterMap;

    private Map<String, ExternalChannelAdapter> getAdapterMap() {
        if (adapterMap == null) {
            adapterMap = adapters.stream()
                    .collect(Collectors.toMap(ExternalChannelAdapter::getChannelCode, Function.identity()));
        }
        return adapterMap;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExternalOrderRaw receiveCallback(String channelCode, String callbackData) {
        // 幂等校验 - 先解析订单ID
        ExternalChannelAdapter adapter = getAdapterMap().get(channelCode);
        if (adapter == null) {
            throw BusinessException.badRequest("不支持的渠道: " + channelCode);
        }

        // 回调验签由 OpenApiAuthInterceptor 在进入控制器前统一完成
        //（HMAC-SHA256 + X-Api-Key/X-Timestamp/X-Sign）；此处不再重复校验，
        // 也不保留「收下 signature 却从不使用」的假安全注释。

        ExternalOrderDTO dto = adapter.handleOrderCallback(callbackData);

        // 外部订单号缺失时：先从原始报文兜底提取，仍缺则给出**明确业务错误**，
        // 避免直接落到 external_order_raw.external_order_id NOT NULL 约束（表现为 500）
        String externalOrderId = dto == null ? null : dto.getExternalOrderId();
        if (!StringUtils.hasText(externalOrderId)) {
            externalOrderId = CallbackPayloadParser.extractOrderId(callbackData);
        }
        if (!StringUtils.hasText(externalOrderId)) {
            throw BusinessException.badRequest("回调报文缺少外部订单号（externalOrderId）");
        }
        if (dto == null) {
            dto = new ExternalOrderDTO();
        }
        dto.setExternalOrderId(externalOrderId);

        // 检查是否已存在
        if (existsByExternalId(channelCode, externalOrderId)) {
            log.warn("订单已存在,忽略重复回调: {}", externalOrderId);
            return rawMapper.selectOne(new LambdaQueryWrapper<ExternalOrderRaw>()
                    .eq(ExternalOrderRaw::getChannelCode, channelCode)
                    .eq(ExternalOrderRaw::getExternalOrderId, externalOrderId));
        }

        // 保存原始数据
        ExternalOrderRaw raw = new ExternalOrderRaw();
        raw.setChannelCode(channelCode);
        raw.setExternalOrderId(externalOrderId);
        raw.setRawData(callbackData);
        raw.setReceiveTime(LocalDateTime.now());
        raw.setProcessStatus(0);
        raw.setRetryCount(0);
        rawMapper.insert(raw);

        log.info("接收外部订单回调: channel={}, externalOrderId={}", channelCode, dto.getExternalOrderId());
        return raw;
    }

    @Override
    public int pullOrders(String channelCode, String startTime, String endTime) {
        ExternalChannelAdapter adapter = getAdapterMap().get(channelCode);
        if (adapter == null) {
            throw BusinessException.badRequest("不支持的渠道: " + channelCode);
        }

        ExternalChannelConfig config = configMapper.selectOne(
                new LambdaQueryWrapper<ExternalChannelConfig>()
                        .eq(ExternalChannelConfig::getChannelCode, channelCode));

        if (config == null || !Integer.valueOf(1).equals(config.getSyncEnabled())) {
            log.warn("渠道未配置或未启用同步: {}", channelCode);
            return 0;
        }

        // 初始化/刷新Token；初始化后仍不可用则明确失败，
        // 不能把「压根没连上」当成「平台没有新订单」返回 0
        if (!adapter.isConnected()) {
            adapter.initialize(parseConfig(config));
        }
        if (!adapter.isConnected()) {
            throw new IllegalStateException("渠道未连接，无法拉取订单: " + channelCode);
        }

        List<ExternalOrderDTO> orders = adapter.pullOrders(startTime, endTime, 100);
        int count = 0;

        for (ExternalOrderDTO dto : orders) {
            if (!existsByExternalId(channelCode, dto.getExternalOrderId())) {
                ExternalOrderRaw raw = new ExternalOrderRaw();
                raw.setChannelCode(channelCode);
                raw.setExternalOrderId(dto.getExternalOrderId());
                raw.setRawData(dto.getRawJson());
                raw.setReceiveTime(LocalDateTime.now());
                raw.setProcessStatus(0);
                rawMapper.insert(raw);
                count++;
            }
        }

        // 更新同步时间
        config.setLastSyncTime(LocalDateTime.now());
        configMapper.updateById(config);

        log.info("拉取外部订单: channel={}, count={}", channelCode, count);
        return count;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int processRawOrders(int limit) {
        List<ExternalOrderRaw> pending = rawMapper.selectPending(0, limit);
        int successCount = 0;

        for (ExternalOrderRaw raw : pending) {
            try {
                Long internalId = convertAndSave(raw.getId());
                if (internalId != null) {
                    successCount++;
                }
            } catch (Exception e) {
                log.error("处理订单失败: rawId={}, error={}", raw.getId(), e.getMessage());
                // convertAndSave 是 REQUIRES_NEW：它回滚后本事务仍可正常记录失败状态
                raw.setProcessStatus(3);
                raw.setErrorMsg(truncate(e.getMessage(), 2000));
                raw.setRetryCount((raw.getRetryCount() == null ? 0 : raw.getRetryCount()) + 1);
                rawMapper.updateById(raw);
            }
        }

        return successCount;
    }

    /**
     * 将原始订单转换为内部销售订单。
     *
     * <p>此前这里只把 {@code internalOrderId} 设成当前时间戳并标记「已入库」，从未创建
     * {@code SaleOrder} —— 台账里看着导入成功，业务上根本没有这张单。现在委托
     * {@link ExternalOrderConverter}（erp-sales 实现）真实落库；未部署实现时明确失败。</p>
     *
     * <p>REQUIRES_NEW：单条转换失败只回滚这一条，调用方（{@link #processRawOrders}）
     * 才能把失败状态与重试次数落库。</p>
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public Long convertAndSave(Long rawId) {
        ExternalOrderRaw raw = rawMapper.selectById(rawId);
        if (raw == null) {
            throw new BusinessException("原始订单不存在: " + rawId);
        }

        ExternalChannelAdapter adapter = getAdapterMap().get(raw.getChannelCode());
        if (adapter == null) {
            throw new BusinessException("不支持的渠道: " + raw.getChannelCode());
        }

        ExternalOrderConverter converter = orderConverterProvider.getIfAvailable();
        if (converter == null) {
            throw new BusinessException("未部署外部订单转换器（erp-sales 模块缺失），无法转为销售订单");
        }

        // 解析原始数据；外部单号以落库值为准（回调/拉取时已做过兜底提取）
        ExternalOrderDTO dto = adapter.handleOrderCallback(raw.getRawData());
        if (dto == null) {
            throw new BusinessException("外部订单报文无法解析: rawId=" + rawId);
        }
        dto.setExternalOrderId(raw.getExternalOrderId());

        ExternalChannelConfig config = configMapper.selectOne(
                new LambdaQueryWrapper<ExternalChannelConfig>()
                        .eq(ExternalChannelConfig::getChannelCode, raw.getChannelCode())
                        .last("LIMIT 1"));
        Map<String, String> configMap = config == null ? Map.of() : parseConfig(config);

        Long tenantId = raw.getTenantId() != null ? raw.getTenantId()
                : (config == null ? null : config.getTenantId());

        Long internalOrderId = converter.convert(new ExternalOrderConverter.ExternalOrderConversionRequest(
                raw.getChannelCode(),
                config == null ? raw.getChannelCode() : config.getChannelName(),
                getOrderSource(raw.getChannelCode()),
                tenantId,
                parseLong(configMap.get("defaultCustomerId")),
                parseLong(configMap.get("defaultWarehouseId")),
                dto));

        raw.setProcessStatus(2);
        raw.setInternalOrderId(internalOrderId);
        raw.setErrorMsg(null);
        rawMapper.updateById(raw);

        log.info("订单转换入库成功: rawId={}, internalOrderId={}", rawId, internalOrderId);
        return internalOrderId;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean retry(Long rawId) {
        ExternalOrderRaw raw = rawMapper.selectById(rawId);
        if (raw == null) {
            throw BusinessException.notFound("原始订单不存在: " + rawId);
        }
        if (raw.getRetryCount() != null && raw.getRetryCount() >= 5) {
            log.warn("订单重试次数超限: rawId={}", rawId);
            return false;
        }

        raw.setProcessStatus(0);
        raw.setErrorMsg(null);
        rawMapper.updateById(raw);

        return true;
    }

    @Override
    public PageResult<ExternalOrderRaw> pageRawOrders(Integer pageNum, Integer pageSize, String channelCode, Integer status) {
        return pageRawOrders(pageNum, pageSize, channelCode, status, null, null, null);
    }

    @Override
    public PageResult<ExternalOrderRaw> pageRawOrders(Integer pageNum, Integer pageSize, String channelCode, Integer status,
                                                      String externalOrderId, String startTime, String endTime) {
        LambdaQueryWrapper<ExternalOrderRaw> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.hasText(channelCode), ExternalOrderRaw::getChannelCode, channelCode);
        wrapper.eq(status != null, ExternalOrderRaw::getProcessStatus, status);
        wrapper.like(StringUtils.hasText(externalOrderId), ExternalOrderRaw::getExternalOrderId, externalOrderId);
        LocalDateTime from = TimeParsers.parse(startTime);
        LocalDateTime to = TimeParsers.parse(endTime);
        wrapper.ge(from != null, ExternalOrderRaw::getReceiveTime, from);
        // 结束时间只传日期（00:00:00）时按「含当日」处理，与库存同步台账口径一致
        wrapper.lt(to != null, ExternalOrderRaw::getReceiveTime,
                to != null && to.toLocalTime().equals(java.time.LocalTime.MIDNIGHT) ? to.plusDays(1) : to);
        wrapper.orderByDesc(ExternalOrderRaw::getReceiveTime).orderByDesc(ExternalOrderRaw::getId);

        Page<ExternalOrderRaw> page = rawMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    @Override
    public int countPending(String channelCode) {
        return rawMapper.countPending(channelCode);
    }

    @Override
    public Map<String, Object> statExternalOrders() {
        long pending = 0L;
        long processed = 0L;
        long failed = 0L;
        // 单条 GROUP BY 聚合（tenant_id 由租户插件注入），不在应用层按当前页累加
        for (Map<String, Object> row : rawMapper.countByProcessStatus()) {
            long count = row.get("count") instanceof Number ? ((Number) row.get("count")).longValue() : 0L;
            int status = row.get("processStatus") instanceof Number ? ((Number) row.get("processStatus")).intValue() : -1;
            switch (status) {
                case 0 -> pending += count;
                case 1, 2 -> processed += count; // 1已转换 / 2已入库 均属「已处理」
                case 3 -> failed += count;
                default -> pending += count; // 状态为空的历史数据按「待处理」计
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", pending + processed + failed);
        out.put("pendingCount", pending);
        out.put("processedCount", processed);
        out.put("failedCount", failed);
        return out;
    }

    @Override
    public boolean existsByExternalId(String channelCode, String externalOrderId) {
        return rawMapper.existsByExternalId(channelCode, externalOrderId);
    }

    /**
     * 渠道配置 → 适配器/转换器入参。{@code config_json} 中的字符串键会合并进来
     *（defaultCustomerId / defaultWarehouseId / webhookUrl 等），显式列字段优先。
     */
    private Map<String, String> parseConfig(ExternalChannelConfig config) {
        Map<String, String> map = new HashMap<>();
        if (StringUtils.hasText(config.getConfigJson())) {
            try {
                JSONObject json = JSONUtil.parseObj(config.getConfigJson());
                for (Map.Entry<String, Object> entry : json.entrySet()) {
                    if (entry.getValue() != null) {
                        map.put(entry.getKey(), String.valueOf(entry.getValue()));
                    }
                }
            } catch (Exception e) {
                log.warn("渠道 configJson 解析失败: id={}, error={}", config.getId(), e.getMessage());
            }
        }
        putIfHasText(map, "apiEndpoint", config.getApiEndpoint());
        putIfHasText(map, "appId", config.getAppId());
        putIfHasText(map, "appSecret", config.getAppSecret());
        putIfHasText(map, "accessToken", config.getAccessToken());
        return map;
    }

    private static void putIfHasText(Map<String, String> map, String key, String value) {
        if (StringUtils.hasText(value)) {
            map.put(key, value);
        }
    }

    private static Long parseLong(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }

    private Integer getOrderSource(String channelCode) {
        // 渠道编码转换为订单来源
        switch (channelCode) {
            case "TAOBAO": return 2;
            case "JD": return 2;
            case "PDD": return 2;
            case "DOUYIN": return 2;
            case "WECHAT_MINI": return 5;
            case "SELF_MALL": return 2;
            case "POS": return 3;
            case "ERP_API": return 1;
            default: return 2;
        }
    }
}