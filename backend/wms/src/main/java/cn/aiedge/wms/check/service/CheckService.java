package cn.aiedge.wms.check.service;

import cn.aiedge.wms.entity.WmsCheckTask;
import cn.aiedge.wms.entity.WmsCheckResult;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.math.BigDecimal;
import java.util.List;

public interface CheckService {
    boolean saveTask(WmsCheckTask task);
    boolean updateTask(WmsCheckTask task);
    WmsCheckTask getTaskById(Long id);
    Page<WmsCheckTask> pageTask(Page<WmsCheckTask> page, WmsCheckTask query);
    boolean removeTask(Long id);
    boolean saveResult(WmsCheckResult result);
    boolean updateResult(WmsCheckResult result);
    List<WmsCheckResult> listByTaskId(Long taskId);
    /**
     * PDA 扫码盘点：按商品条码（及可选库位）定位盘点行，写入实盘数量并计算差异。
     *
     * <p>优先复用任务内已有的盘点行（PC 下发的盘点清单），否则按仓库库存记录定位商品，
     * 以命中库存行的账面量作为基准。找不到任何库存/清单行时拒绝，避免凭空调出盘盈。</p>
     *
     * @param actualQuantity 实盘数量（null 按 0 处理）
     * @param locationCode   扫描到的库位编码，可为空（为空时在整仓范围内定位）
     */
    WmsCheckResult recordScan(Long taskId, String barcode, BigDecimal actualQuantity, String locationCode);
    // 明细整体保存（先删后插，仅待处理状态可操作）
    void saveDetails(Long taskId, List<WmsCheckResult> details);
    void startCheck(Long taskId, Long userId, String userName);
    void submitResult(Long taskId, Long userId, String userName);
    void approveCheck(Long taskId, Long userId);
}
