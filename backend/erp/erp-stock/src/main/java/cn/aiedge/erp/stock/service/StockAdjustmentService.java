package cn.aiedge.erp.stock.service;

import cn.aiedge.erp.stock.dto.StockAdjustmentPostResult;
import cn.aiedge.erp.stock.entity.StockAdjustment;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * 库存调整单服务（第三种库存语义：外部绝对量镜像）。
 *
 * <p><b>分工（裁决书 §2）</b>：**同步引擎只写 `erp_stock_adjustment(-item)` 草稿**，
 * 过账由本进程执行（定时扫 DRAFT/FAILED）。刻意**不提供**"给外部系统调用的建单 HTTP 端点" ——
 * 本仓 `ReceiptServiceImpl` 已有"裸调 ERP 端点被 SaInterceptor 拦 401 并回滚整个事务"的前车之鉴。</p>
 *
 * <p>过账只经 {@link StockService#adjustToAbsolute} 这一个绝对量写入口，
 * 禁止任何旁路直写 {@code erp_stock}（`tools/audit-stock-write-bypass.py` 守这条）。</p>
 *
 * @since 2026-10-02（第三批 T2 / 拍板 D2）
 */
public interface StockAdjustmentService extends IService<StockAdjustment> {

    /**
     * 取调整单详情（含明细）。
     *
     * @param adjustmentId 调整单 id
     * @return 含明细的单据；不存在返回 null
     */
    StockAdjustment getDetail(Long adjustmentId);

    /**
     * 过账一张调整单：逐明细调 {@link StockService#adjustToAbsolute}。
     *
     * <p>状态机：{@code DRAFT/FAILED → POSTING → POSTED / FAILED}。
     * {@code POSTED} 为终态不可重入；{@code POSTING} 表示在飞，避免并发双过账。</p>
     *
     * <p><b>刻意不加 {@code @Transactional}</b>：逐明细各自成一个事务，单条脏数据不拖垮整单，
     * 也避开「PG 语句报错即 abort 整个事务 / 应用不支持 Spring 保存点」的坑
     * （见记忆 `aiready-pg-tx-abort-and-savepoint`）。</p>
     *
     * @param adjustmentId 调整单 id
     * @return 计数结果（total/applied/skipped/failed）
     */
    StockAdjustmentPostResult post(Long adjustmentId);

    /**
     * 把某租户待过账的调整单过账（供定时任务与手工补偿用）。
     *
     * <p>处理集 = {@code DRAFT} + {@code FAILED}（可重试） + **超时未完成的 {@code POSTING}**
     * （进程崩溃留下的在飞单，按 5 分钟租约回收）。</p>
     *
     * @return 本次成功过账的**明细**条数合计
     */
    int postPending(Long tenantId);
}
