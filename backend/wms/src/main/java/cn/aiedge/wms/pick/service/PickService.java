package cn.aiedge.wms.pick.service;

import cn.aiedge.base.sales.SaleOrderProvider;
import cn.aiedge.wms.entity.WmsPickWave;
import cn.aiedge.wms.entity.WmsPickTask;
import cn.aiedge.wms.entity.WmsPickDetail;
import cn.aiedge.wms.pick.dto.PickTaskQuery;
import cn.aiedge.wms.pick.dto.PickTaskDetailVO;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.math.BigDecimal;
import java.util.List;

public interface PickService {
    // 波次
    WmsPickWave createWave(List<Long> saleOrderIds);
    /**
     * 按销售订单生成拣货波次、任务与明细（ERP 下达销售订单的**兜底/重放/外部系统入口**）。
     *
     * <p>口径：按仓库拆波次（一仓一波次）；一个订单一个任务；明细逐行取「未出库量」，库位留空。
     * 只对可拣货状态且存在未出库行的订单建单；同一来源订单已有未结束任务时跳过（幂等）。
     * 数据来源经 core-base 的 {@link cn.aiedge.base.sales.SaleOrderProvider}，WMS 不直连销售模块。</p>
     *
     * <p><b>与 {@link #createTasksFromBriefs} 的关系</b>：本方法只负责「按 id 经 provider 解析」，
     * 真正的建单逻辑委托给 {@link #createTasksFromBriefs}，全仓仅一份建单实现。
     * 主通道（ERP 审批通过事件）直接调 {@link #createTasksFromBriefs}，不经过本方法。</p>
     *
     * @return 本次真正创建出来的拣货任务（跳过/失败的不在其中）；无需创建时返回空列表
     */
    List<WmsPickTask> createTasksForOrders(List<Long> saleOrderIds);

    /**
     * 按已解析好的「订单头 + 可拣行」建单（唯一建单实现，待办 #33）。
     *
     * <p>两条调用路径：① ERP 审批通过事件的 WMS 监听器（主通道，直接带载荷，无竞态）；
     * ② {@link #createTasksForOrders}（HTTP 兜底通道，先经 provider 解析再委托本方法）。</p>
     *
     * <p>口径与幂等与 {@link #createTasksForOrders} 完全一致（同仓库拆波次、一订单一任务、
     * 同一 {@code sourceOrderId} 已有未结束任务则跳过）。</p>
     *
     * @param briefs 建单摘要列表；为空时返回空列表
     * @return 本次真正创建出来的拣货任务
     */
    List<WmsPickTask> createTasksFromBriefs(List<SaleOrderProvider.SaleOrderPickBrief> briefs);
    boolean saveWave(WmsPickWave wave);
    boolean updateWave(WmsPickWave wave);
    WmsPickWave getWaveById(Long id);
    Page<WmsPickWave> pageWave(Page<WmsPickWave> page, WmsPickWave query);
    boolean removeWave(Long id);
    // 任务
    boolean saveTask(WmsPickTask task);
    boolean updateTask(WmsPickTask task);
    WmsPickTask getTaskById(Long id);
    Page<WmsPickTask> pageTask(Page<WmsPickTask> page, WmsPickTask query);
    List<WmsPickTask> listByWaveId(Long waveId);
    boolean removeTask(Long id);
    // 明细
    boolean saveDetail(WmsPickDetail detail);
    boolean updateDetail(WmsPickDetail detail);
    WmsPickDetail getDetailById(Long id);
    List<WmsPickDetail> listByTaskId(Long taskId);
    // 明细整体保存（先删后插，仅待处理状态可操作）
    void saveDetails(Long taskId, List<WmsPickDetail> details);
    // 操作
    void startPick(Long taskId, Long userId, String userName);
    void confirmPickItem(Long detailId, BigDecimal pickedQuantity);
    void markShortage(Long detailId, BigDecimal shortageQuantity);
    void completePick(Long taskId);
    void cancelTask(Long taskId, String reason);

    // 金标准查询/编号
    String generateNo();
    Page<WmsPickTask> pageOrderByQuery(PickTaskQuery query);
    Page<PickTaskDetailVO> pageDetail(PickTaskQuery query);
}
