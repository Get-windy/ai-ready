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

    // ==================== 管理端：按配置操作 / 审计 / 漂移 ====================

    /**
     * **按配置**暂停 / 继续同步（转发引擎 {@code POST /api/sync/pause|resume}，body {@code {config_id}}）。
     *
     * <p>与 {@code POST /api/v1/sync-config/engine/pause}（全局暂停，body 为空）并存、互不影响：
     * 全局暂停用于「重启应用前先停稳」，按配置暂停用于「这个租户这条配置先停一下」。</p>
     *
     * @return 引擎原始回执（{@code success/paused/message/scope/configId}）；
     *         配置不属于当前租户或引擎不可达时返回 {@code success=false} + 明确 message
     */
    Map<String, Object> pauseConfig(Long configId, boolean paused);

    /**
     * **取消任务**（转发引擎 {@code POST /api/sync/cancel}，body {@code {"job_id": ...}}）。
     *
     * @return 引擎回执；作业已结束时引擎回 400，这里原样透传 {@code success=false} + message
     */
    Map<String, Object> cancelJob(String jobId);

    /**
     * **源端删除对账**（转发引擎 {@code POST /api/sync/reconcile-deleted}，只读 dry-run）。
     *
     * @param billType 只对账这一类；{@code null}/空 = 按配置清单
     * @param maxPages 每类最多翻多少页
     */
    Map<String, Object> reconcileDeleted(Long configId, String billType, Integer maxPages);

    /**
     * **本地回填**（转发引擎 {@code POST /api/sync/repair}）：用 {@code sync_records} 的原始行
     * 重放最新映射，只回写不一致的列；不访问源系统、不重拉。
     *
     * @param allowUnverified 绕过「只回写本地没改过的行」的安全闸门 —— 只允许一次性存量补齐时显式打开
     * @param columns         列白名单（缺省由引擎按 {@code ["status"]} 处理）
     */
    Map<String, Object> repairLocal(Long configId, String billType, boolean dryRun,
                                    boolean allowUnverified, List<String> columns);

    /**
     * 引擎**就绪快照**（透传 {@code GET /health} 的 {@code readiness}）。
     *
     * @return {@code reachable/engineUrl/status/version/mode/runningJobs/readiness}；
     *         引擎不可达时 {@code reachable=false} + 明确 message（不抛 500）
     */
    Map<String, Object> engineReadiness();

    /**
     * **源端字段漂移**列表（直接查 {@code sync_schema_drift}，按会话租户过滤、分页）。
     *
     * @return {@code records/total/current/size/pages}；每条记录比实体多 {@code oldType/newType}
     *         （引擎新增的两列，老库没有时为空）
     */
    Map<String, Object> listSchemaDrift(String sourceType, Boolean resolved, Integer pageNum, Integer pageSize);

    /**
     * **标记漂移已处理 / 撤销**（只改 {@code sync_schema_drift.resolved} 一列）。
     *
     * <p>按「会话租户 + id」定位：别人的漂移行 update 不到，回 0 行由调用方如实告知
     * （不能假装成功 —— 那会让人以为已经处理掉了）。</p>
     *
     * @param resolved {@code null} = 按 true 处理（本接口主用途就是标记已处理）
     * @return 实际更新行数（0 = 不存在或不属于当前租户）
     */
    int resolveSchemaDrift(Long id, Boolean resolved);

    /**
     * **配置校验**（不落库）：回答「这份配置能不能存」。
     *
     * <p>校验项：cron 可解析（5 段 crontab，与引擎 APScheduler 同口径）、
     * {@code phase} ∈ {external_primary, dual, internal_only}、{@code status} ∈ {0,1}、
     * {@code billTypes} 是已知类型编码（复用 sources 注册表）、{@code verifyLimit >= 0}。</p>
     *
     * @param config 与保存配置**同结构**的请求体（只需这两个字段有值即可，其余只校验不保存）
     * @return {@code {valid, errors:[{field,message}]}}
     */
    Map<String, Object> validateConfig(SyncDataSourceConfig config);

    /**
     * **删除软删代理**（转发引擎 {@code POST /api/sync/deletion/soft-delete}）。
     *
     * <p>两段式：{@code dryRun} 缺省 true 只报「会影响多少行」；真正删必须显式
     * {@code confirm=SOFT_DELETE}。删数逻辑在引擎侧（它持有「单据 → 表」映射与审计表），
     * Java 侧只做**租户归属校验 + 载荷归一 + 不可达兜底**。</p>
     *
     * @param body 请求体（兼容驼峰/下划线）：{@code configId/billType/sourceIds/actor/dryRun/confirm}
     * @return 引擎回执（{@code success/auditId/requested/affected/dryRun}）；
     *         配置不属于当前租户、或引擎不可达时返回 {@code success=false} + 明确 message（绝不 500）
     */
    Map<String, Object> softDelete(Map<String, Object> body);

    // ==================== 管理端：资料（主数据）删除对账 / 按编码软删 ====================

    /**
     * **资料删除对账**（转发引擎 {@code POST /api/sync/master-deletion/scan}，只读）。
     *
     * <p>与单据对账（{@link #reconcileDeleted}）平行的另一条通道：单据按「单号」求差集，
     * 资料按「编码」（商品编码 / 客户编码 / 仓库编码…）求差集。两者都**只报告、绝不删改**
     * —— 源端「看不见」的原因是多样的（删除 / 权限收窄 / 分页截断），
     * 因此前端必须先看 {@code truncated}。</p>
     *
     * @param configId 同步配置；必须属于当前会话租户（服务层先校验归属再转发）
     * @param kinds    只对账这些资料类型（{@code goods/customer/supplier/logistics/store/brand/unit/region/tag}）；
     *                 {@code null}/空 = 引擎按自己的默认清单
     * @return 引擎回执 {@code {success, results:[{kind, sourceCount, localCount, missingCount,
     *         missingSample, truncated, error}]}}；配置不属于当前租户、或引擎不可达时
     *         返回 {@code success=false} + 明确 message（绝不 500）
     */
    Map<String, Object> scanMasterDeletion(Long configId, List<String> kinds);

    /**
     * **资料按编码软删**（转发引擎 {@code POST /api/sync/master-deletion/soft-delete}）。
     *
     * <p>语义：<b>只按调用方列出的编码软删，不会删除整个类型</b>。{@code codes} 为空时
     * 直接回 {@code success=false}，一次请求都不发 —— 空名单在引擎侧等于「什么都不做」，
     * 但在这里就明确拒绝，避免调用方以为「已经处理了整个类型」。</p>
     *
     * <p>两段式：{@code dryRun} 缺省 true，只报匹配/影响行数；真删必须
     * {@code dryRun=false} <b>且</b> {@code confirm=MASTER_SOFT_DELETE}，否则一律按试跑处理
     * 并在 {@code notice} 里说明原因。</p>
     *
     * @param actor 操作人显示名；空则取当前会话用户
     * @return 引擎回执 {@code {success, auditId, requested, matched, affected, dryRun, dropped}}；
     *         配置不属于当前租户、或引擎不可达时 {@code success=false} + 明确 message
     */
    Map<String, Object> softDeleteMaster(Long configId, String kind, List<String> codes,
                                        String actor, Boolean dryRun, String confirm);

    /**
     * **配置变更审计**列表（查 {@code sync_config_audit}，按会话租户过滤、分页）。
     *
     * @param configId 只看这条配置；{@code null} = 本租户全部配置
     * @return {@code records/total/current/size/pages}
     */
    Map<String, Object> listConfigAudit(Long configId, Integer pageNum, Integer pageSize);
}
