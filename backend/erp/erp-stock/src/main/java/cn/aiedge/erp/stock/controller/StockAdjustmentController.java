package cn.aiedge.erp.stock.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.stock.dto.StockAdjustmentPostResult;
import cn.aiedge.erp.stock.entity.StockAdjustment;
import cn.aiedge.erp.stock.service.StockAdjustmentService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 库存调整单（第三种库存语义：外部绝对量镜像）。
 *
 * <p><b>这条链路存在的原因</b>：同步引擎拿到的是外部系统的**绝对量**，
 * 而 Java 侧库存入口是**事件式**（增减量）。此前没有绝对量单据，同步引擎就自己
 * {@code UPDATE erp_stock} —— 绕过行锁/乐观锁/审计。现在：成单 → 过账走
 * {@link cn.aiedge.erp.stock.service.StockService#adjustToAbsolute} 唯一写入口。</p>
 *
 * @since 2026-10-02（第三批 T2 / 拍板 D2）
 */
@Slf4j
@RestController
@RequestMapping("/api/erp/stock/adjustment")
@RequiredArgsConstructor
public class StockAdjustmentController {

    private final StockAdjustmentService stockAdjustmentService;

    /**
     * 会话租户。**取不到就显式失败，不回落到任何默认租户** ——
     * 调整单直接改库存数量，串租户的后果比看板串数严重得多。
     */
    private long currentTenantId() {
        Long tid = cn.aiedge.base.config.MyBatisPlusConfig.getCurrentTenantIdValue();
        if (tid == null) {
            throw new BusinessException(401, "无法确定当前租户，请重新登录");
        }
        return tid;
    }

    /**
     * ⚠️ **刻意没有 `POST /from-sync`**（裁决书 §2）：同步引擎只写
     * `erp_stock_adjustment(-item)` **草稿**，过账由本进程的定时任务执行
     * （`scheduledPostPendingDrafts`）。原因是本仓已有前车之鉴：
     * `ReceiptServiceImpl` 当年裸调 ERP 端点被 SaInterceptor 拦成 401、异常还会回滚整个事务；
     * 再开一个"给外部系统调用"的业务端点，等于重新引入服务令牌/放行清单/鉴权漂移/跨进程事务边界
     * 四类问题。要触发实时过账，也应由同步引擎写一行 outbox 或消息，而不是调业务 HTTP。
     */

    /** 过账单张调整单（重复调用幂等：已 applied 的明细跳过）。 */
    @SaCheckPermission("stock:adjustment:post")
    @PostMapping("/{id}/post")
    public ResponseEntity<StockAdjustmentPostResult> post(@PathVariable Long id) {
        return ResponseEntity.ok(stockAdjustmentService.post(id));
    }

    /** 把本租户「待过账/失败/超时在飞」的单过账（手工补偿入口；正常由定时任务做）。 */
    @SaCheckPermission("stock:adjustment:post")
    @PostMapping("/post-pending")
    public ResponseEntity<Integer> postPending() {
        return ResponseEntity.ok(stockAdjustmentService.postPending(currentTenantId()));
    }

    @SaCheckPermission("stock:adjustment:list")
    @GetMapping("/page")
    public ResponseEntity<Page<StockAdjustment>> page(
            @RequestParam(defaultValue = "1") long pageNum,
            @RequestParam(defaultValue = "10") long pageSize,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long warehouseId) {
        LambdaQueryWrapper<StockAdjustment> qw = new LambdaQueryWrapper<StockAdjustment>()
                .eq(source != null && !source.isEmpty(), StockAdjustment::getSource, source)
                .eq(status != null && !status.isEmpty(), StockAdjustment::getStatus, status)
                .eq(warehouseId != null, StockAdjustment::getWarehouseId, warehouseId)
                .orderByDesc(StockAdjustment::getId);
        return ResponseEntity.ok(stockAdjustmentService.page(new Page<>(pageNum, pageSize), qw));
    }

    @SaCheckPermission("stock:adjustment:detail")
    @GetMapping("/{id}")
    public ResponseEntity<StockAdjustment> detail(@PathVariable Long id) {
        StockAdjustment doc = stockAdjustmentService.getDetail(id);
        if (doc == null) {
            throw BusinessException.notFound("库存调整单不存在");
        }
        return ResponseEntity.ok(doc);
    }
}
