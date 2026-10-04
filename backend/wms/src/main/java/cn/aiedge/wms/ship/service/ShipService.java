package cn.aiedge.wms.ship.service;

import cn.aiedge.wms.entity.WmsShipTask;
import cn.aiedge.wms.entity.WmsShipDetail;
import cn.aiedge.wms.ship.dto.ShipQuery;
import cn.aiedge.wms.ship.dto.WmsShipDetailPageVO;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.math.BigDecimal;
import java.util.List;

public interface ShipService {
    boolean saveTask(WmsShipTask task);

    /**
     * 按来源单据创建发货任务（待办 #22 拣货完成下推 / #23 ERP 出库单下达下推共用，含幂等与 #20 数量守护）。
     *
     * <p><b>事务：</b>以 {@code REQUIRES_NEW} 独立事务执行 —— 使「可选的 WMS 下游」建单失败不会把
     * 调用方（ERP 下达 / 拣货完成）的事务标记为 rollback-only，从而允许事件监听器捕获并降级。</p>
     *
     * @param task    发货任务头（来源/客户/仓库/合计等；单号缺省时自动生成）
     * @param details 发货明细（应发量口径）
     * @return 新建的发货任务；命中幂等时返回已存在的那张
     */
    WmsShipTask createTaskFromSource(WmsShipTask task, List<WmsShipDetail> details);

    boolean updateTask(WmsShipTask task);
    WmsShipTask getTaskById(Long id);
    Page<WmsShipTask> pageTask(Page<WmsShipTask> page, WmsShipTask query);
    boolean removeTask(Long id);
    boolean saveDetail(WmsShipDetail detail);
    boolean updateDetail(WmsShipDetail detail);
    List<WmsShipDetail> listByShipId(Long shipId);
    // 按单据多条件分页（对齐报损单 page）
    Page<WmsShipTask> queryPage(Page<WmsShipTask> page, ShipQuery query);
    // 按明细分页（JOIN 单头，对齐报损单 page-detail）
    IPage<WmsShipDetailPageVO> pageDetail(IPage<WmsShipDetailPageVO> page, ShipQuery query);
    // 明细整体保存（先删后插，仅待处理状态可操作）
    void saveDetails(Long shipId, List<WmsShipDetail> details);
    void startShip(Long taskId, Long userId, String userName);
    void scanItem(Long detailId, BigDecimal scannedQuantity);
    void confirmShip(Long taskId);
    /** 取消发货任务（待复核/复核中可取消；未确认前库存未变动，无需回滚） */
    void cancelShip(Long taskId, String reason);
}
