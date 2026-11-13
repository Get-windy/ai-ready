package cn.aiedge.trade.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.PageResult;
import cn.aiedge.trade.channel.ExternalChannelAdapter;
import cn.aiedge.trade.entity.ExternalChannelConfig;
import cn.aiedge.trade.mapper.ExternalChannelConfigMapper;
import cn.aiedge.trade.service.ChannelConfigService;
import cn.aiedge.trade.service.ExternalOrderService;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 渠道配置服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelConfigServiceImpl implements ChannelConfigService {

    private static final DateTimeFormatter TOP_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 首次同步无 lastSyncTime 时回溯的天数 */
    private static final int FIRST_SYNC_DAYS = 7;

    private final ExternalChannelConfigMapper mapper;
    private final ExternalOrderService externalOrderService;
    private final List<ExternalChannelAdapter> adapters;

    private Map<String, ExternalChannelAdapter> adapterMap;

    private ExternalChannelAdapter adapterOf(String channelCode) {
        if (adapterMap == null) {
            adapterMap = adapters.stream()
                    .collect(Collectors.toMap(ExternalChannelAdapter::getChannelCode, Function.identity()));
        }
        ExternalChannelAdapter adapter = adapterMap.get(channelCode);
        if (adapter == null) {
            throw BusinessException.badRequest("不支持的渠道: " + channelCode);
        }
        return adapter;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExternalChannelConfig create(ExternalChannelConfig config) {
        config.setStatus(1);
        config.setSyncEnabled(0);
        mapper.insert(config);
        log.info("创建渠道配置: id={}, code={}", config.getId(), config.getChannelCode());
        return config;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExternalChannelConfig update(Long id, ExternalChannelConfig config) {
        ExternalChannelConfig existing = mapper.selectById(id);
        if (existing == null) {
            throw BusinessException.notFound("渠道配置不存在: " + id);
        }
        config.setId(id);
        mapper.updateById(config);
        log.info("更新渠道配置: id={}", id);
        return mapper.selectById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        mapper.deleteById(id);
        log.info("删除渠道配置: id={}", id);
    }

    @Override
    public ExternalChannelConfig get(Long id) {
        return mapper.selectById(id);
    }

    @Override
    public ExternalChannelConfig getByCode(String channelCode) {
        LambdaQueryWrapper<ExternalChannelConfig> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ExternalChannelConfig::getChannelCode, channelCode);
        return mapper.selectOne(wrapper);
    }

    @Override
    public List<ExternalChannelConfig> listEnabled() {
        LambdaQueryWrapper<ExternalChannelConfig> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ExternalChannelConfig::getStatus, 1);
        return mapper.selectList(wrapper);
    }

    @Override
    public PageResult<ExternalChannelConfig> pageChannels(Integer pageNum, Integer pageSize, String keyword,
                                                          String channelType, Integer syncEnabled, Integer status) {
        LambdaQueryWrapper<ExternalChannelConfig> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(ExternalChannelConfig::getChannelCode, kw)
                    .or().like(ExternalChannelConfig::getChannelName, kw));
        }
        wrapper.eq(StringUtils.hasText(channelType), ExternalChannelConfig::getChannelType, channelType);
        wrapper.eq(syncEnabled != null, ExternalChannelConfig::getSyncEnabled, syncEnabled);
        wrapper.eq(status != null, ExternalChannelConfig::getStatus, status);
        // 渠道编码升序（与 CHANNEL_CODE_MAP 枚举顺序一致），末尾用 id 兜底保证分页稳定
        wrapper.orderByAsc(ExternalChannelConfig::getChannelCode).orderByAsc(ExternalChannelConfig::getId);

        Page<ExternalChannelConfig> page = mapper.selectPage(
                new Page<>(pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(),
                pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize);
    }

    @Override
    public Map<String, Object> statChannels() {
        // 单条聚合 SQL（COUNT + FILTER），tenant_id 由租户插件注入；无行时返回全 0，不回退当前页口径
        Map<String, Object> row = mapper.statChannels();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", longOf(row, "total"));
        out.put("enabledCount", longOf(row, "enabledCount"));
        out.put("syncEnabledCount", longOf(row, "syncEnabledCount"));
        out.put("abnormalCount", longOf(row, "abnormalCount"));
        return out;
    }

    /** 聚合列取值：PostgreSQL COUNT 返回 bigint，统一转为 long，缺失记 0 */
    private static long longOf(Map<String, Object> row, String key) {
        if (row == null) {
            return 0L;
        }
        Object value = row.get(key);
        return value instanceof Number ? ((Number) value).longValue() : 0L;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void toggleStatus(Long id, boolean enabled) {
        ExternalChannelConfig config = mapper.selectById(id);
        if (config == null) {
            throw BusinessException.notFound("渠道配置不存在: " + id);
        }
        config.setStatus(enabled ? 1 : 0);
        mapper.updateById(config);
        log.info("切换渠道状态: id={}, enabled={}", id, enabled);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateToken(Long id, String accessToken, String refreshToken, Long expireTime) {
        ExternalChannelConfig config = mapper.selectById(id);
        if (config == null) {
            throw BusinessException.notFound("渠道配置不存在: " + id);
        }
        config.setAccessToken(accessToken);
        config.setRefreshToken(refreshToken);
        if (expireTime != null) {
            config.setTokenExpireTime(LocalDateTime.now().plusSeconds(expireTime));
        }
        mapper.updateById(config);
        log.info("更新渠道Token: id={}", id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateSyncTime(Long id) {
        ExternalChannelConfig config = mapper.selectById(id);
        if (config == null) {
            throw BusinessException.notFound("渠道配置不存在: " + id);
        }
        config.setLastSyncTime(LocalDateTime.now());
        mapper.updateById(config);
    }

    /**
     * 初始化/测试渠道连接。
     *
     * <p>此前这里只打一行日志就 {@code return true}，管理端「测试连接」永远成功。
     * 现在委托适配器真实调用平台（淘宝：{@code taobao.user.seller.get}；ERP 对接：校验密钥），
     * 失败把平台原因原样带回，未接入的适配器也必须显式失败。</p>
     */
    @Override
    public boolean initializeChannel(Long id) {
        ExternalChannelConfig config = mapper.selectById(id);
        if (config == null) {
            throw BusinessException.notFound("渠道配置不存在: " + id);
        }
        ExternalChannelAdapter adapter = adapterOf(config.getChannelCode());
        try {
            adapter.initialize(parseConfig(config));
        } catch (Exception e) {
            log.warn("渠道连接失败: id={}, code={}, error={}", id, config.getChannelCode(), e.getMessage());
            throw BusinessException.badRequest("渠道连接失败：" + e.getMessage());
        }
        if (!adapter.isConnected()) {
            throw BusinessException.badRequest("渠道连接失败：适配器未建立可用连接（" + config.getChannelCode() + "）");
        }
        log.info("渠道连接验证通过: id={}, code={}", id, config.getChannelCode());
        return true;
    }

    /**
     * 同步渠道数据。
     *
     * <p>此前恒返回「同步完成、0 条」，运维无法区分「平台确实没新单」与「压根没调接口」。
     * 现在调用 {@link ExternalOrderService#pullOrders} 拉取真实订单并返回实际条数；
     * 渠道没有商品拉取能力时明确标注 {@code productSyncSupported=false}，
     * 不把 0 条商品包装成「同步成功」。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> syncChannelData(Long id) {
        ExternalChannelConfig config = mapper.selectById(id);
        if (config == null) {
            throw BusinessException.notFound("渠道配置不存在: " + id);
        }
        if (!Integer.valueOf(1).equals(config.getStatus())) {
            throw BusinessException.badRequest("渠道未启用，无法同步");
        }

        ExternalChannelAdapter adapter = adapterOf(config.getChannelCode());
        if (!adapter.isConnected()) {
            // 无状态适配器（如淘宝）需要先把渠道配置注入后才可调用
            try {
                adapter.initialize(parseConfig(config));
            } catch (Exception e) {
                throw BusinessException.badRequest("渠道未连接，无法同步：" + e.getMessage());
            }
        }
        if (!adapter.isConnected()) {
            throw BusinessException.badRequest("渠道未连接，无法同步：" + config.getChannelCode());
        }

        LocalDateTime from = config.getLastSyncTime() != null
                ? config.getLastSyncTime()
                : LocalDateTime.now().minusDays(FIRST_SYNC_DAYS);
        LocalDateTime to = LocalDateTime.now();
        String start = from.format(TOP_TIME);
        String end = to.format(TOP_TIME);

        log.info("开始同步渠道数据: id={}, code={}, range=[{}, {}]",
                id, config.getChannelCode(), start, end);

        int syncedOrders = externalOrderService.pullOrders(config.getChannelCode(), start, end);
        updateSyncTime(id);

        Map<String, Object> result = new HashMap<>();
        result.put("channelId", id);
        result.put("channelCode", config.getChannelCode());
        result.put("syncTime", LocalDateTime.now());
        result.put("startTime", start);
        result.put("endTime", end);
        result.put("syncedOrders", syncedOrders);
        // 当前适配器接口没有「从平台拉商品」的能力，如实返回 0 并标注不支持，
        // 避免前端把「0 条商品」当成平台侧确实没有商品。
        result.put("syncedProducts", 0);
        result.put("productSyncSupported", false);
        result.put("message", "订单同步完成：" + syncedOrders + " 条；商品同步能力未接入");

        log.info("渠道数据同步完成: id={}, orders={}", id, syncedOrders);
        return result;
    }

    /**
     * 渠道配置 → 适配器入参。{@code config_json} 中的字符串键会合并进来
     *（如 ERP 对接的 webhookUrl），显式列字段优先。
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
}
