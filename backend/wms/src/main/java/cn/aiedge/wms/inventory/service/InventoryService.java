package cn.aiedge.wms.inventory.service;

import cn.aiedge.wms.entity.WmsInventory;
import cn.aiedge.wms.entity.WmsInventoryLog;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.math.BigDecimal;
import java.util.List;

public interface InventoryService {
    WmsInventory getByUniqueKey(Long productId, Long warehouseId, Long locationId, String batchNo);
    Page<WmsInventory> pageInventory(Page<WmsInventory> page, WmsInventory query);
    List<WmsInventoryLog> listLogByProductId(Long productId);
    Page<WmsInventoryLog> pageLog(Page<WmsInventoryLog> page, WmsInventoryLog query);
    // 核心操作
    /**
     * 入库过账（WMS 库存唯一写入口，同事务镜像到 ERP 轨 erp_stock）。
     *
     * @param unitPrice 本次入库的**核定成本单价**，null 表示调用方没有可靠成本
     *                  （此时数量照增、两轨的成本单价保持不动，绝不按 0 参与加权）。
     *                  采购入库必须带 —— 否则移动加权平均拿不到输入（审计 A2）。
     */
    void increase(Long productId, Long warehouseId, Long locationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, String sourceNo, Long operatorId, String operatorName, BigDecimal unitPrice);
    void decrease(Long productId, Long warehouseId, Long locationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, String sourceNo, Long operatorId, String operatorName);
    void freeze(Long productId, Long warehouseId, Long locationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, Long operatorId, String operatorName);
    void unfreeze(Long productId, Long warehouseId, Long locationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, Long operatorId, String operatorName);
    void move(Long productId, Long warehouseId, Long fromLocationId, Long toLocationId, String batchNo, BigDecimal quantity, String traceId, String sourceType, Long sourceId, Long operatorId, String operatorName);

    /** 查询商品在指定仓库下的可用库存批次行（有批次、可用量>0），供借出/出库按批次拣选 */
    List<WmsInventory> listAvailableBatch(Long productId, Long warehouseId);
}
