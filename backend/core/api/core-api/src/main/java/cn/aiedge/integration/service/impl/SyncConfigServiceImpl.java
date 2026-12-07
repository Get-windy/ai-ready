package cn.aiedge.integration.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.integration.crypto.SyncCredCipher;
import cn.aiedge.integration.dto.SyncOpsDtos;
import cn.aiedge.integration.ipaas.service.IpaasPaging;
import cn.aiedge.integration.mapper.SyncConfigAuditMapper;
import cn.aiedge.integration.mapper.SyncDataSourceConfigMapper;
import cn.aiedge.integration.mapper.SyncSchemaDriftMapper;
import cn.aiedge.integration.model.SyncConfigAudit;
import cn.aiedge.integration.model.SyncDataSourceConfig;
import cn.aiedge.integration.service.SyncConfigService;
import cn.aiedge.integration.service.SyncEngineLauncher;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 同步数据源配置服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class SyncConfigServiceImpl implements SyncConfigService {

    private final SyncDataSourceConfigMapper configMapper;

    /** 引擎不在就热启动它（见 SyncEngineLauncher 的类注释） */
    private final SyncEngineLauncher engineLauncher;

    /** 配置变更审计（{@code sync_config_audit}，见 V11.759.0） */
    private final SyncConfigAuditMapper auditMapper;

    /**
     * 源端字段漂移（{@code sync_schema_drift}）。
     *
     * <p>读 + 一个受控写动作「标记已处理」（{@link #resolveSchemaDrift}）；漂移行本身的
     * 产生仍归引擎巡检。</p>
     */
    private final SyncSchemaDriftMapper schemaDriftMapper;

    /** 只用来把操作人 id 换成显示名写进审计（{@code actor_name} 是快照，用户改名后仍可追溯） */
    private final SysUserMapper userMapper;

    @Value("${sync-engine.api-url:http://127.0.0.1:9800}")
    private String syncEngineApiUrl;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ObjectMapper objectMapper = new ObjectMapper();

    // ==================== 支持的导入系统列表 ====================

    /**
     * 降级清单：仅在同步引擎不可达时使用。
     *
     * <p>⚠️ 这里的 bill_type 编码语义必须与同步引擎的
     * {@code adapters/sources/__init__.py} 注册表**逐字一致**；
     * 真源在引擎那边，本清单只是引擎掉线时的只读兜底。</p>
     */
    private static final List<Map<String, Object>> FALLBACK_SOURCES = List.of(
            Map.ofEntries(
                    Map.entry("systemCode", "ql361"),
                    Map.entry("systemName", "来肯云商"),
                    Map.entry("description", "来肯企汇 ERP（ql361.com）"),
                    Map.entry("defaultBaseUrl", "https://www.ql361.com"),
                    // 与同步引擎的 SOURCE_REGISTRY 逐字一致。清单与名称来自**实际拉数据核对**
                    // （tools/ql361-billtype-scan.py + ql361-billtype-identify.py），
                    // 不是靠猜：2026-09-28 扫描发现原先这 19 种里 8 种名称是错的
                    // （901 实为「提现存现转款单」、903 实为「费用单」、904 实为「其他收入单」…），
                    // 且漏了 10 种有数据的类型。
                    Map.entry("billTypes", List.of(
                            // 销售
                            Map.of("code", "601", "name", "销售出库单"),
                            Map.of("code", "602", "name", "销售退货单"),
                            Map.of("code", "603", "name", "销售换货单"),
                            Map.of("code", "604", "name", "销售订单"),
                            Map.of("code", "605", "name", "销售退货申请单"),
                            Map.of("code", "607", "name", "零售单"),
                            Map.of("code", "612", "name", "预订货单"),
                            // 采购
                            Map.of("code", "501", "name", "采购入库单"),
                            Map.of("code", "502", "name", "采购退货单"),
                            Map.of("code", "504", "name", "采购订单"),
                            // 508 采购费用分摊：分摊进入库成本，引擎已登记（2026-10-15）
                            Map.of("code", "508", "name", "采购费用分摊单"),
                            // 库存
                            Map.of("code", "702", "name", "调拨单"),
                            Map.of("code", "705", "name", "报损单"),
                            Map.of("code", "706", "name", "报溢单"),
                            Map.of("code", "707", "name", "成本调价单"),
                            Map.of("code", "709", "name", "抽盘"),
                            Map.of("code", "711", "name", "其他出库单"),
                            // 715 借出 / 733 组装：引擎已登记。此前漏在本兜底清单里，
                            // 导致配置勾选后保存前校验误报「未知的单据类型编码」。
                            // ⚠️ 新增引擎单据类型时必须同步这里（真源：引擎 SOURCE_REGISTRY）。
                            Map.of("code", "715", "name", "借出单"),
                            Map.of("code", "733", "name", "组装单"),
                            // 资金 / 往来
                            Map.of("code", "801", "name", "收款单"),
                            Map.of("code", "802", "name", "付款单"),
                            Map.of("code", "803", "name", "应收增加单"),
                            Map.of("code", "804", "name", "应收减少单"),
                            Map.of("code", "805", "name", "应付增加单"),
                            Map.of("code", "806", "name", "应付减少单"),
                            Map.of("code", "807", "name", "预收款单"),
                            Map.of("code", "808", "name", "预付款单"),
                            Map.of("code", "809", "name", "预订货收款单"),
                            // 财务
                            Map.of("code", "901", "name", "提现存现转款单"),
                            Map.of("code", "903", "name", "费用单"),
                            Map.of("code", "904", "name", "其他收入单"))),
                    Map.entry("billGroups", List.of(
                            Map.of("key", "销售数据", "label", "销售数据", "billTypes", List.of("601", "602", "603", "604", "605", "607", "612")),
                            Map.of("key", "采购数据", "label", "采购数据", "billTypes", List.of("501", "502", "504", "508")),
                            Map.of("key", "库存数据", "label", "库存数据", "billTypes", List.of("702", "705", "706", "707", "709", "711", "715", "733")),
                            Map.of("key", "资金往来", "label", "资金往来", "billTypes", List.of("801", "802", "803", "804", "805", "806", "807", "808", "809")),
                            // 905（对方会计凭证）已停用（2026-10-18）：本系统总账由业务单据自算，
                            // 不再同步对方凭证，也不在可选清单里暴露，避免被重新勾选。
                            Map.of("key", "财务单据", "label", "财务单据", "billTypes", List.of("901", "903", "904"))))
            )
    );

    // ==================== 获取当前租户 ====================

    private Long getCurrentTenantId() {
        // 从 SaToken 会话中获取当前租户ID
        try {
            Object tenantId = StpUtil.getSession().get("tenantId");
            if (tenantId instanceof Number) {
                return ((Number) tenantId).longValue();
            }
        } catch (Exception e) {
            // 忽略未登录异常
        }
        // 默认租户（单租户模式）
        return 1L;
    }

    private Long getCurrentUserId() {
        try {
            return StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return 0L;
        }
    }

    // ==================== CRUD ====================

    /**
     * 系统切换阶段的取值域 —— 与迁移 `V11.631.0__Add_Sync_Phase.sql` 的 CHECK 约束、
     * 引擎 `core/db.py` 的 `PHASES` 是**同一份口径**，改一处必须改三处。
     */
    private static final java.util.Set<String> PHASES =
            java.util.Set.of("external_primary", "dual", "internal_only");

    /** 阶段默认值：保持改造前的同步行为（阶段推进必须是租户的显式动作，不能靠默认值猜）。 */
    private static final String DEFAULT_PHASE = "external_primary";

    /**
     * 校验切换阶段取值。
     *
     * <p>为什么 Java 侧也校验一遍：DB 的 CHECK 约束确实能挡住非法值，但报出来是
     * 一个没有业务语意的 PSQLException；这里先拦一次，前端能拿到人话。</p>
     */
    private static void validatePhase(String phase) {
        if (phase != null && !PHASES.contains(phase)) {
            throw new BusinessException("切换阶段取值非法：" + phase
                    + "（可选 external_primary=外链为准 / dual=双系统并行 / internal_only=只用本系统）");
        }
    }

    @Override
    public SyncDataSourceConfig createConfig(SyncDataSourceConfig config) {
        Long tenantId = getCurrentTenantId();

        // 检查是否已存在同类型的配置
        SyncDataSourceConfig existing = configMapper.selectByTenantAndSource(tenantId, config.getSourceType());
        if (existing != null) {
            throw new BusinessException("该导入系统类型已配置，请编辑现有配置");
        }

        // 设置默认值
        config.setTenantId(tenantId);
        if (config.getSyncMode() == null) config.setSyncMode("incremental");
        if (config.getSyncCron() == null) config.setSyncCron("*/30 * * * *");
        if (config.getHeartbeatInterval() == null) config.setHeartbeatInterval(300);
        if (config.getBillTypes() == null) {
            config.setBillTypes(defaultBillTypesFor(config.getSourceType()));
        }
        // 平台地址：**系统内置**，不从租户输入（2026-10-03 用户口径：「外链平台的同步代码是系统开发的、
        // 以后可以复用的、系统测试通过的通用代码，所以不用配置同步平台的网站等」）。
        // 值取自来源注册表（FALLBACK_SOURCES 的 defaultBaseUrl，与引擎注册表逐字一致），
        // 不再在这里写死字面量 —— 之前是 `"https://www.ql361.com"` 直接内联在本方法里。
        if (config.getBaseUrl() == null || config.getBaseUrl().isBlank()) {
            config.setBaseUrl(defaultBaseUrlFor(config.getSourceType()));
        }
        // 字段映射方案默认 default（= 平台通用映射，全租户共用那套）
        if (config.getMappingProfile() == null) config.setMappingProfile("default");
        // 验证同步条数：默认 0 = 不限（正式同步）；填 >0 时每类单据只同步这么多条
        if (config.getVerifyLimit() == null) config.setVerifyLimit(0);
        if (config.getStatus() == null) config.setStatus(1);
        // 自动同步开关：**默认关**（R6 —— 显式停止后不会自己重启；新建时也不会悄悄打开）。
        // 请求里若显式要开启，落库前必须过配置完整性校验（R5），见本方法末尾。
        // **每个租户只能有一条同步配置**（用户口径 2026-10-15：「同租户配了多条同平台配置，
        // 或者同时多个不同同步平台配置，应该不能允许，这会出现数据错误」）。
        // 多条会各自跑一轮：同平台同账号时 ql361「后登录踢前登录」⇒ 互相踢；
        // 不同平台之间也会争同一个出口 IP 的配额 ⇒ 谁覆盖谁不确定。
        // DB 侧另有部分唯一索引 uk_sync_ds_tenant_alive 兜底（防绕过服务层）。
        Long owner = getCurrentTenantId();
        Long aliveCount = configMapper.selectCount(Wrappers.<SyncDataSourceConfig>lambdaQuery()
                .eq(SyncDataSourceConfig::getTenantId, owner));
        if (aliveCount != null && aliveCount > 0) {
            throw new BusinessException("每个租户只能配置一个外链同步平台。"
                    + "如需更换平台，请先删除现有配置（或先清除它的账号口令）");
        }

        if (config.getAutoSyncEnabled() == null) config.setAutoSyncEnabled(0);
        // 切换阶段：默认「外链为准」= 行为与改造前一致；非法值在这里拦成人话（别留给 DB 的 CHECK）
        if (config.getPhase() == null) config.setPhase(DEFAULT_PHASE);
        validatePhase(config.getPhase());
        // 同步方向**恒定**为入站（外部平台 → 本系统）：迁移期我们只是外部平台的只读消费者，
        // 绝不写回外部平台（用户 2026-09-27 裁定）。忽略请求体里的 syncDirection。
        config.setSyncDirection("inbound");
        if (config.getDisplayName() == null) {
            config.setDisplayName(getSourceDisplayName(config.getSourceType()));
        }

        // 口令落库前加密（缺 SYNC_CRED_KEY 时原样返回明文 —— 见 SyncCredCipher 的取舍说明）
        config.setSourcePassword(SyncCredCipher.encrypt(config.getSourcePassword()));

        // 请求里直接要开启自动同步的话，先过完整性校验（R5：启用同步必须先设置好配置）
        if (config.getAutoSyncEnabled() == 1) {
            validateAutoSyncReady(config);
        }

        config.setCreateBy(getCurrentUserId());
        config.setCreateTime(LocalDateTime.now());
        config.setUpdateTime(LocalDateTime.now());

        configMapper.insert(config);
        log.info("创建同步配置: tenantId={}, sourceType={}, id={}", tenantId, config.getSourceType(), config.getId());
        return config;
    }

    @Override
    public SyncDataSourceConfig updateConfig(Long id, SyncDataSourceConfig config) {
        SyncDataSourceConfig existing = configMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException("配置不存在");
        }
        // 变更前先给高影响字段留一份快照：下面会就地改 existing，
        // 改完就再也取不到「改前是什么」了（审计要的是 old → new 这一对）。
        Map<String, String> before = snapshotAuditedFields(existing);

        // 仅更新允许修改的字段
        if (config.getSourceUsername() != null) existing.setSourceUsername(config.getSourceUsername());
        // 口令：只有提交了**非空**新口令才加密覆盖。前端「留空 = 不修改」是**不提交该字段**（null），
        // 这里保留 null 即沿用旧值；同时挡掉空串，免得把密文写成一个空口令。
        if (config.getSourcePassword() != null && !config.getSourcePassword().isBlank()) {
            existing.setSourcePassword(SyncCredCipher.encrypt(config.getSourcePassword()));
        }
        if (config.getBaseUrl() != null) existing.setBaseUrl(config.getBaseUrl());
        if (config.getDisplayName() != null) existing.setDisplayName(config.getDisplayName());
        if (config.getSyncMode() != null) existing.setSyncMode(config.getSyncMode());
        if (config.getSyncCron() != null) existing.setSyncCron(config.getSyncCron());
        // 分时段间隔：允许显式传空串关闭（回退 cron），所以判 null 不判空
        if (config.getSyncWindows() != null) existing.setSyncWindows(config.getSyncWindows());
        if (config.getHeartbeatInterval() != null) existing.setHeartbeatInterval(config.getHeartbeatInterval());
        if (config.getBillTypes() != null) existing.setBillTypes(config.getBillTypes());
        // 字段映射方案（default = 平台通用）；前端「同步配置」里选的那个
        if (config.getMappingProfile() != null) existing.setMappingProfile(config.getMappingProfile());
        // 验证同步条数：0 = 不限。**必须允许改成 0**（验证跑完要能关掉），
        // 所以判空的是请求字段本身、不是它的值。
        if (config.getVerifyLimit() != null) existing.setVerifyLimit(config.getVerifyLimit());
        if (config.getRemark() != null) existing.setRemark(config.getRemark());
        // 切换阶段：**显式推进才改**（传 null 不动），语义见 SyncDataSourceConfig#phase。
        // 这是租户"换系统"的核心开关，也是阶段二禁用基础资料绝对量覆盖的依据。
        validatePhase(config.getPhase());
        if (config.getPhase() != null) existing.setPhase(config.getPhase());
        // 自动同步开关（R5/R6）：传 null 则**保持原值**（不是"关"，避免前端漏传字段把它误关）。
        // · 关 → 随时可以，这就是"显式停止"，此后只有再显式开启才会恢复定时；
        // · 开 → 必须过完整性校验。校验放在所有字段应用**之后**做，
        //   这样"同一次请求里补全配置并开启"不会被误拒。
        if (config.getAutoSyncEnabled() != null) {
            if (config.getAutoSyncEnabled() == 1) {
                validateAutoSyncReady(existing);
            }
            existing.setAutoSyncEnabled(config.getAutoSyncEnabled());
        }
        // syncDirection 不可改：恒定 inbound（单向只读）
        existing.setSyncDirection("inbound");

        existing.setUpdateBy(getCurrentUserId());
        existing.setUpdateTime(LocalDateTime.now());

        configMapper.updateById(existing);
        log.info("更新同步配置: id={}", id);
        // 配置变更审计：**在配置行更新之后**比对高影响字段，每个变化写一行。
        // 写失败不影响保存（见 recordConfigAudit 的注释）。
        recordConfigAudit(existing, before);
        return existing;
    }

    @Override
    public boolean deleteConfig(Long id) {
        SyncDataSourceConfig existing = configMapper.selectById(id);
        if (existing == null) {
            return false;
        }
        configMapper.deleteById(id);
        log.info("删除同步配置: id={}", id);
        return true;
    }

    @Override
    public SyncDataSourceConfig getConfig(Long id) {
        return configMapper.selectById(id);
    }

    @Override
    public List<SyncDataSourceConfig> listConfigs() {
        Long tenantId = getCurrentTenantId();
        LambdaQueryWrapper<SyncDataSourceConfig> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(SyncDataSourceConfig::getTenantId, tenantId);
        wrapper.orderByDesc(SyncDataSourceConfig::getCreateTime).orderByDesc(SyncDataSourceConfig::getId);
        return configMapper.selectList(wrapper);
    }

    @Override
    public boolean toggleStatus(Long id, boolean enabled) {
        SyncDataSourceConfig config = configMapper.selectById(id);
        if (config == null) {
            return false;
        }
        Map<String, String> before = snapshotAuditedFields(config);
        config.setStatus(enabled ? 1 : 0);
        // 停用配置 = 租户的**显式停止**：同时把自动同步关掉，此后只有他再次显式开启才会恢复
        // （R6：显式停止的同步，没有用户的显式重启不能自动重启）。
        // 不这么做的话，"停用 → 再启用"会把沉睡的定时任务一起唤醒，等于绕过租户的显式意图。
        if (!enabled) {
            config.setAutoSyncEnabled(0);
        }
        config.setUpdateTime(LocalDateTime.now());
        configMapper.updateById(config);
        log.info("{} 同步配置: id={}（自动同步={}）", enabled ? "启用" : "禁用", id,
                config.getAutoSyncEnabled() != null && config.getAutoSyncEnabled() == 1 ? "开" : "关");
        // 启停顺手会把 auto_sync_enabled 清零（R6），两个字段都要留痕：审计写失败不影响结果
        recordConfigAudit(config, before);
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getActiveSyncs() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(syncEngineApiUrl + "/api/sync/active"))
                    .timeout(java.time.Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return List.of();
            }
            Map<String, Object> body = objectMapper.readValue(response.body(), Map.class);
            Object active = body.get("active");
            if (!(active instanceof List<?> list)) {
                return List.of();
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object row : list) {
                if (!(row instanceof Map<?, ?> m)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>((Map<String, Object>) m);
                // ⚠️ `configId` / `tenantId` 必须转成**字符串**再下发：引擎回的是 JSON number，
                // 而它们是 61 位雪花号 —— 前端按 number 收会被 double 截断
                // （2110643315765403650 → …400），于是 `String(a.configId) !== String(cfg.id)`
                // 这类比较**永远不相等**：既认不出"正在跑的是我自己这条配置"，
                // 又会把"我自己在跑"误报成"别的租户在跑"（同 SyncDataSourceConfig#tenantId 那处的坑）。
                for (String key : List.of("configId", "tenantId")) {
                    Object v = item.get(key);
                    if (v != null) {
                        item.put(key, String.valueOf(v));
                    }
                }
                out.add(item);
            }
            return out;
        } catch (Exception e) {
            // 查不到就当"没有别人在跑"：这只是个提示，不该因为它失败而挡住用户开同步
            log.debug("查询引擎活跃同步失败（按无处理）: {}", e.getMessage());
            return List.of();
        }
    }

    @Override
    public boolean clearCredentials(Long id) {
        SyncDataSourceConfig config = configMapper.selectById(id);
        if (config == null) {
            return false;
        }
        // ⚠️ 必须用 UpdateWrapper 显式把两列写成空串：
        //    MyBatis-Plus 的 `updateById` 默认**忽略 null 字段**，按普通写法
        //    setSourceUsername(null) 再 updateById，**一个字节都写不进去**。
        //    另外 `sync_data_source.source_username/source_password` 是
        //    `VARCHAR NOT NULL`（V1.3.0 建表口径），写 NULL 会直接违反约束并 400
        //    （2026-12-06 生产实测）；空串在业务语义上等价于「未配置」，
        //    前端 hasPassword / 引擎的 `or ""` 判断都按空值处理。
        configMapper.update(null, Wrappers.<SyncDataSourceConfig>update()
                .eq("id", id)
                .set("source_username", "")
                .set("source_password", "")
                // 没凭据了就别再自动跑（否则引擎每轮都拿空账号去登、刷失败日志）
                .set("auto_sync_enabled", 0)
                .set("update_time", LocalDateTime.now()));
        log.warn("已清除同步配置的账号口令: id={}", id);
        // 清凭据会把 auto_sync_enabled 置 0 —— 这是「系统会不会自己走定时」的变化，必须留痕。
        // 上面用的是 UpdateWrapper，改不到内存里的 config，所以这里手工构造「改前」的快照。
        if (config.getAutoSyncEnabled() != null && config.getAutoSyncEnabled() != 0) {
            recordConfigAudit(config, Map.of(SyncConfigAudit.FIELD_AUTO_SYNC_ENABLED,
                    String.valueOf(config.getAutoSyncEnabled())));
            config.setAutoSyncEnabled(0);
        }
        return true;
    }

    /**
     * 开启「自动同步」前的**配置完整性校验**。
     *
     * <p>用户口径（2026-10-15）：「租户启用同步的时候要先设置同步的有关配置，不能默认使用上次的
     * 配置，导致莫名其妙的同步」。这里挡的就是"配置还没配齐就打开定时开关" —— 否则引擎会拿着
     * 不完整/遗留的配置自动跑，租户在不知情的情况下被同步。</p>
     *
     * <p>注意：<b>不校验</b> {@code verifyLimit}（验证条数，0 是有意义的正式值）；
     * 口令只判"有没有配过"，不回显、不比对明文。</p>
     */
    private void validateAutoSyncReady(SyncDataSourceConfig c) {
        List<String> missing = new ArrayList<>();
        if (c.getSourceUsername() == null || c.getSourceUsername().isBlank()) {
            missing.add("同步账号");
        }
        if (c.getSourcePassword() == null || c.getSourcePassword().isBlank()) {
            missing.add("同步口令");
        }
        if (c.getBillTypes() == null || c.getBillTypes().isBlank() || "[]".equals(c.getBillTypes().trim())) {
            missing.add("要同步的单据类型");
        }
        if (c.getStatus() == null || c.getStatus() != 1) {
            missing.add("先把这条配置本身设为启用");
        }
        if (!missing.isEmpty()) {
            throw BusinessException.badRequest("开启自动同步前请先补全配置：" + String.join("、", missing));
        }
        validateCron(c.getSyncCron());
    }

    private static final String[] CRON_MONTH_NAMES =
            {"JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};
    private static final String[] CRON_DOW_NAMES =
            {"MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"};

    /**
     * 校验 cron 表达式。
     *
     * <p>⚠️ <b>引擎侧是 APScheduler 的 {@code CronTrigger.from_crontab}，吃的是标准 5 段
     * crontab</b>（分 时 日 月 周）；而 Spring 的 {@code CronExpression} 是 <b>6 段</b>
     * （秒开头）。原先直接拿 Spring 解析 5 段串，把合法的 {@code 0 2 * * *} 判成非法，
     * 保存直接 500（2026-10-18 用户实报）。此处按 5 段 crontab 自己校验，与引擎同口径。</p>
     *
     * <p>支持：{@code *}、星号步长（{@code *&#47;n}）、{@code a}、{@code a-b}、
     * {@code a-b/n}、逗号列表；
     * 月/周额外接受 {@code JAN..DEC} / {@code MON..SUN}（APScheduler 实测支持）。
     * 不支持 {@code ?}（那是 Quartz 语法，APScheduler 会拒绝）。</p>
     *
     * <p>不校验的话，一个手滑写错的 cron 会被原样存库：引擎侧只记一条 warning 后**静默跳过**
     * （见 {@code scheduler._reload_jobs}），租户以为定时同步开着，其实一次都不会跑。</p>
     */
    private void validateCron(String cron) {
        if (cron == null || cron.isBlank()) {
            throw BusinessException.badRequest(
                    "开启自动同步必须填写执行频率（Cron），例如 `0 2 * * *` 表示每天 02:00");
        }
        if (!isValidCrontab5(cron)) {
            throw BusinessException.badRequest("执行频率（Cron）格式不合法：" + cron
                    + "；示例：`0 2 * * *` = 每天 02:00，`*/30 * * * *` = 每 30 分钟");
        }
    }

    /**
     * 5 段 crontab 合法性（与引擎 APScheduler 的 {@code from_crontab} 同口径）。
     * public：调度页计算 nextRunAt 时 iapaas 包也要复用同一口径。
     */
    public static boolean isValidCrontab5(String cron) {
        if (cron == null) {
            return false;
        }
        String[] parts = cron.trim().split("\\s+");
        if (parts.length != 5) {
            return false;
        }
        // 分 0-59 / 时 0-23 / 日 1-31 / 月 1-12 / 周 0-6（APScheduler 不接受 7）
        int[][] ranges = {{0, 59}, {0, 23}, {1, 31}, {1, 12}, {0, 6}};
        for (int i = 0; i < 5; i++) {
            String[] names = i == 3 ? CRON_MONTH_NAMES : i == 4 ? CRON_DOW_NAMES : null;
            if (!isValidCronField(parts[i], ranges[i][0], ranges[i][1], names)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidCronField(String field, int min, int max, String[] names) {
        for (String item : field.split(",", -1)) {
            if (item.isEmpty()) {
                return false;
            }
            String base = item;
            int slash = base.indexOf('/');
            if (slash >= 0) {
                String stepStr = base.substring(slash + 1);
                try {
                    if (Integer.parseInt(stepStr) <= 0) {
                        return false;
                    }
                } catch (NumberFormatException e) {
                    return false;
                }
                base = base.substring(0, slash);
            }
            if ("*".equals(base)) {
                continue;
            }
            int from;
            int to;
            try {
                int dash = base.indexOf('-');
                if (dash >= 0) {
                    from = parseCronValue(base.substring(0, dash), names);
                    to = parseCronValue(base.substring(dash + 1), names);
                } else {
                    from = to = parseCronValue(base, names);
                }
            } catch (IllegalArgumentException e) {
                return false;
            }
            if (from < min || to > max || from > to) {
                return false;
            }
        }
        return true;
    }

    private static int parseCronValue(String value, String[] names) {
        if (names != null) {
            for (int i = 0; i < names.length; i++) {
                if (names[i].equalsIgnoreCase(value)) {
                    // 月份 JAN=1，星期 MON=0（APScheduler 的取值）
                    return names == CRON_MONTH_NAMES ? i + 1 : i;
                }
            }
        }
        return Integer.parseInt(value);
    }

    // ==================== 操作 ====================

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> testConnection(Long configId) {
        SyncDataSourceConfig config = configMapper.selectById(configId);
        if (config == null) {
            return Map.of("connected", false, "message", "配置不存在");
        }
        // 测试连接同样要**先有凭据**（否则测的是空账号，报"登录失败"误导人）
        if (config.getSourceUsername() == null || config.getSourceUsername().isBlank()
                || config.getSourcePassword() == null || config.getSourcePassword().isBlank()) {
            return Map.of("connected", false, "message", "尚未配置同步账号与口令，无法测试连接");
        }
        long start = System.currentTimeMillis();
        // 引擎不在就热启动（与 triggerSync 同一口径）
        if (!engineLauncher.ensureRunning()) {
            return Map.of("connected", false,
                    "message", "同步引擎不可用（已尝试自动启动但未就绪）",
                    "latency", System.currentTimeMillis() - start);
        }
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("source_type", config.getSourceType());
            body.put("username", config.getSourceUsername());
            // 引擎的 /test-connection 要的是明文口令去登录源系统，所以这里先解密；
            // config 是直接查库出来的实体（未经 Controller 脱敏），带的是库里的密文。
            body.put("password", SyncCredCipher.decrypt(config.getSourcePassword()));
            body.put("base_url", config.getBaseUrl());

            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(syncEngineApiUrl + "/api/sync/test-connection"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .timeout(java.time.Duration.ofSeconds(20))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
                log.info("测试连接: configId={}, result={}", configId, result.get("connected"));
                return result;
            } else {
                log.warn("测试连接 HTTP {}: configId={}", response.statusCode(), configId);
                return Map.of(
                        "connected", false,
                        "message", "同步引擎返回异常: " + response.statusCode(),
                        "latency", System.currentTimeMillis() - start
                );
            }
        } catch (java.net.ConnectException e) {
            log.warn("测试连接失败（同步引擎未启动）: {}", e.getMessage());
            return Map.of(
                    "connected", false,
                    "message", "同步引擎未启动，请确认 sync-engine 正在运行",
                    "latency", System.currentTimeMillis() - start
            );
        } catch (Exception e) {
            log.warn("测试连接失败: configId={}, error={}", configId, e.getMessage());
            return Map.of(
                    "connected", false,
                    "message", "连接失败: " + e.getMessage(),
                    "latency", System.currentTimeMillis() - start
            );
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> triggerSync(Long configId, String syncType, List<String> billTypes,
                                           boolean force) {
        SyncDataSourceConfig config = configMapper.selectById(configId);
        if (config == null) {
            return Map.of("success", false, "message", "配置不存在");
        }
        // 没有账号/口令就**不许同步**。用户口径（2026-10-15）：「租户默认是没有同步账号和口令的，
        // 没有账号和口令是不能同步的」「同步结束或不想同步以后可以清除配置的同步账号和口令，
        // 也就不能同步了」。
        // 拦在这里、而不是放它去跑失败：引擎拿空账号登录，报出来的是"登录失败"，
        // 会把真正的原因（你还没配 / 凭据已被清除）整个盖住。
        if (config.getSourceUsername() == null || config.getSourceUsername().isBlank()
                || config.getSourcePassword() == null || config.getSourcePassword().isBlank()) {
            return Map.of("success", false,
                    "message", "尚未配置同步账号与口令，无法同步。请在「同步配置」里填写并保存后再试"
                            + "（若已清除凭据，重新填写即可恢复同步）");
        }
        // 口令是加密存储的：先用当前密钥做一次解密体检，解不开就明确拒绝，
        // 不要把请求丢给引擎后在日志里静默失败（用户口径 2026-12-06）。
        try {
            cn.aiedge.integration.crypto.SyncCredCipher.decrypt(config.getSourcePassword());
        } catch (Exception e) {
            return Map.of("success", false,
                    "message", "同步账号或口令无法使用（口令解密失败），请重新填写同步账号与密码后再试");
        }
        // 引擎不在就**热启动**它 —— 用户口径：「以后出现这个问题就要重启系统吗？不能热启动吗」。
        // 这一步会阻塞到引擎就绪（上限见 sync-engine.start-timeout-seconds），首次可能等十几秒。
        if (!engineLauncher.ensureRunning()) {
            return Map.of("success", false,
                    "message", "同步引擎不可用（已尝试自动启动但未就绪）；"
                            + "请查看 backend/sync-engine/logs/ 下的日志确认启动失败原因");
        }

        try {
            Map<String, Object> body = new HashMap<>();
            body.put("config_id", configId);
            body.put("sync_type", syncType);
            // 「只重跑某一条」：同步历史里点某行的「重跑」时带上单据类型，
            // 免得为了一条失败记录把整批 28 类全部重跑一遍（用户口径 2026-10-15）
            if (billTypes != null && !billTypes.isEmpty()) {
                body.put("bill_types", billTypes);
            }
            // 「重跑这条」= **强制重拉**：引擎默认会跳过"上次已完整同步过"的类型
            // （否则用户遇到的「重启后又把已同步的整批重跑一遍」会一直复发）。
            // 只有用户**显式**要重拉这一条时才置 true。用户口径 2026-10-15：
            // 「这种情况当条没有成功，不能点击重启当条同步吗？表格里面应该有重启当条同步
            //   和核对总数等操作按钮」。
            if (force) {
                body.put("force", true);
            }

            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(syncEngineApiUrl + "/api/sync/trigger"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .timeout(java.time.Duration.ofSeconds(10))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
                log.info("触发同步: configId={}, type={}, result={}", configId, syncType, result.get("success"));
                return result;
            } else {
                log.warn("触发同步 HTTP {}: configId={}", response.statusCode(), configId);
                return Map.of(
                        "success", false,
                        "message", "同步引擎返回异常: " + response.statusCode()
                );
            }
        } catch (java.net.ConnectException e) {
            log.warn("触发同步失败（同步引擎未启动）: {}", e.getMessage());
            return Map.of(
                    "success", false,
                    "message", "同步引擎未启动，请确认 sync-engine 正在运行"
            );
        } catch (Exception e) {
            log.warn("触发同步失败: configId={}, error={}", configId, e.getMessage());
            return Map.of("success", false, "message", e.getMessage());
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getSupportedSources() {
        // 真源在同步引擎的适配器注册表：新增一个外部平台只需引擎加一个适配器，
        // Java 与前端无需同步改代码；引擎不可达时才退回内置清单。
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(syncEngineApiUrl + "/api/sync/sources"))
                    .timeout(java.time.Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                Map<String, Object> body = objectMapper.readValue(response.body(), Map.class);
                Object sources = body.get("sources");
                if (sources instanceof List<?> list && !list.isEmpty()) {
                    return (List<Map<String, Object>>) list;
                }
            }
            log.warn("同步引擎返回来源清单异常（HTTP {}），使用内置降级清单", response.statusCode());
        } catch (Exception e) {
            // 仅记 message 时很多网络异常是 null（如 ConnectException），日志退化成「: null」，
            // 无法区分「连不上」与「响应解析失败」；带上类型名。
            log.warn("从同步引擎获取来源清单失败，使用内置降级清单: {} ({})",
                    e.getMessage(), e.getClass().getSimpleName());
        }
        return FALLBACK_SOURCES;
    }

    // ==================== 同步引擎 ====================

    @Override
    public List<SyncDataSourceConfig> getAllEnabledConfigs() {
        return configMapper.selectAllEnabled();
    }

    // ==================== 回滚清空 ====================

    /**
     * 回滚清空：清掉**本租户**外链同步导入的数据，转发给同步引擎 {@code POST /api/sync/purge}。
     *
     * <p>删数逻辑**不在 Java 侧**：引擎持有「单据 → 主表 + 明细表」映射，表名只来自它的常量，
     * 调用方传不了表名（避免"传个表名就把库清了"）。</p>
     *
     * <p><b>口径（2026-10-15 用户裁定）</b>：<b>租户可以自己清空自己的同步数据</b> ——
     * 同步出错、想从零重跑时不用等平台方。所以本接口对租户开放（权限码见 Controller），
     * 但**租户只能清自己那一份**。</p>
     *
     * <h3>为什么租户必须在服务端「钉死」而不能信前端</h3>
     * <p>引擎只认请求体里的 {@code tenant_ids}，它**不知道调用者是谁** —— 前端"永远带当前租户"
     * 挡不住改包的请求：一个租户传别人的租户号，就能抹掉对方全部业务数据（不可逆）。
     * 因此把收敛放在服务端：非平台超管时**忽略传入值、强制用会话租户**，
     * 传了别人的租户号则直接拒绝（越权尝试要是响的，不能静默改掉）。</p>
     *
     * <h3>为什么在这里把键名归一成下划线</h3>
     * <p>引擎（Python）读的是 {@code dry_run} / {@code tenant_ids} / {@code bill_types}，
     * 而前端发的是驼峰。原先这里把请求体**原样透传** ⇒ {@code tenant_ids} 永远是空的 ⇒
     * 引擎按「租户必填」直接 400。仓库里其它调引擎的地方（{@code triggerSync} / 测试连接）
     * 都是在 Java 侧显式拼下划线载荷，本方法之前是唯一的例外，现已对齐。</p>
     */
    @Override
    public Map<String, Object> purgeSyncData(Map<String, Object> body) {
        Map<String, Object> in = body == null ? Map.of() : body;

        // 安全边界：定出本次能清的租户（非平台超管只能用会话租户）
        List<Long> tenantIds = resolvePurgeTenants(in);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenant_ids", tenantIds);
        payload.put("dry_run", boolValue(in, "dry_run", "dryRun", true));
        String confirm = text(in, "confirm");
        if (confirm != null && !confirm.isBlank()) {
            payload.put("confirm", confirm);
        }
        String scope = text(in, "scope");
        if (scope != null && !scope.isBlank()) {
            payload.put("scope", scope);
        }
        List<String> billTypes = textList(in, "bill_types", "billTypes");
        if (!billTypes.isEmpty()) {
            payload.put("bill_types", billTypes);
        }

        // 引擎按需启停（用完就停，见 SyncEngineLauncher）：清库也得像同步那样"不在就热启动"，
        // 否则租户在引擎已经停掉时点清空，看到的是「同步引擎不可达」而不是"清完了"。
        // 租户视角这是一个动作，不该要求他先知道引擎在不在。
        if (!engineLauncher.ensureRunning()) {
            return Map.of("success", false,
                    "message", "同步引擎不可用（已尝试自动启动但未就绪），暂时无法清空；"
                            + "请稍后重试，或查看 backend/sync-engine/logs/ 下的日志");
        }

        try {
            String json = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(syncEngineApiUrl + "/api/sync/purge"))
                    .header("Content-Type", "application/json")
                    .timeout(java.time.Duration.ofSeconds(120))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
            log.warn("回滚清空请求: httpStatus={}, payload={}, result={}",
                    response.statusCode(), payload, result);
            return result;
        } catch (Exception e) {
            log.error("回滚清空失败（同步引擎不可达 / 返回异常）: {}", e.getMessage(), e);
            return Map.of("success", false,
                    "message", "同步引擎不可达，无法执行回滚清空（引擎是独立服务，见 backend/sync-engine）: "
                            + e.getMessage());
        }
    }

    /**
     * 定出本次清空的租户 —— 本接口唯一的**安全边界**。
     *
     * <ul>
     *   <li>平台超管：按传入的租户执行（平台开发期要能替任意租户回滚），不传则报错而不是"清全部"；</li>
     *   <li>其余人（含租户管理员）：**只能用会话租户**，传了别人的租户号直接 403。</li>
     * </ul>
     */
    private List<Long> resolvePurgeTenants(Map<String, Object> in) {
        List<Long> requested = parseTenantIds(in);
        if (MyBatisPlusConfig.isTenantScopeExempt()) {
            if (requested.isEmpty()) {
                throw BusinessException.badRequest("请指定要清空的租户（平台侧可跨租户清空）");
            }
            return requested;
        }
        Long sessionTenant = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (sessionTenant == null) {
            throw BusinessException.forbidden("无租户上下文，不能清空同步数据");
        }
        if (!requested.isEmpty() && !requested.equals(List.of(sessionTenant))) {
            log.warn("越权尝试：非平台超管请求清空其它租户的数据 sessionTenant={}, requested={}",
                    sessionTenant, requested);
            throw BusinessException.forbidden("只能清空本租户的同步数据");
        }
        return List.of(sessionTenant);
    }

    /** 解析请求里的租户号（兼容驼峰/下划线两种写法；按字符串解析，避免雪花号精度丢失） */
    private List<Long> parseTenantIds(Map<String, Object> in) {
        List<Long> ids = new ArrayList<>();
        for (String raw : textList(in, "tenant_ids", "tenantIds")) {
            try {
                ids.add(Long.valueOf(raw.trim()));
            } catch (NumberFormatException e) {
                throw BusinessException.badRequest("租户号格式不正确: " + raw);
            }
        }
        return ids;
    }

    /** 取字符串值：多个候选键名按顺序取第一个非 null 的（兼容驼峰/下划线） */
    private String text(Map<String, Object> in, String... keys) {
        for (String key : keys) {
            Object v = in.get(key);
            if (v != null) {
                return String.valueOf(v);
            }
        }
        return null;
    }

    private boolean boolValue(Map<String, Object> in, String keyA, String keyB, boolean fallback) {
        for (String key : List.of(keyA, keyB)) {
            Object v = in.get(key);
            if (v instanceof Boolean b) {
                return b;
            }
            if (v != null) {
                return Boolean.parseBoolean(String.valueOf(v));
            }
        }
        return fallback;
    }

    /** 取字符串列表（兼容数组写法与逗号分隔单串写法） */
    private List<String> textList(Map<String, Object> in, String... keys) {
        for (String key : keys) {
            Object v = in.get(key);
            if (v == null) {
                continue;
            }
            if (v instanceof Collection<?> c) {
                List<String> out = new ArrayList<>();
                for (Object item : c) {
                    if (item != null) {
                        out.add(String.valueOf(item));
                    }
                }
                return out;
            }
            if (v instanceof String s && !s.isBlank()) {
                List<String> out = new ArrayList<>();
                for (String part : s.split(",")) {
                    if (!part.isBlank()) {
                        out.add(part.trim());
                    }
                }
                return out;
            }
        }
        return List.of();
    }

    // ==================== 管理端：按配置操作 / 引擎就绪 ====================

    /**
     * **按配置**暂停 / 继续（{@code POST /api/sync/pause|resume}，body {@code {config_id}}）。
     *
     * <p>与全局暂停（{@code /engine/pause}，空体 ⇒ 全部配置）是两条独立通道：
     * 这里必须带 {@code config_id}，引擎才会把停点收敛到这一条配置。</p>
     *
     * <p>租户边界：先 {@link #requireOwnedConfig} 做归属校验 —— 引擎只认请求体里的
     * {@code config_id}，它不知道调用者是谁；不校验的话，A 租户改个 id 就能停掉 B 租户的同步。</p>
     */
    @Override
    public Map<String, Object> pauseConfig(Long configId, boolean paused) {
        SyncDataSourceConfig config = requireOwnedConfig(configId);
        if (config == null) {
            return Map.of("success", false, "message", "同步配置不存在或不属于当前租户");
        }
        // 引擎不在就热启动：暂停/继续是「马上要生效」的动作，不能因为引擎恰好被停掉就失败
        if (!engineLauncher.ensureRunning()) {
            return Map.of("success", false,
                    "message", "同步引擎不可用（已尝试自动启动但未就绪），无法" + (paused ? "暂停" : "继续") + "该配置");
        }
        Map<String, Object> result = engineLauncher.setPausedForConfig(configId, paused);
        log.warn("{}同步配置: configId={} result={}", paused ? "暂停" : "继续", configId, result.get("success"));
        return result;
    }

    /**
     * **取消任务**（{@code POST /api/sync/cancel}）。
     *
     * <p>引擎的 {@code /api/sync/job/{jobId}} 与本地 {@code sync_job} 都不带租户列可校验，
     * 因此这里不做归属校验（引擎侧只认 jobId）。风险面是「知道 jobId 才能取消」，
     * 权限码仍由 Controller 的 {@code system:dataimport:sync} 把关。</p>
     */
    @Override
    public Map<String, Object> cancelJob(String jobId) {
        if (jobId == null || !jobId.matches("[A-Za-z0-9_-]{1,64}")) {
            return Map.of("success", false, "message", "jobId 非法");
        }
        if (!engineLauncher.ensureRunning()) {
            return Map.of("success", false, "message", "同步引擎不可用（已尝试自动启动但未就绪），无法取消任务");
        }
        return engineLauncher.cancelJob(jobId);
    }

    /**
     * **源端删除对账**（{@code POST /api/sync/reconcile-deleted}，只读）。
     *
     * <p>只报告、不删改：源端「看不见」的原因不止删除（权限收窄 / 红冲 / 只翻了几页），
     * 自动删等于把「看不见」当「不存在」。前端必须先看 {@code truncated}。</p>
     */
    @Override
    public Map<String, Object> reconcileDeleted(Long configId, String billType, Integer maxPages) {
        if (requireOwnedConfig(configId) == null) {
            return Map.of("success", false, "message", "同步配置不存在或不属于当前租户");
        }
        if (!engineLauncher.ensureRunning()) {
            return Map.of("success", false, "dryRun", true,
                    "message", "同步引擎不可用（已尝试自动启动但未就绪），无法执行删除对账");
        }
        return engineLauncher.reconcileDeleted(configId, billType, maxPages);
    }

    /**
     * **本地回填**（{@code POST /api/sync/repair}）：只回写不一致的列，不访问源系统。
     *
     * <p>与旧接口 {@code POST /{id}/repair}（query 参数、恒安全模式）的关系：本方法把引擎支持的
     * {@code allow_unverified} / {@code columns} 一并透传，供「按列精修」「一次性存量补齐」使用；
     * 旧接口行为完全不变（仍不暴露 allow_unverified）。</p>
     */
    @Override
    public Map<String, Object> repairLocal(Long configId, String billType, boolean dryRun,
                                           boolean allowUnverified, List<String> columns) {
        if (requireOwnedConfig(configId) == null) {
            return Map.of("success", false, "message", "同步配置不存在或不属于当前租户");
        }
        if (!engineLauncher.ensureRunning()) {
            return Map.of("success", false, "message", "同步引擎不可用（已尝试自动启动但未就绪），无法执行本地回填");
        }
        log.warn("本地回填请求: configId={} billType={} dryRun={} allowUnverified={} columns={}",
                configId, billType, dryRun, allowUnverified, columns);
        return engineLauncher.repair(configId, billType, dryRun, allowUnverified, columns);
    }

    /**
     * 引擎就绪快照 —— 直接透传 {@code GET /health} 的 {@code readiness}。
     *
     * <p>不主动热启动（{@code ensureRunning}）：这个接口是「看一眼现在好不好」，
     * 点开状态栏就把引擎拉起来会把「没在用」变成「常驻」，与「按需启停」的口径冲突。</p>
     */
    @Override
    public Map<String, Object> engineReadiness() {
        return engineLauncher.readiness();
    }

    // ==================== 管理端：字段漂移 / 配置审计 ====================

    /**
     * 源端字段漂移列表（{@code sync_schema_drift}，按会话租户过滤、分页）。
     *
     * <p>只读：漂移行由引擎巡检时写入，Java 侧唯一的写动作是「标记已处理」
     * （{@link #resolveSchemaDrift}）。租户号取不到时返回 -1（匹配不到任何行），
     * 宁可空列表也不跨租户泄漏。</p>
     *
     * <p>每条记录比实体多 {@code changeType / oldType / newType}：前两个是引擎后来加的列
     * （{@code change_type} 可为 {@code added / removed / type_changed}），
     * 老库上取不到时保持 {@code null} —— 不把「列还没加」变成一次 500。</p>
     */
    @Override
    public Map<String, Object> listSchemaDrift(String sourceType, Boolean resolved,
                                               Integer pageNum, Integer pageSize) {
        Long tenantId = scopedTenantId();
        String type = sourceType == null || sourceType.isBlank() ? null : sourceType.trim();
        long total = schemaDriftMapper.countDrift(tenantId, type, resolved);
        List<Map<String, Object>> rows = schemaDriftMapper.selectDriftPage(tenantId, type, resolved,
                IpaasPaging.offset(pageNum, pageSize), IpaasPaging.normalizePageSize(pageSize));
        List<SyncOpsDtos.SchemaDriftVO> records = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            records.add(toSchemaDriftVO(row));
        }
        return IpaasPaging.page(records, total, pageNum, pageSize);
    }

    /** 手写 SQL 的行 → 对外视图（列名下划线，值可能是 String/Number/Boolean/Timestamp） */
    private static SyncOpsDtos.SchemaDriftVO toSchemaDriftVO(Map<String, Object> row) {
        SyncOpsDtos.SchemaDriftVO vo = new SyncOpsDtos.SchemaDriftVO();
        vo.setId(longValue(row.get("id")));
        vo.setTenantId(longValue(row.get("tenant_id")));
        vo.setSourceType(stringValue(row.get("source_type")));
        vo.setBillType(stringValue(row.get("bill_type")));
        vo.setFieldName(stringValue(row.get("field_name")));
        vo.setChangeType(stringValue(row.get("change_type")));
        vo.setOldType(stringValue(row.get("old_type")));
        vo.setNewType(stringValue(row.get("new_type")));
        vo.setSampleValue(stringValue(row.get("sample_value")));
        vo.setResolved(boolValue(row.get("resolved")));
        vo.setFirstSeen(timeValue(row.get("first_seen")));
        vo.setLastSeen(timeValue(row.get("last_seen")));
        return vo;
    }

    /** 列值 → Long（雪花号可能是 Long / Number / String，统一按字符串再解析） */
    private static Long longValue(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String stringValue(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static Boolean boolValue(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Boolean b) {
            return b;
        }
        String text = String.valueOf(raw).trim();
        return "true".equalsIgnoreCase(text) || "t".equalsIgnoreCase(text) || "1".equals(text);
    }

    /** 时间列 → LocalDateTime（PG 的 timestamptz 经 JDBC 可能是 Timestamp / OffsetDateTime / String） */
    private static LocalDateTime timeValue(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof LocalDateTime dt) {
            return dt;
        }
        if (raw instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (raw instanceof java.time.OffsetDateTime odt) {
            return odt.toLocalDateTime();
        }
        if (raw instanceof java.time.Instant instant) {
            return LocalDateTime.ofInstant(instant, java.time.ZoneId.systemDefault());
        }
        try {
            return LocalDateTime.parse(String.valueOf(raw).trim().replace(' ', 'T'));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 标记漂移已处理 / 撤销（只改 {@code resolved}）。
     *
     * <p>租户条件**在 SQL 里**（{@code SyncSchemaDriftMapper#resolve} 显式带 {@code tenant_id}）：
     * 手写 SQL 不会被租户插件改写，漏了就变成「改别人家的待处理标记」——
     * 那条漂移从此不再出现在对方的待处理列表里，是最隐蔽的一种越权。</p>
     *
     * @return 实际更新行数（0 = 不存在或不属于当前租户）
     */
    @Override
    public int resolveSchemaDrift(Long id, Boolean resolved) {
        if (id == null) {
            return 0;
        }
        boolean target = resolved == null || resolved;
        int affected = schemaDriftMapper.resolve(scopedTenantId(), id, target);
        log.info("标记源端字段漂移: id={} resolved={} affected={}", id, target, affected);
        return affected;
    }

    /**
     * 配置校验（**不落库**）。
     *
     * <p>给前端在「保存」之前问一句「这样填行不行」。所有校验项与
     * {@code createConfig/updateConfig} 里的硬校验保持同一份口径 —— 这里放过的，
     * 保存时不该再被拒；这里有错的，保存时一定会失败（与其让用户点保存再吃 400，
     * 不如在表单上就地标红）。</p>
     *
     * <p>注意**不校验凭据与配置完整性**：那是「开启自动同步」的前置条件
     * （见 {@code validateAutoSyncReady}），与「这份配置本身合不合法」是两件事；
     * 新建配置时账号口令本来就还没填。</p>
     */
    @Override
    public Map<String, Object> validateConfig(SyncDataSourceConfig config) {
        SyncOpsDtos.ValidationResult result = new SyncOpsDtos.ValidationResult();
        result.setValid(true);
        if (config == null) {
            result.add("config", "请求体为空，无法校验");
            return validationBody(result);
        }
        // ① cron：5 段 crontab（引擎 APScheduler 口径）。空值合法（= 不定时跑），
        //    只有填了才要求能解析 —— 与创建时的默认值 `*/30 * * * *` 不冲突。
        String cron = config.getSyncCron();
        if (cron != null && !cron.isBlank() && !isValidCrontab5(cron)) {
            result.add("syncCron", "执行频率（Cron）格式不合法：" + cron
                    + "；应为 5 段（分 时 日 月 周），例如 `0 2 * * *` = 每天 02:00");
        }
        // ② 切换阶段：与 DB CHECK 约束、引擎 core/db.py 的 PHASES 同一份取值域
        if (config.getPhase() != null && !PHASES.contains(config.getPhase())) {
            result.add("phase", "切换阶段取值非法：" + config.getPhase()
                    + "（可选 external_primary=外链为准 / dual=双系统并行 / internal_only=只用本系统）");
        }
        // ③ 状态：只有 0 / 1
        if (config.getStatus() != null && config.getStatus() != 0 && config.getStatus() != 1) {
            result.add("status", "状态只能是 0（禁用）或 1（启用），当前为 " + config.getStatus());
        }
        // ④ 单据类型：必须是 sources 注册表里存在的编码（复用同一份清单，不另造第二套语义）
        List<String> codes = parseBillTypeCodes(config.getBillTypes());
        if (codes != null && !codes.isEmpty()) {
            Set<String> known = knownBillTypeCodes(config.getSourceType());
            if (!known.isEmpty()) {
                List<String> unknown = new ArrayList<>();
                for (String code : codes) {
                    if (!known.contains(code)) {
                        unknown.add(code);
                    }
                }
                if (!unknown.isEmpty()) {
                    result.add("billTypes", "未知的单据类型编码：" + String.join("、", unknown));
                }
            }
        }
        // ⑤ 验证条数：0 = 不限，负数没有意义（引擎侧会当作「处理前 0 条」直接什么都不做）
        if (config.getVerifyLimit() != null && config.getVerifyLimit() < 0) {
            result.add("verifyLimit", "验证同步条数不能为负（0 = 不限），当前为 " + config.getVerifyLimit());
        }
        return validationBody(result);
    }

    /** 校验结果 → 契约结构 {@code {valid, errors:[{field,message}]}} */
    private static Map<String, Object> validationBody(SyncOpsDtos.ValidationResult result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("valid", result.isValid());
        body.put("errors", result.getErrors());
        return body;
    }

    /**
     * 解析配置里存着的 {@code bill_types}（JSON 数组串，元素可能是 {@code "601"} 或 {@code {code,name}}）。
     *
     * @return 解析不出（空串/null/非 JSON）时返回 {@code null} = 「不校验」；
     *         合法 JSON 数组则返回其中的编码列表（可能为空数组）
     */
    private static List<String> parseBillTypeCodes(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            Object parsed = MAPPER.readValue(raw, Object.class);
            if (!(parsed instanceof List<?> list)) {
                return null;
            }
            List<String> codes = new ArrayList<>();
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                if (item instanceof Map<?, ?> m) {
                    Object code = m.get("code");
                    if (code != null && !String.valueOf(code).isBlank()) {
                        codes.add(String.valueOf(code).trim());
                    }
                } else if (!String.valueOf(item).isBlank()) {
                    codes.add(String.valueOf(item).trim());
                }
            }
            return codes;
        } catch (Exception e) {
            // 不是 JSON（历史脏数据可能存成 "601,602"）：交给配置保存时的校验去管，
            // 这个接口不因为一份旧数据而整体报错
            return null;
        }
    }

    /** 只读用的 Jackson 实例（本类已有非 static 的同名字段，这里单独起个名避免遮蔽） */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 某来源的**已知单据类型编码** —— 复用 sources 注册表（{@link #FALLBACK_SOURCES}），
     * 该来源未指定时取全部来源的并集。
     *
     * <p>为什么不 HTTP 调引擎的 {@code /api/sync/sources}：校验接口要能被前端高频调用
     * （表单失焦就校验一次），把外部 HTTP 放在这条路径上会让引擎没起时「校验」按钮转圈十秒；
     * 而这份内置清单与引擎注册表逐字一致（见 {@code FALLBACK_SOURCES} 的注释），够用。</p>
     */
    private static Set<String> knownBillTypeCodes(String sourceType) {
        Set<String> codes = new LinkedHashSet<>();
        for (Map<String, Object> source : FALLBACK_SOURCES) {
            if (sourceType != null && !sourceType.isBlank()
                    && !sourceType.equals(source.get("systemCode"))) {
                continue;
            }
            Object billTypes = source.get("billTypes");
            if (billTypes instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> m && m.get("code") != null) {
                        codes.add(String.valueOf(m.get("code")));
                    }
                }
            }
        }
        return codes;
    }

    // ==================== 删除软删（转发引擎） ====================

    /** 引擎要求的确认口令 —— 少一个字符都只做 dry-run，绝不误删 */
    private static final String SOFT_DELETE_CONFIRM = "SOFT_DELETE";

    /**
     * **删除软删代理**：把「源端单据已在对方系统删除，请把本地镜像软删」这件事转给引擎处理。
     *
     * <h3>为什么删数不在 Java 侧</h3>
     * <p>引擎持有「单据类型 → 主表 + 明细表」映射与删除审计表（{@code sync_deletion_audit}），
     * 表名只来自它的常量 —— 调用方连表名都传不了。Java 侧只做三件事：
     * <b>租户归属校验</b>（引擎只认请求体里的 {@code config_id}，它不知道调用者是谁）、
     * <b>载荷归一</b>（前端发驼峰，引擎读下划线）、
     * <b>不可达兜底</b>（返回 {@code success=false} + message，绝不抛 500）。</p>
     *
     * <h3>两段式（与 /purge 同一口径）</h3>
     * <p>{@code dryRun} 缺省 <b>true</b>：只报 {@code requested / affected}，不落库；
     * 真正删必须显式 {@code dryRun=false} <b>且</b> {@code confirm=SOFT_DELETE}，
     * 否则一律按试跑处理并在 message 里说明原因 —— 前端漏传字段时宁可「什么都没删」，
     * 也不能出现「点一下预览就把单据删了」。</p>
     */
    @Override
    public Map<String, Object> softDelete(Map<String, Object> body) {
        Map<String, Object> in = body == null ? Map.of() : body;
        Long configId = longValue(firstNonNull(in, "configId", "config_id"));
        if (configId == null) {
            // 主键解析失败（前端把雪花号当 number 传，精度已丢）时，给一句能定位问题的话，
            // 而不是笼统的「不能为空」
            if (firstNonNull(in, "configId", "config_id") != null) {
                return Map.of("success", false, "message", "configId 格式不正确：请以字符串传入雪花号");
            }
            return Map.of("success", false, "message", "configId 不能为空");
        }
        // 租户边界：配置不属于当前会话租户 → 明确拒绝（不是「引擎说没找到」）
        if (requireOwnedConfig(configId) == null) {
            return Map.of("success", false, "message", "同步配置不存在或不属于当前租户");
        }

        String billType = text(in, "billType", "bill_type");
        String billTypeTrim = billType == null || billType.isBlank() ? null : billType.trim();
        List<String> sourceIds = textList(in, "sourceIds", "source_ids");
        // 名单清洗：去空白、去重、保序；单号可能是纯数字，但必须按字符串下发
        List<String> cleanIds = new ArrayList<>();
        for (String id : sourceIds) {
            String trimmed = id == null ? "" : id.trim();
            if (!trimmed.isEmpty() && !cleanIds.contains(trimmed)) {
                cleanIds.add(trimmed);
            }
        }

        String confirm = text(in, "confirm");
        boolean confirmOk = confirm != null && SOFT_DELETE_CONFIRM.equals(confirm.trim().toUpperCase(Locale.ROOT));
        // dryRun 缺省 true；只有「显式 dryRun=false + confirm 对」才真删
        boolean requestedDryRun = boolValue(in, "dryRun", "dry_run", true);
        boolean dryRun = requestedDryRun || !confirmOk;
        String notice = null;
        if (!requestedDryRun && !confirmOk) {
            notice = "未提供 confirm=" + SOFT_DELETE_CONFIRM + "，本次按试跑处理（未删除任何数据）";
        }

        String actor = text(in, "actor");
        if (actor == null || actor.isBlank()) {
            actor = resolveActorName(getCurrentUserId());
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("config_id", configId);
        if (billTypeTrim != null) {
            payload.put("bill_type", billTypeTrim);
        }
        payload.put("source_ids", cleanIds);
        payload.put("actor", actor);
        payload.put("dry_run", dryRun);
        if (confirmOk) {
            payload.put("confirm", SOFT_DELETE_CONFIRM);
        }

        // 引擎按需启停：不在就热启动（与 /purge、立即同步同一口径）
        if (!engineLauncher.ensureRunning()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("success", false);
            out.put("dryRun", dryRun);
            out.put("requested", cleanIds.size());
            out.put("affected", 0);
            out.put("message", "同步引擎不可用（已尝试自动启动但未就绪），无法执行删除软删；"
                    + "请稍后重试，或查看 backend/sync-engine/logs/ 下的日志");
            return out;
        }

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(syncEngineApiUrl + "/api/sync/deletion/soft-delete"))
                    .header("Content-Type", "application/json")
                    .timeout(java.time.Duration.ofMinutes(10))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            log.warn("删除软删请求: httpStatus={}, payload={}", response.statusCode(), payload);
            Map<String, Object> result = parseEngineBody(response.body());
            if (response.statusCode() != 200) {
                Map<String, Object> out = new LinkedHashMap<>(result);
                out.putIfAbsent("success", false);
                out.putIfAbsent("message", "同步引擎返回异常：HTTP " + response.statusCode());
                return out;
            }
            Map<String, Object> out = new LinkedHashMap<>(result);
            out.putIfAbsent("success", true);
            out.putIfAbsent("dryRun", dryRun);
            out.putIfAbsent("requested", cleanIds.size());
            // 雪花号 / 审计号按字符串下发，避免前端按 number 收被 double 截断
            Object auditId = out.get("auditId");
            if (auditId == null) {
                auditId = out.get("audit_id");
            }
            if (auditId != null) {
                out.put("auditId", String.valueOf(auditId));
                out.remove("audit_id");
            }
            if (notice != null) {
                out.put("notice", notice);
            }
            return out;
        } catch (Exception e) {
            log.error("删除软删失败（同步引擎不可达 / 返回异常）: configId={} err={}", configId, e.getMessage());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("success", false);
            out.put("dryRun", dryRun);
            out.put("requested", cleanIds.size());
            out.put("affected", 0);
            out.put("message", "同步引擎不可达，无法执行删除软删（引擎是独立服务，见 backend/sync-engine）："
                    + e.getMessage());
            return out;
        }
    }

    // ==================== 资料（主数据）删除对账 / 按编码软删 ====================

    /** 资料软删要求的确认口令 —— 与单据软删的 {@code SOFT_DELETE} **刻意不同**，避免串用 */
    private static final String MASTER_SOFT_DELETE_CONFIRM = "MASTER_SOFT_DELETE";

    /**
     * 允许对账 / 软删的资料类型白名单（与引擎 {@code core/master_sync.MASTER_ORDER} 的 kind 同名）。
     *
     * <p>这里**只做「打错的类型名早点报错」**，不承载业务语义：映射（kind → 表）在引擎侧，
     * 它才是真源。白名单外的 kind 一律拒绝，免得前端传个 {@code products} 换来一份
     * 「全 0」的结果 —— 那会被误读成「本地一条都不缺」。</p>
     */
    private static final java.util.Set<String> MASTER_DELETION_KINDS = java.util.Set.of(
            "goods", "customer", "supplier", "logistics", "store", "brand", "unit", "region", "tag");

    /**
     * **资料删除对账**（{@code POST /api/sync/master-deletion/scan}）。
     *
     * <p>只读：引擎逐类翻源端档案编码全集、与本地表求差集，报告「缺失」；不删任何行。
     * 与单据对账同一口径 —— 先归属校验，再热启动引擎，最后转发；引擎不可达时给
     * {@code success=false} + message，不抛 500。</p>
     *
     * <p>{@code kinds} 里认不出的类型会被剔除（不去打扰引擎）；全都不认识时直接拒绝，
     * 因为「一个都没选对」跑出来的空结果最容易被当成「没问题」。</p>
     */
    @Override
    public Map<String, Object> scanMasterDeletion(Long configId, List<String> kinds) {
        if (configId == null) {
            return Map.of("success", false, "message", "configId 不能为空");
        }
        if (requireOwnedConfig(configId) == null) {
            return Map.of("success", false, "results", List.of(),
                    "message", "同步配置不存在或不属于当前租户");
        }
        List<String> cleanKinds = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        if (kinds != null) {
            for (String raw : kinds) {
                String kind = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
                if (kind.isEmpty() || cleanKinds.contains(kind)) {
                    continue;
                }
                if (MASTER_DELETION_KINDS.contains(kind)) {
                    cleanKinds.add(kind);
                } else {
                    rejected.add(kind);
                }
            }
        }
        if (!rejected.isEmpty() && cleanKinds.isEmpty()) {
            return Map.of("success", false, "results", List.of(),
                    "message", "资料类型不支持：" + String.join("、", rejected));
        }
        if (!engineLauncher.ensureRunning()) {
            return Map.of("success", false, "results", List.of(),
                    "message", "同步引擎不可用（已尝试自动启动但未就绪），无法执行资料删除对账；"
                            + "请查看 backend/sync-engine/logs/ 下的日志");
        }
        if (!rejected.isEmpty()) {
            log.warn("资料对账忽略未知类型: configId={} rejected={}", configId, rejected);
        }
        Map<String, Object> result = engineLauncher.scanMasterDeletion(configId, cleanKinds);
        // 引擎回执里可能带 success=false（如某类查询失败）：原样透传，只补一句可读原因
        log.warn("资料删除对账: configId={} kinds={} success={} err={}",
                configId, cleanKinds, result.get("success"), result.get("message"));
        return result;
    }

    /**
     * **资料按编码软删**（{@code POST /api/sync/master-deletion/soft-delete}）。
     *
     * <h3>为什么「空名单」必须拒绝</h3>
     * <p>这个接口最容易出的误操作是「以为删的是一个类型」—— 而实际语义是
     * <b>只按列出的编码删</b>。所以 {@code codes} 为空时一次请求都不发，直接回失败；
     * 前端弹窗的文案也写明「不会删除整个类型」。</p>
     *
     * <h3>两段式</h3>
     * <p>{@code dryRun} 缺省 <b>true</b>：只回匹配/影响行数；真删必须显式
     * {@code dryRun=false} <b>且</b> {@code confirm=MASTER_SOFT_DELETE}，否则按试跑处理，
     * 并在 {@code notice} 里说明 —— 宁可「什么都没删」。</p>
     */
    @Override
    public Map<String, Object> softDeleteMaster(Long configId, String kind, List<String> codes,
                                               String actor, Boolean dryRun, String confirm) {
        if (configId == null) {
            return Map.of("success", false, "message", "configId 不能为空");
        }
        if (requireOwnedConfig(configId) == null) {
            return Map.of("success", false, "message", "同步配置不存在或不属于当前租户");
        }
        String cleanKind = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
        if (!MASTER_DELETION_KINDS.contains(cleanKind)) {
            return Map.of("success", false,
                    "message", cleanKind.isEmpty() ? "kind 不能为空" : "资料类型不支持：" + kind);
        }
        // 编码清洗：去空白、去重、保序；编码可能含字母/横线（如 SKU 编码），**不按数字强转**
        List<String> cleanCodes = new ArrayList<>();
        int dropped = 0;
        if (codes != null) {
            for (String raw : codes) {
                String code = raw == null ? "" : raw.trim();
                if (code.isEmpty()) {
                    continue;
                }
                if (cleanCodes.contains(code)) {
                    dropped++;
                    continue;
                }
                cleanCodes.add(code);
            }
        }
        if (cleanCodes.isEmpty()) {
            return Map.of("success", false, "requested", 0, "matched", 0, "affected", 0,
                    "dryRun", true, "message", "codes 不能为空：本接口只按你列出的编码软删，不会删除整个类型");
        }

        String confirmText = confirm == null ? "" : confirm.trim().toUpperCase(Locale.ROOT);
        boolean confirmOk = MASTER_SOFT_DELETE_CONFIRM.equals(confirmText);
        boolean requestedDryRun = dryRun == null || dryRun;
        boolean finalDryRun = requestedDryRun || !confirmOk;
        String notice = null;
        if (!requestedDryRun && !confirmOk) {
            notice = "未提供 confirm=" + MASTER_SOFT_DELETE_CONFIRM + "，本次按试跑处理（未删除任何数据）";
        }

        String actorName = actor == null || actor.isBlank() ? resolveActorName(getCurrentUserId()) : actor.trim();

        if (!engineLauncher.ensureRunning()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("success", false);
            out.put("dryRun", finalDryRun);
            out.put("requested", cleanCodes.size());
            out.put("matched", 0);
            out.put("affected", 0);
            out.put("dropped", dropped);
            out.put("message", "同步引擎不可用（已尝试自动启动但未就绪），无法执行资料软删；"
                    + "请稍后重试，或查看 backend/sync-engine/logs/ 下的日志");
            return out;
        }

        Map<String, Object> result = engineLauncher.softDeleteMaster(configId, cleanKind, cleanCodes,
                actorName, finalDryRun, confirmOk ? MASTER_SOFT_DELETE_CONFIRM : null);
        Map<String, Object> out = new LinkedHashMap<>(result);
        out.putIfAbsent("success", false);
        out.putIfAbsent("dryRun", finalDryRun);
        out.putIfAbsent("requested", cleanCodes.size());
        // 审计号可能是 Long：按字符串下发，避免前端按 number 收被 double 截断
        Object auditId = out.get("auditId") != null ? out.get("auditId") : out.get("audit_id");
        if (auditId != null) {
            out.put("auditId", String.valueOf(auditId));
            out.remove("audit_id");
        }
        // dropped：引擎回报的被丢弃编码数优先；引擎没报时用本地清洗出来的数
        if (out.get("dropped") == null) {
            out.put("dropped", dropped);
        }
        out.put("kind", cleanKind);
        if (notice != null) {
            out.put("notice", notice);
        }
        log.warn("资料软删: configId={} kind={} requested={} dryRun={} success={}",
                configId, cleanKind, cleanCodes.size(), finalDryRun, out.get("success"));
        return out;
    }

    /** 取第一个非 null 的候选键（兼容驼峰 / 下划线两种写法） */
    private static Object firstNonNull(Map<String, Object> in, String... keys) {
        for (String key : keys) {
            Object value = in.get(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** 引擎响应体 → Map；不是 JSON 对象时包成 {@code {success:false, message:原文}}，不让解析异常冒出去 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseEngineBody(String bodyText) {
        if (bodyText == null || bodyText.isBlank()) {
            return new LinkedHashMap<>(Map.of("success", false, "message", "同步引擎返回空响应"));
        }
        try {
            Object parsed = objectMapper.readValue(bodyText, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                return new LinkedHashMap<>((Map<String, Object>) map);
            }
        } catch (Exception ignored) {
            // 落到下面按原文返回
        }
        return new LinkedHashMap<>(Map.of("success", false,
                "message", "同步引擎返回无法解析的响应：" + bodyText));
    }

    /**
     * 配置变更审计列表（{@code sync_config_audit}，按会话租户过滤、分页）。
     *
     * <p>{@code configId} 若给了，先核对归属：传别人的配置号应当明确拒绝，而不是回一份空列表
     * （空列表会被理解成「这条配置没改过」）。</p>
     */
    @Override
    public Map<String, Object> listConfigAudit(Long configId, Integer pageNum, Integer pageSize) {
        Long tenantId = scopedTenantId();
        if (configId != null) {
            Long owner = auditMapper.selectConfigTenantId(configId);
            if (owner == null || !owner.equals(tenantId)) {
                throw BusinessException.forbidden("同步配置不存在或不属于当前租户");
            }
        }
        long total = auditMapper.countAudit(tenantId, configId);
        List<SyncConfigAudit> rows = auditMapper.selectAuditPage(tenantId, configId,
                IpaasPaging.offset(pageNum, pageSize), IpaasPaging.normalizePageSize(pageSize));
        return IpaasPaging.page(rows, total, pageNum, pageSize);
    }

    // ==================== 管理端：内部辅助 ====================

    /**
     * 审计字段清单（顺序即前端展示顺序）。
     *
     * <p>只留「决定系统会不会自己跑」的五个字段：口令、账号、备注之类不记 ——
     * 口令绝不能进审计表（那是第二个泄漏面）。</p>
     */
    private static final List<String> AUDITED_FIELDS = List.of(
            SyncConfigAudit.FIELD_PHASE,
            SyncConfigAudit.FIELD_SYNC_CRON,
            SyncConfigAudit.FIELD_SYNC_WINDOWS,
            SyncConfigAudit.FIELD_AUTO_SYNC_ENABLED,
            SyncConfigAudit.FIELD_STATUS,
            SyncConfigAudit.FIELD_BILL_TYPES);

    /** 取「变更前」的高影响字段快照（用于和变更后比对） */
    private static Map<String, String> snapshotAuditedFields(SyncDataSourceConfig c) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(SyncConfigAudit.FIELD_PHASE, c.getPhase());
        map.put(SyncConfigAudit.FIELD_SYNC_CRON, c.getSyncCron());
        map.put(SyncConfigAudit.FIELD_SYNC_WINDOWS, c.getSyncWindows());
        map.put(SyncConfigAudit.FIELD_AUTO_SYNC_ENABLED, str(c.getAutoSyncEnabled()));
        map.put(SyncConfigAudit.FIELD_STATUS, str(c.getStatus()));
        map.put(SyncConfigAudit.FIELD_BILL_TYPES, c.getBillTypes());
        return map;
    }

    private static String str(Integer value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 写配置变更审计：**只记真正变了的字段**，每个一行。
     *
     * <h3>为什么写失败绝不抛出</h3>
     * <p>审计是「事后追溯」的补充信息，配置保存是用户的主诉求。表没建（老库没跑迁移）、
     * 连接抖动、字段超长……任何一种都不该把「配置已经存好了」变成一次 500 让用户重试 ——
     * 重试还会再写一遍配置。所以这里 catch 住只记 warn，与
     * {@code SyncMappingV2ServiceImpl#resolveActorName} 的取舍一致。</p>
     *
     * <h3>为什么在当前事务里写</h3>
     * <p>本类是 {@code @Transactional}；审计行与配置行同属一次业务动作，配置回滚时审计也不该留下
     * 「改成功了」的假记录。写失败时上面那句 catch 保证不影响配置提交。</p>
     *
     * @param current 变更后的配置实体
     * @param before  变更前的字段快照（{@link #snapshotAuditedFields}）
     */
    private void recordConfigAudit(SyncDataSourceConfig current, Map<String, String> before) {
        if (current == null || current.getId() == null || before == null || before.isEmpty()) {
            return;
        }
        try {
            Long userId = getCurrentUserId();
            String actorName = null;
            Map<String, String> after = snapshotAuditedFields(current);
            LocalDateTime now = LocalDateTime.now();
            for (String field : AUDITED_FIELDS) {
                String oldValue = before.get(field);
                String newValue = after.get(field);
                if (Objects.equals(normalize(oldValue), normalize(newValue))) {
                    continue;
                }
                if (actorName == null) {
                    actorName = resolveActorName(userId);
                }
                SyncConfigAudit audit = new SyncConfigAudit()
                        .setTenantId(current.getTenantId())
                        .setConfigId(current.getId())
                        .setActorId(userId == null ? 0L : userId)
                        .setActorName(actorName)
                        .setFieldName(field)
                        .setOldValue(oldValue)
                        .setNewValue(newValue)
                        .setCreateTime(now);
                auditMapper.insert(audit);
            }
        } catch (Exception e) {
            // 审计写失败绝不影响配置保存（用户口径：审计是补充信息，不是保存的前置条件）
            log.warn("写同步配置变更审计失败（不影响保存）: configId={} err={}",
                    current.getId(), e.getMessage());
            // ⚠️ 关键：本方法与配置保存同属一个事务，PG 里一条语句失败会让**整个事务**
            // 进入 aborted 状态 —— 只 catch 不标记回滚，后面的 COMMIT 仍会报
            // 「current transaction is aborted」，等于把审计失败升级成保存失败。
            // 因此这里必须 markRollbackOnly：配置已 update，commit 时照常提交；
            // 该方法本身只是给当前事务打标记，不会主动抛出。
            // （若将来把审计挪到 REQUIRES_NEW 独立事务，这段应当去掉。）
            markRollbackOnlyQuietly();
        }
    }

    /** 比对前归一：null 与空串视为同值（`bill_types` 常从 "" 变 "[]" 之外的空形态） */
    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 把当前事务标记为 rollback-only（不抛出）。
     *
     * <p>用于「某条语句已经失败、但整个事务仍要正常提交」的场景：PG 里失败语句会让事务进入
     * aborted 状态，后续 COMMIT 会报 {@code current transaction is aborted}；
     * {@code markRollbackOnly} 只打标记、不触发回滚动作，Spring 在提交时按标记提交已完成的工作，
     * 客户端也不会收到异常。没有活动事务时静默跳过（例如被非事务入口直接调用）。</p>
     */
    private static void markRollbackOnlyQuietly() {
        try {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        } catch (Exception ignored) {
            // 无活动事务：无需处理
        }
    }

    /**
     * 操作人显示名（审计留快照）。取不到退化成 {@code #id} —— 审计的核心是「谁（id）」，
     * 昵称只是可读性补充。
     */
    private String resolveActorName(Long userId) {
        if (userId == null || userId <= 0) {
            return "system";
        }
        try {
            SysUser user = userMapper.selectById(userId);
            if (user != null) {
                String name = user.getRealName();
                if (name == null || name.isBlank()) {
                    name = user.getNickname();
                }
                if (name == null || name.isBlank()) {
                    name = user.getUsername();
                }
                if (name != null && !name.isBlank()) {
                    return name.length() <= 128 ? name : name.substring(0, 128);
                }
            }
        } catch (Exception e) {
            log.warn("查询操作人名称失败（不影响审计）: userId={} err={}", userId, e.getMessage());
        }
        return "#" + userId;
    }

    /**
     * 会话租户（数据租户）：与租户插件同一来源。
     * 取不到返回 -1（匹配不到任何行）—— 查询接口宁可空列表，也不跨租户。
     */
    private Long scopedTenantId() {
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        return tenantId == null ? -1L : tenantId;
    }

    /**
     * 按配置 id 取配置，并**核对归属**。
     *
     * <p>为什么不能只靠租户插件：这里传给引擎的是 {@code config_id}，引擎不知道调用者是谁 ——
     * 归属校验必须在 Java 侧做完（与 {@code purgeSyncData} 的服务端收敛同一口径）。</p>
     *
     * @return 属于当前会话租户的配置；不存在或不属于则返回 {@code null}
     */
    private SyncDataSourceConfig requireOwnedConfig(Long configId) {
        if (configId == null) {
            return null;
        }
        SyncDataSourceConfig config = configMapper.selectById(configId);
        if (config == null) {
            return null;
        }
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (tenantId != null && config.getTenantId() != null && !tenantId.equals(config.getTenantId())) {
            log.warn("越权尝试：会话租户 {} 请求操作配置 {}（属于租户 {}）",
                    tenantId, configId, config.getTenantId());
            return null;
        }
        return config;
    }

    // ==================== 辅助方法 ====================

    /**
     * 取某来源的**内置平台地址**（适配器自带，不是租户配置项）。
     *
     * <p>2026-10-03 用户口径：「外链平台的同步代码是系统开发的、以后可以复用的、系统测试通过的通用代码，
     * 所以不用配置同步平台的网站等」—— 地址属于适配器的一部分，由系统给。</p>
     *
     * <p>与 {@link #getSourceDisplayName} 同理用内置清单：避免在"保存配置"这条热路径上
     * 同步 HTTP 调引擎（引擎没起时会把保存按钮卡住数秒）。查不到时返回 null，
     * 由引擎侧按 source_type 走它自己的默认（{@code config.SOURCE_BASE_URL}）。</p>
     */
    private String defaultBaseUrlFor(String sourceType) {
        for (Map<String, Object> source : FALLBACK_SOURCES) {
            if (sourceType != null && sourceType.equals(source.get("systemCode"))) {
                Object url = source.get("defaultBaseUrl");
                return url != null ? url.toString() : null;
            }
        }
        return null;
    }

    private String getSourceDisplayName(String sourceType) {
        // 用内置清单而不是 getSupportedSources()：后者会发起 HTTP 调用同步引擎，
        // 放在创建配置的路径上会让「保存」按钮在引擎未启动时卡住数秒。
        for (Map<String, Object> source : FALLBACK_SOURCES) {
            if (sourceType.equals(source.get("systemCode"))) {
                Object name = source.get("systemName");
                return name != null ? name.toString() : sourceType;
            }
        }
        return sourceType;
    }

    /**
     * 某来源的**默认同步范围** = 该来源声明的全部单据类型。
     *
     * <p>过去这里硬编码 `["601","604","504","801"]`（4 种），而 ql361 实测有 29 种单据有数据 ——
     * 新租户「只填账号密码」时只能同步到 4 种，其余要人工去界面补勾，
     * 与「配置好账号密码就能完整同步」的产品要求不符。改为取该来源声明的全集。</p>
     *
     * <p>2026-09-28 起不再排除任何类型：905「会计凭证」原先在引擎侧是**占位映射**
     * （写进 erp_purchase_order）才被排除，现在它已接到真实目标表 `finance_voucher`。</p>
     */
    private String defaultBillTypesFor(String sourceType) {
        for (Map<String, Object> source : FALLBACK_SOURCES) {
            if (!sourceType.equals(source.get("systemCode"))) {
                continue;
            }
            Object billTypes = source.get("billTypes");
            if (billTypes instanceof List<?> list) {
                List<String> quoted = new ArrayList<>();
                for (Object item : list) {
                    if (item instanceof Map<?, ?> m) {
                        Object code = m.get("code");
                        if (code != null) {
                            quoted.add("\"" + code + "\"");
                        }
                    }
                }
                if (!quoted.isEmpty()) {
                    return "[" + String.join(",", quoted) + "]";
                }
            }
        }
        return "[\"601\",\"602\",\"603\",\"604\",\"605\",\"607\",\"612\","
                + "\"501\",\"502\",\"504\","
                + "\"702\",\"705\",\"706\",\"707\",\"709\",\"711\","
                + "\"801\",\"802\",\"803\",\"804\",\"805\",\"806\",\"807\",\"808\",\"809\","
                + "\"901\",\"903\",\"904\"]";
    }
}
