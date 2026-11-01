package cn.aiedge.erp.stock.service;

import cn.aiedge.erp.stock.dto.StockTransferCreateDTO;
import cn.aiedge.erp.stock.dto.StockTransferItemVO;
import cn.aiedge.erp.stock.dto.StockTransferQuery;
import cn.aiedge.erp.stock.entity.StockTransfer;
import cn.aiedge.erp.stock.entity.StockTransferItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;
import java.util.Set;

public interface StockTransferService extends IService<StockTransfer> {

    StockTransfer getByTransferNo(String transferNo);

    Page<StockTransfer> pageList(StockTransferQuery query, Set<String> allowedWarehouseIds);

    Page<StockTransferItemVO> pageDetail(StockTransferQuery query, Set<String> allowedWarehouseIds);

    StockTransfer getDetail(Long id);

    /**
     * 按 ID 读取详情，并校验调拨仓库数据权限。
     *
     * @param allowedWarehouseIds 授权仓库 id 集合；{@code null} 表示该维度未配置 ⇒ 不限制
     */
    StockTransfer getDetail(Long id, Set<String> allowedWarehouseIds);

    Page<StockTransfer> pageList(String keyword, Long fromWarehouseId, Long toWarehouseId, Integer status, int pageNum, int pageSize);

    List<StockTransfer> exportList(StockTransferQuery query, Set<String> allowedWarehouseIds);

    List<StockTransfer> listByFromWarehouseId(Long warehouseId);

    List<StockTransfer> listByToWarehouseId(Long warehouseId);

    String generateTransferNo();

    StockTransfer createTransfer(StockTransferCreateDTO dto);

    StockTransfer updateTransfer(Long transferId, StockTransferCreateDTO dto);

    StockTransfer submitForApproval(Long transferId);

    StockTransfer approve(Long transferId, Long approverId, String note);

    StockTransfer reject(Long transferId, String reason);

    StockTransfer execute(Long transferId);

    StockTransfer cancel(Long transferId, String reason);

    List<StockTransferItem> getItems(Long transferId);

    /**
     * 按单据 ID 读取明细，并校验调拨仓库数据权限。
     *
     * @param allowedWarehouseIds 授权仓库 id 集合；{@code null} 表示该维度未配置 ⇒ 不限制
     */
    List<StockTransferItem> getItems(Long transferId, Set<String> allowedWarehouseIds);

    /**
     * 调拨单是否落在授权仓库范围内（调出仓、调入仓任一端命中即可）。
     *
     * @param allowedWarehouseIds 授权仓库 id 集合；{@code null} 表示该维度未配置 ⇒ 不限制
     */
    boolean isTransferInScope(StockTransfer transfer, Set<String> allowedWarehouseIds);

    StockTransferItem addItem(Long transferId, StockTransferItem item);

    StockTransferItem updateItem(Long itemId, StockTransferItem item);

    void removeItem(Long itemId);

    void calculateTotals(Long transferId);
}
