package cn.aiedge.integration.controller;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.integration.mapper.SyncDeadLetterMapper;
import cn.aiedge.integration.model.SyncDeadLetter;
import cn.aiedge.integration.service.SyncConfigService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 同步死信控制器：把「哪些单据一直没同步成功」从「只能改库」变成「界面上能看、能重投」。
 *
 * <p><b>背景</b>：{@code sync_dead_letter} 表 2026-09-30 就建好了（V11.571.0），
 * 建表动机原文是「原先失败只在日志留一行……无法回答『哪些单据一直没同步成功』」。
 * 但载体有了之后，Java 侧 0 引用、前端 0 引用 —— 表的动机只达成了一半。
 * 本控制器补上「能看见」那另一半。</p>
 *
 * <p><b>租户隔离</b>：死信含单据号与外部系统返回的错误明细，必须按会话租户过滤。
 * 与 {@link SyncHistoryController} 同口径：Mapper 手写 SQL 显式带 tenant_id；
 * 取不到会话租户时返回 -1（匹配不到任何行，宁可空列表也不跨租户泄漏）。</p>
 *
 * <p><b>重投不等于「改个状态就完事」</b>：引擎调度器每
 * {@code DEAD_LETTER_RETRY_INTERVAL_MINUTES}（默认 10）分钟扫一次到期死信。
 * 本控制器把行置回 pending + next_retry_at=NULL（即引擎文档写明的人工干预方式），
 * 再顺手把该配置的增量同步立即投递给引擎；而引擎的 {@code /api/sync/trigger}
 * 只接收请求、真正搬运由它自己的调度异步执行，所以回执只说「已投递」，不谎报「已同步」。</p>
 */
@RestController
@RequestMapping("/api/v1/sync-dead-letter")
@RequiredArgsConstructor
@SaCheckLogin
@Tag(name = "同步死信", description = "查看同步失败的单据并重投")
public class SyncDeadLetterController {

    /** 一次最多返回多少条：死信按 fingerprint 去重、正常情况下不会多，给个硬上限防爆响应 */
    private static final int MAX_LIMIT = 500;

    private final SyncDeadLetterMapper deadLetterMapper;
    private final SyncConfigService syncConfigService;

    /**
     * 列表不分页：死信按 fingerprint 去重（同一条失败只累加 attempts、不插新行），
     * 行数天然受控，一次取回再按状态在前端筛更省一次往返。
     */
    @SaCheckPermission("system:dataimport:list")
    @GetMapping
    @Operation(summary = "查询本租户的同步死信（最近若干条）")
    public ResponseEntity<ApiResponse<List<SyncDeadLetter>>> list(
            @RequestParam(defaultValue = "200") int limit) {
        int capped = Math.max(1, Math.min(limit, MAX_LIMIT));
        return ResponseEntity.ok(ApiResponse.success(
                deadLetterMapper.selectByTenant(currentTenantId(), capped)));
    }

    @SaCheckPermission("system:dataimport:sync")
    @PostMapping("/{id}/retry")
    @Operation(summary = "重投：把死信重新入队，并尝试立即投递该配置的增量同步")
    public ResponseEntity<ApiResponse<Map<String, Object>>> retry(@PathVariable Long id) {
        Long tenantId = currentTenantId();

        SyncDeadLetter row = deadLetterMapper.selectByIdScoped(id, tenantId);
        if (row == null) {
            return ResponseEntity.ok(ApiResponse.success(
                    result(false, false, "记录不存在或不属于当前租户")));
        }

        int updated = deadLetterMapper.requeue(id, tenantId);
        if (updated == 0) {
            return ResponseEntity.ok(ApiResponse.success(
                    result(false, false, "重新入队失败，请刷新后重试")));
        }

        // 立即投递，不让用户干等 ≤10 分钟的下个调度周期。
        // 但引擎的 /api/sync/trigger 只接收请求、真正搬运由它自己的调度执行 ⇒ 只能说「已投递」。
        if (row.getConfigId() == null) {
            return ResponseEntity.ok(ApiResponse.success(result(true, false,
                    "已重新入队。该记录未关联同步配置，只能等引擎按周期重试，不会立即执行。")));
        }

        Map<String, Object> dispatchedResult = syncConfigService.triggerSync(row.getConfigId(), "incremental");
        boolean dispatched = Boolean.TRUE.equals(dispatchedResult.get("success"));
        String message = dispatched
                ? "已重新入队，并已把该配置的增量同步投递给同步引擎（引擎异步执行，稍后可在此查看结果）。"
                : "已重新入队。立即投递未成功：" + dispatchedResult.getOrDefault("message", "同步引擎未响应")
                  + "。引擎恢复后会按周期自动重试。";
        return ResponseEntity.ok(ApiResponse.success(result(true, dispatched, message)));
    }

    /** 重投回执：字段顺序固定，且允许将来加空值（Map.of 不允许 null） */
    private Map<String, Object> result(boolean requeued, boolean dispatched, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("requeued", requeued);
        map.put("dispatched", dispatched);
        map.put("message", message);
        return map;
    }

    /** 当前会话租户；取不到时返回 -1（不匹配任何行，宁可空列表也不跨租户泄漏） */
    private Long currentTenantId() {
        try {
            Object tenantId = StpUtil.getSession().get("tenantId");
            if (tenantId instanceof Number) {
                return ((Number) tenantId).longValue();
            }
        } catch (Exception ignored) {
            // 未登录由 @SaCheckLogin 拦截
        }
        return -1L;
    }
}
