package cn.aiedge.integration.controller;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.integration.dto.SyncOpsDtos;
import cn.aiedge.integration.model.SyncDataSourceConfig;
import cn.aiedge.integration.service.SyncConfigService;
import cn.aiedge.integration.service.SyncEngineLauncher;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 同步数据源配置控制器
 *
 * 租户管理员通过此接口管理外部系统绑定和同步设置。
 *
 * <p><b>鉴权（2026-09-21 补，E-02 批次 5 —— 本类归"没接线"而非"残留"）：</b>
 * 本类原先只有类级 {@code @SaCheckLogin}，九个端点对任何登录用户开放；
 * 而库里 {@code system:dataimport:*} 六个动作码**早就造好了却没挂上去** ——
 * 且 {@code sys_permission.api_path} 填的正是 {@code /api/v1/sync-config}
 * （{@code V11.450.0} 回填时从本控制器取的），即"码在等接口"。
 * 现在两侧对齐，前端 {@code views/system/data-import/index.vue} 调的就是这些端点。</p>
 */
@RestController
@RequestMapping("/api/v1/sync-config")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "数据导入配置", description = "租户绑定外部系统、设置同步参数")
public class SyncConfigController {

    private final SyncConfigService syncConfigService;

    /** 同步引擎的启停与状态（"按需启动、用完可停"，见 SyncEngineLauncher 的类注释） */
    private final SyncEngineLauncher syncEngineLauncher;

    // ==================== 获取来源系统列表（下拉选择） ====================

    @GetMapping("/sources")
    @Operation(summary = "获取支持的导入系统列表（下拉选择用，含单据类型与业务域分组）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getSupportedSources() {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.getSupportedSources()));
    }

    // ==================== CRUD ====================

    @PostMapping
    @Operation(summary = "创建同步数据源配置")
    @SaCheckPermission("system:dataimport:create")
    public ResponseEntity<ApiResponse<SyncDataSourceConfig>> createConfig(@RequestBody SyncDataSourceConfig config) {
        SyncDataSourceConfig saved = syncConfigService.createConfig(config);
        // 与 list/detail 同口径：**明文口令不回给前端**（2026-10-03 统一）。此前 list/detail 已 mask，
        // 只有 create/update 的回显是原样实体 —— 虽然回的是调用方刚提交的值，但口令一旦进了响应体，
        // 就会出现在浏览器缓存/前端日志/抓包里，没有理由留着。
        return ResponseEntity.ok(ApiResponse.success(maskPassword(saved)));
    }

    @PutMapping("/{id}")
    @Operation(summary = "更新同步数据源配置")
    @SaCheckPermission("system:dataimport:update")
    public ResponseEntity<ApiResponse<SyncDataSourceConfig>> updateConfig(
            @PathVariable Long id,
            @RequestBody SyncDataSourceConfig config) {
        SyncDataSourceConfig updated = syncConfigService.updateConfig(id, config);
        // 同上：口令不回显
        return ResponseEntity.ok(ApiResponse.success(maskPassword(updated)));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除同步数据源配置")
    @SaCheckPermission("system:dataimport:delete")
    public ResponseEntity<ApiResponse<Map<String, Object>>> deleteConfig(@PathVariable Long id) {
        boolean deleted = syncConfigService.deleteConfig(id);
        return ResponseEntity.ok(ApiResponse.success(Map.of("success", deleted)));
    }

    @GetMapping("/{id}")
    @Operation(summary = "获取同步数据源配置详情")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<SyncDataSourceConfig>> getConfig(@PathVariable Long id) {
        SyncDataSourceConfig config = syncConfigService.getConfig(id);
        if (config == null) {
            return ResponseEntity.ok(ApiResponse.success((SyncDataSourceConfig) null));
        }
        return ResponseEntity.ok(ApiResponse.success(maskPassword(config)));
    }

    @GetMapping
    @Operation(summary = "获取当前租户的所有同步配置")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<List<SyncDataSourceConfig>>> listConfigs() {
        List<SyncDataSourceConfig> list = syncConfigService.listConfigs();
        if (list != null) {
            list.forEach(this::maskPassword);
        }
        return ResponseEntity.ok(ApiResponse.success(list));
    }

    /**
     * 读接口**一律脱敏**：绝不把同步平台的登录密码发到前端。
     *
     * <p>2026-09-29 之前这里是直接返回实体的，`GET /v1/sync-config` 的响应里能看到
     * 明文密码 —— 任何拿到该响应的人（浏览器 devtools、日志、抓包）都能读到，
     * 是明确的凭据外泄。改为：密码置 null + 用 `hasPassword` 告诉前端"有没有配"，
     * 前端据此在密码框里显示占位掩码；编辑时留空即"不修改密码"。</p>
     */
    private SyncDataSourceConfig maskPassword(SyncDataSourceConfig config) {
        if (config == null) {
            return null;
        }
        boolean hasPassword = config.getSourcePassword() != null && !config.getSourcePassword().isBlank();
        config.setHasPassword(hasPassword);
        if (!hasPassword) {
            config.setCredentialValid(false);
            config.setCredentialError("尚未配置同步账号与口令");
        } else {
            try {
                // 只做“能否解密”的体检，不把明文带出本方法。
                // 密文与当前 SYNC_CRED_KEY 不匹配时，引擎会在登录前就失败；
                // 这里提前标记，前端配置详情会显示红色告警。
                cn.aiedge.integration.crypto.SyncCredCipher.decrypt(config.getSourcePassword());
                config.setCredentialValid(true);
                config.setCredentialError(null);
            } catch (Exception e) {
                config.setCredentialValid(false);
                config.setCredentialError("同步口令无法解密（密钥不匹配或密文损坏），请重新填写同步账号与密码");
            }
        }
        config.setSourcePassword(null);
        return config;
    }

    // ==================== 同步引擎启停 ====================
    // 外链同步是**按需使用**的：使用时启动、用完了停，不该 7×24 常驻（用户口径 2026-10-15）。

    @GetMapping("/engine/status")
    @Operation(summary = "同步引擎运行状态（含当前速率与暂停态）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> engineStatus() {
        boolean running = syncEngineLauncher.isHealthy();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("running", running);
        // 顺带回读「引擎现状」：当前速率 + 是否已暂停。它们和"服务在不在跑"是同一类
        // 信息，一次取全省得前端各刷各的 —— 页面上的速率输入框与暂停/继续按钮原先
        // 都写死初值、从不回读，刷新后一律回到默认（2026-10-16 实报："修改以后应用，
        // 重新加载还是原来的硬编码速率"；暂停那处更会让人**点不到「继续」**）。
        // 引擎不在跑（或引擎还是旧版本、没有这个读接口）时不带这两个字段，
        // 前端保持现值 —— 见 SyncEngineLauncher#engineState。
        if (running) {
            Map<String, Object> state = syncEngineLauncher.engineState();
            if (state != null) {
                if (state.get("rps") != null) {
                    body.put("rps", state.get("rps"));
                }
                if (state.get("paused") != null) {
                    body.put("paused", state.get("paused"));
                }
            }
        }
        return ResponseEntity.ok(ApiResponse.success(body));
    }

    /**
     * 查询引擎侧异步任务状态（更新/更新全部的后台进度）。
     *
     * <p>引擎返回 status=running / success / partial / failed；前端据此判断
     * 「一轮同步是否结束」，而不是靠猜同步历史有没有新行。</p>
     */
    @GetMapping("/engine/jobs/{jobId}")
    @Operation(summary = "查询引擎异步任务状态（更新进度/完成状态）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> engineJob(@PathVariable String jobId) {
        if (jobId == null || !jobId.matches("[A-Za-z0-9_-]{1,64}")) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false, "message", "jobId 非法")));
        }
        return ResponseEntity.ok(ApiResponse.success(syncEngineLauncher.getJob(jobId)));
    }

    @PostMapping("/{id}/verify-counts")
    @Operation(summary = "核对总数（全量总数 vs 按年切片累加 vs 本地实际行数）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> verifyCounts(
            @PathVariable Long id,
            @RequestParam(required = false) List<String> billTypes) {
        return ResponseEntity.ok(ApiResponse.success(syncEngineLauncher.verifyCounts(id, billTypes)));
    }

    @PostMapping("/engine/pause")
    @Operation(summary = "暂停同步（页边界平滑停车，保留断点；用于重启应用前先停稳）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> enginePause() {
        return ResponseEntity.ok(ApiResponse.success(syncEngineLauncher.setPaused(true)));
    }

    @PostMapping("/engine/resume")
    @Operation(summary = "继续同步（清除暂停标志，下次同步从断点续传）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> engineResume() {
        return ResponseEntity.ok(ApiResponse.success(syncEngineLauncher.setPaused(false)));
    }

    @PostMapping("/engine/rate")
    @Operation(summary = "运行时调整同步速率（请求/秒，立即生效、不中断同步）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> engineRate(
            @RequestParam double rps) {
        return ResponseEntity.ok(ApiResponse.success(syncEngineLauncher.setRate(rps)));
    }

    @GetMapping("/engine/active")
    @Operation(summary = "当前正在同步的配置（用于「同平台有别人在跑」的提示）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> engineActive() {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.getActiveSyncs()));
    }

    /**
     * **本地补齐**业务表状态（不重拉源系统）。
     *
     * <p>用 `sync_records` 里保存的原始列表行 JSON 重放最新映射，只改不一致的 `status`。
     * 用于映射修好后的存量回填（如 905 凭证、802 付款单），避免为改一列状态重拉 20 万行。</p>
     *
     * <p><b>安全闸门（2026-10-19）</b>：只回写「同步后本地没改过」的行；本地审核/审批/
     * 作废改过的 status 不会被覆盖。本接口不暴露 `allow_unverified`，上线后始终安全模式。</p>
     *
     * <p>先 `getConfig(id)` 做**租户归属校验**：配置查不到（或不属于当前租户）直接拒绝，
     * 不能拿别的租户的 config_id 去触发引擎。</p>
     */
    /**
     * **「更新」**——先补本地遗漏，再增量拉新数据（不重灌历史）。
     *
     * <p>页面「同步历史」里每条单据类型的「更新」按钮走这里。与「重跑」的区别：
     * 重跑是 `syncType=full&force=true` 整类全量重拉；更新只补本地遗漏 + 拉水位后的新单。</p>
     */
    @PostMapping("/{id}/update")
    @Operation(summary = "更新单据类型（补本地遗漏 + 增量拉新，不重灌历史）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateBillType(
            @PathVariable Long id,
            @RequestParam String billType) {
        if (syncConfigService.getConfig(id) == null) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false, "message", "同步配置不存在或不属于当前租户")));
        }
        if (!syncEngineLauncher.ensureRunning()) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false,
                    "message", "同步引擎不可用（已尝试自动启动但未就绪）；"
                            + "请查看 backend/sync-engine/logs/ 下的日志")));
        }
        return ResponseEntity.ok(ApiResponse.success(
                syncEngineLauncher.updateBillType(id, billType)));
    }

    /**
     * **页面级「更新全部」**——所有已启用单据类型逐类补本地遗漏 + 增量拉新。
     *
     * <p>不是全量重拉：不 force、不重灌历史。全量只能由人点「重跑」。</p>
     */
    @PostMapping("/{id}/update-all")
    @Operation(summary = "更新全部单据类型（补本地遗漏 + 增量拉新）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateAllBillTypes(@PathVariable Long id) {
        if (syncConfigService.getConfig(id) == null) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false, "message", "同步配置不存在或不属于当前租户")));
        }
        if (!syncEngineLauncher.ensureRunning()) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false,
                    "message", "同步引擎不可用（已尝试自动启动但未就绪）；"
                            + "请查看 backend/sync-engine/logs/ 下的日志")));
        }
        return ResponseEntity.ok(ApiResponse.success(
                syncEngineLauncher.updateAllBillTypes(id)));
    }

    /**
     * 同步基础资料（异步）。
     *
     * <p>同步历史里基础资料行的「同步此项」走这里，只刷那一类；
     * 不传 {@code kinds} 则是整档，{@code incremental=true} 时跳过最近已成功的项。</p>
     */
    @PostMapping("/{id}/master")
    @Operation(summary = "同步基础资料（可只刷指定项；整档默认增量）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> masterSync(
            @PathVariable Long id,
            @RequestParam(required = false) List<String> kinds,
            @RequestParam(defaultValue = "false") boolean incremental) {
        // 引擎不在就热启动：与「立即同步」同一口径（用户口径 2026-10-15：不能要求手动重启系统）
        if (!syncEngineLauncher.ensureRunning()) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false,
                    "message", "同步引擎不可用（已尝试自动启动但未就绪）；"
                            + "请查看 backend/sync-engine/logs/ 下的日志")));
        }
        return ResponseEntity.ok(ApiResponse.success(
                syncEngineLauncher.triggerMaster(id, kinds, incremental)));
    }

    @PostMapping("/engine/start")
    @Operation(summary = "启动同步引擎（不在运行则拉起，已运行则直接返回）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> engineStart() {
        boolean running = syncEngineLauncher.ensureRunning();
        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "running", running,
                "message", running ? "同步引擎已就绪" : "同步引擎启动失败，请查看 backend/sync-engine/logs/ 日志")));
    }

    @PostMapping("/engine/stop")
    @Operation(summary = "停止同步引擎（优雅退出；不影响已完成同步的结果）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> engineStop() {
        boolean ok = syncEngineLauncher.shutdown();
        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "stopped", ok,
                "message", ok ? "同步引擎正在停止" : "停止请求未成功，请查看日志")));
    }

    @GetMapping("/engine/mode")
    @Operation(summary = "获取外链同步执行端（生产端 / 本地端）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> engineMode() {
        return ResponseEntity.ok(ApiResponse.success(syncEngineLauncher.status()));
    }

    @PostMapping("/engine/mode")
    @Operation(summary = "切换外链同步执行端（会先停止当前引擎，不自动启动目标端）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> switchEngineMode(
            @RequestBody(required = false) Map<String, Object> body) {
        String mode = body == null ? null : String.valueOf(body.getOrDefault("mode", ""));
        Long userId = StpUtil.getLoginIdAsLong();
        return ResponseEntity.ok(ApiResponse.success(syncEngineLauncher.switchMode(mode, userId)));
    }

    @PostMapping("/{id}/clear-credentials")
    @Operation(summary = "清除该配置的同步账号与口令（配置与同步历史保留）")
    @SaCheckPermission("system:dataimport:update")
    public ResponseEntity<ApiResponse<Map<String, Object>>> clearCredentials(@PathVariable Long id) {
        boolean success = syncConfigService.clearCredentials(id);
        return ResponseEntity.ok(ApiResponse.success(Map.of("success", success)));
    }

    @PostMapping("/{id}/toggle")
    @Operation(summary = "启用/禁用同步配置")
    @SaCheckPermission("system:dataimport:update")
    public ResponseEntity<ApiResponse<Map<String, Object>>> toggleConfig(
            @PathVariable Long id,
            @RequestParam boolean enabled) {
        boolean success = syncConfigService.toggleStatus(id, enabled);
        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "success", success,
                "status", enabled ? "enabled" : "disabled"
        )));
    }

    // ==================== 操作 ====================

    @PostMapping("/{id}/test")
    @Operation(summary = "测试与外部系统的连接")
    @SaCheckPermission("system:dataimport:test")
    public ResponseEntity<ApiResponse<Map<String, Object>>> testConnection(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.testConnection(id)));
    }

    @PostMapping("/{id}/sync")
    @Operation(summary = "手动触发同步（可按类型、可选择强制重拉）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> triggerSync(
            @PathVariable Long id,
            @RequestParam(required = false) List<String> billTypes,
            @RequestParam(defaultValue = "incremental") String syncType,
            @RequestParam(defaultValue = "false") boolean force) {
        return ResponseEntity.ok(ApiResponse.success(
                syncConfigService.triggerSync(id, syncType, billTypes, force)));
    }

    /**
     * 回滚清空：删除外链同步导入的业务数据 —— **租户可以清自己的，平台可以清任意租户的**。
     *
     * <p><b>权限码为什么是 {@code system:dataimport:purge}</b>：它是本页（外链同步）同族的码，
     * 归可自助开通的 {@code sync} 模块，与「看列表 / 触发同步 / 核对总数」同一批授权对象。
     * 用户口径（2026-10-15）：「<i>租户在外链同步页面同步的数据如果出错，租户可以自己点击清空
     * 同步数据</i>」—— 所以它必须租户可达。</p>
     *
     * <p>⚠️ 曾经用的是 {@code datasource:cleanup:execute}（"数据清理执行"，归 {@code system} 模块、
     * 只授给平台超管），出发点是不让租户碰清库。但那个码既不属于本功能，又把"平台专属"实现成了
     * "只有超管"：租户点按钮必然 403（按钮在页面上可见、码却不可得 —— 本仓反复出现的那类双桶缺陷）。
     * <b>不要改回去</b>：租户隔离不靠"把整个动作挡在权限码外"，而是靠
     * {@link cn.aiedge.integration.service.impl.SyncConfigServiceImpl#purgeSyncData}
     * 里的服务端租户收敛（非平台超管只能用会话租户，传别人的租户号直接 403）。</p>
     *
     * <p>两段式：默认 {@code {"dry_run": true}} 只返回"每表将删多少行"；确认后带
     * {@code {"dry_run": false, "confirm": "PURGE"}} 才真正删除。表名由引擎的映射常量决定。</p>
     */
    @PostMapping("/purge")
    @Operation(summary = "清空同步导入的业务数据（租户可清自己的；平台可指定租户）")
    @SaCheckPermission("system:dataimport:purge")
    public ResponseEntity<ApiResponse<Map<String, Object>>> purge(
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.purgeSyncData(body)));
    }

    /**
     * **删除软删代理**（转发引擎 {@code POST /api/sync/deletion/soft-delete}）。
     *
     * <p>场景：单子在对方系统被删了、或者判定为脏数据，要把本地镜像「软删」（标记删除，
     * 不物理删行 —— 历史、审计、关联单据都还在）。删数逻辑在引擎侧（它持有「单据 → 表」映射），
     * 这里只做**租户归属校验 + 载荷归一 + 不可达兜底**。</p>
     *
     * <p>两段式，与 {@code /purge} 同一口径：</p>
     * <ol>
     *   <li>默认 {@code dryRun=true}：只回 {@code requested/affected}，不删任何数据；</li>
     *   <li>确认后带 {@code {"dryRun": false, "confirm": "SOFT_DELETE"}} 才真正删除，
     *       引擎会写一条删除审计（回 {@code auditId}）。</li>
     * </ol>
     *
     * <p>⚠️ {@code dryRun=false} 但 {@code confirm} 不对时，服务层**按试跑处理**并在
     * {@code notice} 里说明 —— 宁可「什么都没删」，也不能出现「点一下预览就把单据删了」。</p>
     */
    @PostMapping("/deletion/soft-delete")
    @Operation(summary = "删除软删（两段式：先试跑报影响行数，带 confirm=SOFT_DELETE 才真删）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> softDelete(
            @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.softDelete(body)));
    }

    /**
     * **配置校验**（**不落库**）：body 与「保存配置」同结构，只回答「这份配置能不能存」。
     *
     * <p>校验项（与保存时的硬校验同一份口径）：cron 可解析（5 段 crontab，引擎 APScheduler 口径）、
     * {@code phase} ∈ {external_primary, dual, internal_only}、{@code status} ∈ {0,1}、
     * {@code billTypes} 是已知类型编码（复用 sources 注册表）、{@code verifyLimit >= 0}。</p>
     *
     * <p>返回 {@code {valid, errors:[{field,message}]}}；前端把 {@code field} 对到表单项即可就地标红，
     * 不必等保存时吃一个 400。</p>
     */
    @PostMapping("/validate")
    @Operation(summary = "校验同步配置（不落库；返回逐字段错误）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> validateConfig(
            @RequestBody(required = false) SyncDataSourceConfig config) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.validateConfig(config)));
    }

    // ==================== 按配置暂停 / 取消 / 对账 / 回填 ====================
    // 这几个端点把引擎已有的生产级能力补到 Java 管理端。注意与上面 `/engine/*` 的全局
    // 暂停/继续**并存且不互相影响**：那是「重启应用前先停稳全部」，这里是「这一条配置停一下」。

    /**
     * **按配置暂停**同步（转发引擎 {@code POST /api/sync/pause}，body {@code {"config_id": id}}）。
     *
     * <p>与全局暂停的区别：全局那处发的是空体，引擎按「全部配置」处理 ——
     * 「暂停一条」和「暂停全部」是两种意图，不能让一条配置的操作波及别的租户。</p>
     *
     * <p>语义（引擎侧）：当前页处理完才停（不留半个单据），断点落库，之后「立即同步」从断点续传。</p>
     */
    @PostMapping("/{id}/pause")
    @Operation(summary = "暂停该配置的同步（页边界平滑停车，保留断点）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> pauseConfig(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.pauseConfig(id, true)));
    }

    /** **按配置继续**（清除该配置的暂停标志，下次同步从断点续传） */
    @PostMapping("/{id}/resume")
    @Operation(summary = "继续该配置的同步（清除暂停标志，从断点续传）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resumeConfig(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.pauseConfig(id, false)));
    }

    /**
     * **取消任务**（body {@code {"jobId": "..."}} → 引擎 {@code POST /api/sync/cancel}）。
     *
     * <p>「暂停」是优雅停车（当前页跑完）；「取消」是直接把这次任务停掉，作业记
     * {@code cancelled}。作业已经结束时引擎回「没有可取消的任务」，这里原样透传，
     * 前端据此提示而不是显示成失败。</p>
     */
    @PostMapping("/cancel")
    @Operation(summary = "取消同步任务（按 jobId；与暂停不同，立即停止本次作业）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> cancelJob(
            @RequestBody(required = false) Map<String, Object> body) {
        Object raw = body == null ? null : body.get("jobId");
        if (raw == null && body != null) {
            raw = body.get("job_id");
        }
        return ResponseEntity.ok(ApiResponse.success(
                syncConfigService.cancelJob(raw == null ? null : String.valueOf(raw))));
    }

    /**
     * **源端删除对账**（body {@code {"configId":N,"billType?":"601","maxPages?":50}}）。
     *
     * <p>拉取式同步看不到源端删除：源端删了单，本地照旧按它算库存和应收应付。
     * 本接口把源端单号全集翻一遍与本地台账求差集，**只报告、绝不删改** —— 差异必须先人工确认
     * （「看不见」的原因不止删除：权限收窄 / 红冲 / 只翻了几页）。</p>
     *
     * <p>⚠️ 前端必须按「慢接口」处理（可能翻几百页，后端超时给了 15 分钟），并优先展示
     * {@code truncated}：为 true 表示该类没翻完，missing 数不能当删除依据。</p>
     */
    @PostMapping("/reconcile-deleted")
    @Operation(summary = "源端删除对账（只报告差异，不删改任何数据）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reconcileDeleted(
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> in = body == null ? Map.of() : body;
        Long configId = toLong(in, "configId", "config_id");
        if (configId == null) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false, "message", "configId 不能为空")));
        }
        String billType = toText(in, "billType", "bill_type");
        Long maxPages = toLong(in, "maxPages", "max_pages");
        return ResponseEntity.ok(ApiResponse.success(
                syncConfigService.reconcileDeleted(configId, billType,
                        maxPages == null ? null : maxPages.intValue())));
    }

    /**
     * **本地回填**（body {@code {"billType?","dryRun?","allowUnverified?","columns?":["status"]}}）。
     *
     * <p>路径 {@code /{id}/repair} 与 query 参数版**同一个 URL**：Spring 允许「query 参数版」与
     * 「JSON 体版」共存，按请求是否带 body 各自落到对应方法 —— 老调用方（query 参数）行为不变，
     * 新调用方可以带 {@code columns} / {@code allowUnverified}。</p>
     *
     * <p>⚠️ {@code allowUnverified=true} 会绕过「只回写本地没改过的行」的安全闸门，
     * 前端必须是显式勾选 + 二次确认，不能默认带上。</p>
     */
    @PostMapping("/{id}/repair")
    @Operation(summary = "本地补齐/回填（不重拉源系统；可按列、可试跑）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> repairByBody(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, Object> body) {
        if (body == null || body.isEmpty()) {
            // 空体 = 老调用方（无 body）或误发：退回 query 参数语义（恒安全模式）
            return ResponseEntity.ok(ApiResponse.success(
                    syncConfigService.repairLocal(id, null, false, false, null)));
        }
        String billType = toText(body, "billType", "bill_type");
        boolean dryRun = toBool(body, "dryRun", "dry_run");
        boolean allowUnverified = toBool(body, "allowUnverified", "allow_unverified");
        List<String> columns = toTextList(body, "columns");
        return ResponseEntity.ok(ApiResponse.success(
                syncConfigService.repairLocal(id, billType, dryRun, allowUnverified, columns)));
    }

    // ==================== 资料（主数据）删除对账 / 按编码软删 ====================
    // 与上面的「单据删除」一族**并行且互不影响**：单据按 source_ids（单号）软删，
    // 资料按 kind + codes（商品/客户/仓库等档案编码）软删。两条通道的确认词也不同
    // （SOFT_DELETE vs MASTER_SOFT_DELETE），串用不会生效 —— 少一个字符就是试跑。

    /**
     * **资料删除对账**（body {@code {"configId":N,"kinds?":["goods","customer",...]}}）。
     *
     * <p>拉取式同步同样看不见**档案**被删：源端把某个商品/客户/仓库删了，本地照旧拿它算库存与往来。
     * 本接口让引擎逐类翻一遍源端档案编码，与本地表求差集，**只报告、绝不删改** —— 差异必须人工确认
     * （「看不见」的原因不止删除：权限收窄 / 分页截断 / 报表口径变化）。</p>
     *
     * <p>⚠️ 前端必须按「慢接口」处理（引擎要逐类翻完源端档案，后端超时给了 15 分钟），
     * 并优先展示每类的 {@code truncated}：为 true 表示该类没翻完，missing 数不能当删除依据。</p>
     *
     * @param body {@code configId}（必填，先校验租户归属）、{@code kinds}（可选，缺省 = 引擎默认清单）
     */
    @PostMapping("/master-deletion/scan")
    @Operation(summary = "资料删除对账（只报告源端查不到的档案编码，不删改任何数据）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> scanMasterDeletion(
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> in = body == null ? Map.of() : body;
        Long configId = toLong(in, "configId", "config_id");
        if (configId == null) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false, "results", List.of(), "message", "configId 不能为空")));
        }
        List<String> kinds = toTextList(in, "kinds");
        return ResponseEntity.ok(ApiResponse.success(
                syncConfigService.scanMasterDeletion(configId, kinds)));
    }

    /**
     * **资料按编码软删**（body {@code {"configId":N,"kind":"goods","codes":["...","..."],
     * "actor?":"...","dryRun?":true,"confirm?":"MASTER_SOFT_DELETE"}}）。
     *
     * <p>语义：<b>只按你列出的编码软删，不会删除整个类型</b>。{@code codes} 为空时服务层直接拒绝
     * （一次请求都不发）—— 空名单在引擎侧等于「什么都不做」，返回成功会让人以为已经清理完。</p>
     *
     * <p>两段式：默认 {@code dryRun=true} 只回 {@code matched / affected}；真删必须显式
     * {@code dryRun=false} <b>且</b> {@code confirm=MASTER_SOFT_DELETE}，否则按试跑处理并在
     * {@code notice} 里说明 —— 宁可「什么都没删」。</p>
     */
    @PostMapping("/master-deletion/soft-delete")
    @Operation(summary = "资料按编码软删（两段式：默认试跑，带 confirm=MASTER_SOFT_DELETE 才真删）")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> softDeleteMaster(
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> in = body == null ? Map.of() : body;
        Long configId = toLong(in, "configId", "config_id");
        if (configId == null) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "success", false, "message", "configId 不能为空")));
        }
        String kind = toText(in, "kind");
        List<String> codes = toTextList(in, "codes", "code");
        String actor = toText(in, "actor");
        // dryRun 缺省 true：字段缺失时**按试跑**处理，绝不默认真删
        Object rawDryRun = in.get("dryRun") != null ? in.get("dryRun") : in.get("dry_run");
        Boolean dryRun = rawDryRun == null ? Boolean.TRUE : toBool(in, "dryRun", "dry_run");
        String confirm = toText(in, "confirm");
        return ResponseEntity.ok(ApiResponse.success(
                syncConfigService.softDeleteMaster(configId, kind, codes, actor, dryRun, confirm)));
    }

    // ==================== 引擎就绪 ====================

    /**
     * **引擎就绪快照**（透传 {@code GET /health} 的 {@code readiness}）。
     *
     * <p>「进程活着」与「依赖是好的」是两件事：引擎的 /health 在 DB 不可用时仍是 200，
     * 只有 {@code readiness.db=false} 才说明它是「活着但干不了活」。前端状态栏用它区分
     * 「引擎没起来」与「引擎在跑但数据库/死信有问题」。</p>
     *
     * <p>引擎不可达时返回 {@code reachable=false} + message（HTTP 仍是 200，不是 500）——
     * 这是「现在没有引擎」，不是「这个接口坏了」。</p>
     */
    @GetMapping("/engine/readiness")
    @Operation(summary = "引擎就绪快照（DB 连通性 / 待处理死信 / 最老 running 作业）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> engineReadiness() {
        return ResponseEntity.ok(ApiResponse.success(syncConfigService.engineReadiness()));
    }

    // ==================== 字段漂移 / 配置变更审计 ====================

    /**
     * **源端字段漂移列表**（{@code sync_schema_drift}，按会话租户过滤、分页）。
     *
     * <p>回答「源系统新增了哪些字段我们还没接」—— 不接的字段在业务表里会静默丢失，
     * 同步日志却全绿。{@code resolved} 不传 = 不过滤；传 false = 只看待处理。</p>
     */
    @GetMapping("/schema-drift")
    @Operation(summary = "源端字段漂移列表（引擎巡检发现的新字段，分页）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> schemaDrift(
            @RequestParam(required = false) String sourceType,
            @RequestParam(required = false) Boolean resolved,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        return ResponseEntity.ok(ApiResponse.success(
                syncConfigService.listSchemaDrift(sourceType, resolved, pageNum, pageSize)));
    }

    /**
     * **标记漂移已处理 / 撤销处理**（{@code POST /schema-drift/{id}/resolve}）。
     *
     * <p>body {@code {"resolved": true}}（缺省即 true）。只改 {@code resolved} 一列 ——
     * 漂移行是引擎巡检的事实记录（首次/最近发现时间、样例提示），人工处理的全部语义就是
     * 「我看过并处理了，别在待处理列表里再催我」。</p>
     *
     * <p>返回 {@code {success, id, resolved, affected}}：{@code affected=0} 只可能是
     * 「这条漂移不存在 / 不属于当前租户」，此时 {@code success=false} 并给出可读原因 ——
     * 不能回一个「成功」让人误以为已经处理掉了。</p>
     */
    @PostMapping("/schema-drift/{id}/resolve")
    @Operation(summary = "标记源端字段漂移已处理（或撤销）；只改 resolved 一列")
    @SaCheckPermission("system:dataimport:sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resolveSchemaDrift(
            @PathVariable Long id,
            @RequestBody(required = false) SyncOpsDtos.DriftResolveRequest body) {
        boolean resolved = body == null || body.getResolved() == null || body.getResolved();
        int affected = syncConfigService.resolveSchemaDrift(id, resolved);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("resolved", resolved);
        out.put("affected", affected);
        out.put("success", affected > 0);
        if (affected == 0) {
            out.put("message", "漂移记录不存在或不属于当前租户");
        }
        return ResponseEntity.ok(ApiResponse.success(out));
    }

    /**
     * **配置变更审计**（{@code sync_config_audit}，按会话租户过滤、分页）。
     *
     * <p>记录 {@code phase / sync_cron / auto_sync_enabled / status / bill_types} 五个字段的
     * 字段级变更：谁、什么时候、把哪个字段从什么改成了什么。{@code configId} 不传 = 本租户全部配置。</p>
     */
    @GetMapping("/audit")
    @Operation(summary = "同步配置变更审计（高影响字段的字段级变更记录，分页）")
    @SaCheckPermission("system:dataimport:list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> configAudit(
            @RequestParam(required = false) Long configId,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        return ResponseEntity.ok(ApiResponse.success(
                syncConfigService.listConfigAudit(configId, pageNum, pageSize)));
    }

    // ==================== 请求体解析辅助（兼容驼峰/下划线） ====================

    /** 取字符串值：多个候选键名按顺序取第一个非 null 的 */
    private static String toText(Map<String, Object> body, String... keys) {
        for (String key : keys) {
            Object v = body.get(key);
            if (v != null) {
                String text = String.valueOf(v).trim();
                return text.isEmpty() ? null : text;
            }
        }
        return null;
    }

    /** 取数值：雪花号按字符串解析，避免前端 number 精度已丢时再出错 */
    private static Long toLong(Map<String, Object> body, String... keys) {
        String text = toText(body, keys);
        if (text == null) {
            return null;
        }
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 取布尔值：接受 true/false 与 1/0（JSON 里两种写法都常见），缺省 false */
    private static boolean toBool(Map<String, Object> body, String... keys) {
        for (String key : keys) {
            Object v = body.get(key);
            if (v instanceof Boolean b) {
                return b;
            }
            if (v != null) {
                String text = String.valueOf(v).trim();
                return "true".equalsIgnoreCase(text) || "1".equals(text);
            }
        }
        return false;
    }

    /** 取字符串列表（数组或逗号串都接住；多个候选键名按顺序取第一个有值的，兼容驼峰/下划线） */
    private static List<String> toTextList(Map<String, Object> body, String... keys) {
        Object v = null;
        for (String key : keys) {
            v = body.get(key);
            if (v != null) {
                break;
            }
        }
        if (v == null) {
            return List.of();
        }
        if (v instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
            return out;
        }
        String text = String.valueOf(v).trim();
        if (text.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : text.split(",")) {
            if (!part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }
}
