package cn.aiedge.integration.service;

import cn.aiedge.integration.model.SyncDataSourceConfig;

import java.util.List;
import java.util.Map;

/**
 * 同步数据源配置服务接口
 */
public interface SyncConfigService {

    // ==================== CRUD ====================

    /**
     * 创建同步数据源配置
     */
    SyncDataSourceConfig createConfig(SyncDataSourceConfig config);

    /**
     * 更新配置
     */
    SyncDataSourceConfig updateConfig(Long id, SyncDataSourceConfig config);

    /**
     * 删除配置（逻辑删除）
     */
    boolean deleteConfig(Long id);

    /**
     * 根据ID获取配置
     */
    SyncDataSourceConfig getConfig(Long id);

    /**
     * 获取当前租户的所有配置
     */
    List<SyncDataSourceConfig> listConfigs();

    /**
     * 启用/禁用配置
     */
    boolean toggleStatus(Long id, boolean enabled);

    /**
     * **清除该配置的同步账号与口令**（保留配置本身与同步历史）。
     *
     * <p>用途（用户口径 2026-10-15）：「同步完成以后清除账号密码…避免误触发」——
     * 跑完一次同步后把凭据抹掉，这条配置就**谁都跑不动**（引擎没账号可登），
     * 而"这是怎么配的、跑过什么"（平台 / 单据类型 / 同步历史）全都留着。</p>
     *
     * <p>同时把 {@code auto_sync_enabled} 清零：没凭据的自动同步只会每轮拿空账号去登、刷失败日志。</p>
     *
     * @return 是否清除成功
     */
    boolean clearCredentials(Long id);

    /**
     * 当前**正在同步**的配置（转发引擎的 {@code GET /api/sync/active}）。
     *
     * <p>用途：多租户可能选**同一个外链平台**。各租户账号不同、本可并行，但都从**同一个出口
     * IP** 出去 —— 平台按 IP 限流时，后起的那个会被前面那个拖慢甚至打挂。所以后起的租户
     * 在开跑前该被告知"这个平台现在有别人在跑"（用户口径 2026-10-15）。</p>
     *
     * <p>查不到一律返回空列表：这只是个**提示**，不该因为它失败就挡住用户开同步。</p>
     */
    List<Map<String, Object>> getActiveSyncs();

    // ==================== 操作 ====================

    /**
     * 测试与外部系统的连接
     *
     * @param configId 配置ID
     * @return 连接结果 {connected: bool, message: str, latency: ms}
     */
    Map<String, Object> testConnection(Long configId);

    /**
     * 手动触发同步
     *
     * @param configId  配置ID
     * @param syncType  full 或 incremental
     * @param billTypes 本次只跑这些单据类型（null = 按配置的清单整批跑）
     * @param force     **强制重拉**（默认 false）。false 时全量同步会跳过"上次已完整同步过"
     *                  的单据类型 —— 用户口径「前面批次同步过的不能再重复同步」，
     *                  报障原文「停止同步重启系统以后重新同步把前次同步的又跑了一遍」。
     *                  只有同步历史里点「重跑这条」才传 true。增量同步不受影响。
     * @return 同步结果
     */
    Map<String, Object> triggerSync(Long configId, String syncType, List<String> billTypes, boolean force);

    /**
     * 手动触发同步（整批、不强制重拉）。
     */
    default Map<String, Object> triggerSync(Long configId, String syncType) {
        return triggerSync(configId, syncType, null, false);
    }

    /**
     * 手动触发同步（按类型，不强制重拉）。
     */
    default Map<String, Object> triggerSync(Long configId, String syncType, List<String> billTypes) {
        return triggerSync(configId, syncType, billTypes, false);
    }

    /**
     * 获取支持的导入系统列表（供下拉选择）
     *
     * <p>真源 = 同步引擎的适配器注册表（{@code GET /api/sync/sources}）：
     * 每个来源带自己的单据类型清单与业务域分组。Java 端只做转发 + 降级，
     * **不再维护第二套 bill_type 语义**（历史上前端 601=客户、引擎 601=销售出库单，
     * 两套编码含义冲突会让「勾了销售数据实际同步采购订单」）。</p>
     *
     * @return [{systemCode, systemName, description, billTypes:[{code,name}], billGroups:[...]}, ...]
     */
    List<Map<String, Object>> getSupportedSources();

    // ==================== 同步引擎 ====================

    /**
     * 获取所有启用的配置（供同步引擎轮询）
     */
    List<SyncDataSourceConfig> getAllEnabledConfigs();

    /**
     * 回滚清空同步导入的业务数据（平台开发期回滚测试脏数据用，2026-10-03）。
     *
     * <p>透传给同步引擎 {@code POST /api/sync/purge}：引擎持有「单据 → 主表+明细表」映射，
     * 表名只来自引擎常量（调用方传不了表名）；两段式 —— 默认 {@code dry_run=true} 只报行数，
     * 必须带 {@code confirm=PURGE} 才真删。实现侧不做删数逻辑，只转发 + 兜底"引擎不可达"。</p>
     */
    Map<String, Object> purgeSyncData(Map<String, Object> body);
}
