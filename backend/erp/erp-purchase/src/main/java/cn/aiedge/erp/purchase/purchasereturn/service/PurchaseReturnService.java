package cn.aiedge.erp.purchase.purchasereturn.service;

import cn.aiedge.erp.purchase.purchasereturn.entity.PurchaseReturn;
import cn.aiedge.erp.purchase.purchasereturn.entity.PurchaseReturnItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

public interface PurchaseReturnService extends IService<PurchaseReturn> {

    PurchaseReturn getByReturnNo(String returnNo);

    Page<PurchaseReturn> pageList(String keyword, Long supplierId, Long orderId, Long warehouseId, Integer status, Integer settleStatus, String dateStart, String dateEnd, int pageNum, int pageSize);

    List<PurchaseReturn> exportList(String keyword, Long supplierId, Long orderId, Long warehouseId, Integer status, Integer settleStatus, String dateStart, String dateEnd);

    List<PurchaseReturn> listBySupplierId(Long supplierId);

    List<PurchaseReturn> listByOrderId(Long orderId);

    String generateReturnNo();

    void batchPrint(List<Long> ids, String template);

    PurchaseReturn createReturn(PurchaseReturn returnOrder, List<PurchaseReturnItem> items);

    PurchaseReturn createFromOrder(Long orderId);

    PurchaseReturn updateReturn(Long returnId, PurchaseReturn returnOrder, List<PurchaseReturnItem> items);

    PurchaseReturn submitForApproval(Long returnId);

    PurchaseReturn approve(Long returnId, Long approverId, String note);

    PurchaseReturn reject(Long returnId, String reason);

    PurchaseReturn complete(Long returnId);

    PurchaseReturn cancel(Long returnId, String reason);

    void calculateTotals(Long returnId);

    List<PurchaseReturnItem> getItems(Long returnId);

    PurchaseReturnItem addItem(Long returnId, PurchaseReturnItem item);

    PurchaseReturnItem updateItem(Long itemId, PurchaseReturnItem item);

    void removeItem(Long itemId);

    /**
     * 批量删除退货单（逐个校验状态：仅草稿可删，并级联软删明细，同一事务）。
     * Controller 原先直接 removeBatchByIds，已审批/已完成单据也能被删且明细不级联。
     *
     * @return 是否有单据被删除（空集合返回 false，与 MyBatis-Plus 原行为一致）
     */
    boolean deleteReturns(java.util.List<Long> ids);

    void updateStock(Long returnId);
}
