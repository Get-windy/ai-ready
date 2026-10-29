package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.erp.stock.dto.StockAdjustmentPostResult;
import cn.aiedge.erp.stock.entity.StockAdjustment;
import cn.aiedge.erp.stock.entity.StockAdjustmentItem;
import cn.aiedge.erp.stock.mapper.StockAdjustmentItemMapper;
import cn.aiedge.erp.stock.mapper.StockAdjustmentMapper;
import cn.aiedge.erp.stock.service.StockAdjustmentService;
import cn.aiedge.erp.stock.service.StockService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 库存调整单服务实现（第三种库存语义：外部绝对量镜像）。
 *
 * @since 2026-10-02（第三批 T2 / 拍板 D2）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockAdjustmentServiceImpl extends ServiceImpl<StockAdjustmentMapper, StockAdjustment>
        implements StockAdjustmentService {

    /** 号段业务类型（模板行见 V11.598.0） */
    private static final String BIZ_TYPE = "KCTZ";

    /** 定时任务每轮最多处理的单据数（避免单轮过长） */
    private static final int MAX_DRAFTS_PER_ROUND = 20;

    /** 在飞单（POSTING）的租约：超过它就认为持有者已崩，可回收重试 */
    private static final int POSTING_LEASE_MINUTES = 5;

    private final StockAdjustmentItemMapper itemMapper;
    private final StockService stockService;
    private final BizNumberGeneratorService bizNumberGeneratorService;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public StockAdjustment getDetail(Long adjustmentId) {
        StockAdjustment doc = this.getById(adjustmentId);
        if (doc == null) {
            return null;
        }
        doc.setItems(listItems(doc.getId()));
        return doc;
    }

    /**
     * 过账一张调整单。
     *
     * <p><b>刻意不加 {@code @Transactional}</b>：逐明细各自成一个事务，单条脏数据不拖垮整单，
     * 也避开「PG 语句报错即 abort 整个事务 / 应用不支持 Spring 保存点」的坑。</p>
     */
    @Override
    public StockAdjustmentPostResult post(Long adjustmentId) {
        StockAdjustment doc = this.getById(adjustmentId);
        if (doc == null) {
            throw BusinessException.notFound("库存调整单不存在");
        }
        StockAdjustmentPostResult result = new StockAdjustmentPostResult();
        result.setAdjustmentId(doc.getId());
        result.setAdjustNo(doc.getAdjustNo());

        List<StockAdjustmentItem> items = listItems(doc.getId());
        result.setTotal(items.size());

        // 终态不可重入；在飞单不抢（避免并发双过账）
        if (StockAdjustment.STATUS_POSTED.equals(doc.getStatus())) {
            result.setSkipped(items.size());
            return result;
        }

        // 同步引擎直插的草稿没有单号（拿不到 Java 号段）⇒ 过账时补号
        if (!StringUtils.hasText(doc.getAdjustNo())) {
            doc.setAdjustNo(bizNumberGeneratorService.nextNumber(
                    BIZ_TYPE, doc.getTenantId() != null ? doc.getTenantId() : 1L, "zh_CN"));
        }
        // 置 POSTING 作为并发闸门。刻意用一个**只带 id+status 的轻量实例**更新：
        // ① 只写状态，不会把内存里其它改动顺带写回；② 状态流转在留痕/审计里可分辨。
        // 非事务：崩溃留下的在飞单由租约回收，见 postPending。
        this.updateById(new StockAdjustment()
                .setId(doc.getId())
                .setStatus(StockAdjustment.STATUS_POSTING));
        doc.setStatus(StockAdjustment.STATUS_POSTING);

        int applied = 0;
        int skipped = 0;
        int failed = 0;
        for (StockAdjustmentItem it : items) {
            if (Boolean.TRUE.equals(it.getApplied())) {
                skipped++;                       // 已过账：重复提交时天然幂等，不再动库存
                continue;
            }
            try {
                StockService.StockAdjustResult r = stockService.adjustToAbsolute(
                        it.getProductId(), doc.getWarehouseId(), it.getQtyAfter(), it.getUnitCost());
                if (r == null) {
                    throw BusinessException.badRequest("绝对量非法（为空或为负）");
                }
                if (r.diff().signum() == 0) {
                    // 空调整（账面已等于目标量）：不应出现在明细里（建单侧已过滤）。
                    // 走到这里只可能是建单与过账之间账面被别的路径改成了同值 —— 记录并标 applied 收口，
                    // 不重复入账、也不再重试。
                    log.warn("调整单 {} 明细 productId={} 的空调整（diff=0），按已处理收口",
                            doc.getAdjustNo(), it.getProductId());
                }
                it.setQtyBefore(r.qtyBefore())
                        .setQtyAfter(r.qtyAfter())
                        .setDiffQty(r.diff())
                        .setDiffCostAmount(it.getUnitCost() != null
                                ? r.diff().multiply(it.getUnitCost()).setScale(2, RoundingMode.HALF_UP)
                                : null)
                        .setApplied(true)
                        .setFailReason(null);
                itemMapper.updateById(it);
                applied++;
            } catch (Exception e) {
                failed++;
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                it.setApplied(false)
                        .setFailReason(msg.length() > 480 ? msg.substring(0, 480) : msg);
                try {
                    itemMapper.updateById(it);
                } catch (Exception ignore) {
                    log.warn("写入失败原因也失败: itemId={}", it.getId());
                }
                log.warn("调整单 {} 明细 productId={} 过账失败: {}", doc.getAdjustNo(), it.getProductId(), msg);
            }
        }

        // 计数以实际落库为准（验收 (c)：返回的 applied 必须等于 applied=true 的明细数）
        long appliedInDb = countApplied(doc.getId());
        if (appliedInDb != applied + skipped) {
            log.error("计数不一致！调整单 {} 返回 applied={} skipped={}，但库里 applied=true 有 {} 条",
                    doc.getAdjustNo(), applied, skipped, appliedInDb);
        }
        result.setApplied(applied);
        result.setSkipped(skipped);
        result.setFailed(failed);

        BigDecimal[] sums = sumDiff(doc.getId());
        doc.setItemCount(items.size())
                .setDiffQuantity(sums[0])
                .setDiffCostAmount(sums[1]);
        if (failed == 0) {
            doc.setStatus(StockAdjustment.STATUS_POSTED)
                    .setPostedAt(LocalDateTime.now())
                    .setPostedBy(0L);            // 0 = 系统（同步镜像）
        } else {
            doc.setStatus(StockAdjustment.STATUS_FAILED);   // 可被下轮重试
        }
        this.updateById(doc);
        log.info("调整单 {} 过账完成: total={} applied={} skipped={} failed={}",
                doc.getAdjustNo(), result.getTotal(), applied, skipped, failed);
        return result;
    }

    @Override
    public int postPending(Long tenantId) {
        LocalDateTime leaseCutoff = LocalDateTime.now().minusMinutes(POSTING_LEASE_MINUTES);
        List<StockAdjustment> pending = this.list(new LambdaQueryWrapper<StockAdjustment>()
                .eq(StockAdjustment::getTenantId, tenantId)
                .and(w -> w
                        .in(StockAdjustment::getStatus,
                                StockAdjustment.STATUS_DRAFT, StockAdjustment.STATUS_FAILED)
                        .or(o -> o.eq(StockAdjustment::getStatus, StockAdjustment.STATUS_POSTING)
                                .lt(StockAdjustment::getUpdateTime, leaseCutoff)))
                .orderByAsc(StockAdjustment::getId)
                .last("LIMIT " + MAX_DRAFTS_PER_ROUND));
        int total = 0;
        for (StockAdjustment doc : pending) {
            try {
                total += post(doc.getId()).getApplied();
            } catch (Exception e) {
                log.error("过账调整单 {} 失败: {}", doc.getAdjustNo(), e.getMessage());
            }
        }
        return total;
    }

    /**
     * 过账调度：每 30 秒扫一轮各租户「DRAFT / FAILED / 超时 POSTING」的单。
     *
     * <p>为什么过账在 Java 侧：见 {@link StockAdjustmentService} 类注释（不新增对外业务端点）。</p>
     *
     * <p>必须逐租户设置上下文并 **finally 清理**：`erp_stock` 与调整单都受租户拦截器约束，
     * 不设上下文读/写不到行；不清理会把上一个租户的上下文留给下一次调度（串租户）。</p>
     *
     * <p><b>为什么这里不按「外链同步的切换阶段（phase）」过滤待过账单 —— 2026-10-14 决议。</b>
     * 阶段二（双系统并行）要求"库存以本系统为准"，看上去该在这里拦掉外链同步造的那批
     * {@code ABSOLUTE_MIRROR} 草稿（{@code source='QL361_SYNC'}）。但那条通道**不是同步专用**：
     * 手工调整与盘点也走同一个 {@code adjustToAbsolute}（其注释写明"外部镜像 / 手工调整 / 盘点实存"
     * 是同一件事的三个入口），而阶段二恰恰是本地照常出入库、照常盘点的时期 ——
     * 在这里按 phase 拦，等于把本系统自己的库存调整一起拦死。</p>
     *
     * <p>真正的闸门在**写入端**：{@code sync-engine/core/master_sync.py} 的
     * {@code MASTER_ABSOLUTE_KINDS} 在阶段二根本不会生成这批镜像草稿。没有草稿，这里自然无事可做。
     * 这也是本仓"一件事只有一个实现"的取舍 —— 两头各判一次 phase，迟早判得不一致。</p>
     */
    @Scheduled(fixedDelay = 30000, initialDelay = 60000)
    public void scheduledPostPending() {
        List<Long> tenantIds;
        try {
            tenantIds = jdbcTemplate.queryForList(
                    "SELECT id FROM sys_tenant WHERE deleted = 0 AND status = 1 ORDER BY id", Long.class);
        } catch (Exception e) {
            log.warn("读取启用租户失败，本轮跳过库存调整单过账: {}", e.getMessage());
            return;
        }
        for (Long tenantId : tenantIds) {
            try {
                cn.aiedge.base.config.MyBatisPlusConfig.setTempTenantId(tenantId);
                int posted = postPending(tenantId);
                if (posted > 0) {
                    log.info("库存调整单自动过账: tenant={} 明细 {} 条", tenantId, posted);
                }
            } catch (Exception e) {
                log.error("租户 {} 库存调整单自动过账失败: {}", tenantId, e.getMessage());
            } finally {
                cn.aiedge.base.config.MyBatisPlusConfig.clearTempTenantId();
            }
        }
    }

    // ------------------------------------------------------------------ 内部

    private List<StockAdjustmentItem> listItems(Long adjustmentId) {
        return itemMapper.selectList(new LambdaQueryWrapper<StockAdjustmentItem>()
                .eq(StockAdjustmentItem::getAdjustmentId, adjustmentId)
                .orderByAsc(StockAdjustmentItem::getId));
    }

    private long countApplied(Long adjustmentId) {
        Long n = itemMapper.selectCount(new LambdaQueryWrapper<StockAdjustmentItem>()
                .eq(StockAdjustmentItem::getAdjustmentId, adjustmentId)
                .eq(StockAdjustmentItem::getApplied, true));
        return n == null ? 0L : n;
    }

    /** 返回 [diffQuantity 合计, diffCostAmount 合计]，只统计已过账明细。 */
    private BigDecimal[] sumDiff(Long adjustmentId) {
        List<StockAdjustmentItem> applied = itemMapper.selectList(new LambdaQueryWrapper<StockAdjustmentItem>()
                .eq(StockAdjustmentItem::getAdjustmentId, adjustmentId)
                .eq(StockAdjustmentItem::getApplied, true));
        BigDecimal qty = BigDecimal.ZERO;
        BigDecimal cost = BigDecimal.ZERO;
        for (StockAdjustmentItem it : applied) {
            if (it.getDiffQty() != null) {
                qty = qty.add(it.getDiffQty());
            }
            if (it.getDiffCostAmount() != null) {
                cost = cost.add(it.getDiffCostAmount());
            }
        }
        return new BigDecimal[]{qty, cost};
    }
}
