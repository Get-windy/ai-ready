package cn.aiedge.wms.inventory.service.impl;

import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.service.ProductService;
import cn.aiedge.erp.stock.service.StockService;
import cn.aiedge.erp.stock.service.StockService.StockChangeContext;
import cn.aiedge.wms.entity.WmsInventory;
import cn.aiedge.wms.entity.WmsInventoryLog;
import cn.aiedge.wms.enums.InventoryChangeType;
import cn.aiedge.wms.enums.InventoryDirection;
import cn.aiedge.wms.exception.WmsBusinessException;
import cn.aiedge.wms.inventory.mapper.WmsInventoryMapper;
import cn.aiedge.wms.inventory.mapper.WmsInventoryLogMapper;
import cn.aiedge.wms.inventory.service.InventoryService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * WMS 库存服务（库位级明细账 wms_inventory + wms_inventory_log）。
 *
 * <p><b>双库存轨镜像决策</b>：系统存在两套库存账——本轨（WMS 域，库位级明细）与
 * erp_stock（ERP 域，仓库级汇总，由 erp-stock 模块维护）。为消除两账漂移，
 * increase/decrease 在本轨更新成功后，于同一事务内将增量按 (productId, warehouseId)
 * 镜像到 erp_stock（库位/批次维度在 ERP 轨丢弃）。</p>
 *
 * <ul>
 *   <li>increase 镜像失败（返回 false）时抛异常回滚，保持两轨一致，不允许只成功一轨；</li>
 *   <li>decrease 镜像返回 false 时<b>不阻断</b>本轨作业：历史漂移已导致 erp_stock 存量
 *       可能小于 WMS 轨，若强制回滚会让历史数据问题卡死仓库现场作业；此处仅记 error
 *       日志（含 productId/warehouseId/应扣量）作为后续对账线索，事务继续提交。</li>
 * </ul>
 *
 * <p>freeze/unfreeze/move 不改变仓库级总量（冻结是可用量内部转移、移库仅库位间转移），
 * 故不镜像。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryServiceImpl implements InventoryService {

    private final WmsInventoryMapper inventoryMapper;
    private final WmsInventoryLogMapper inventoryLogMapper;
    private final StockService stockService;
    private final ProductService productService;

    @Override
    public WmsInventory getByUniqueKey(Long productId, Long warehouseId, Long locationId, String batchNo) {
        LambdaQueryWrapper<WmsInventory> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsInventory::getProductId, productId);
        wrapper.eq(WmsInventory::getWarehouseId, warehouseId);
        // null 视为仓库级库存（无库位/无批次），显式匹配 IS NULL，避免 "= null" 永不命中导致重复插行
        wrapper.isNull(locationId == null, WmsInventory::getLocationId);
        wrapper.eq(locationId != null, WmsInventory::getLocationId, locationId);
        wrapper.isNull(batchNo == null, WmsInventory::getBatchNo);
        wrapper.eq(batchNo != null, WmsInventory::getBatchNo, batchNo);
        return inventoryMapper.selectOne(wrapper);
    }

    @Override
    public Page<WmsInventory> pageInventory(Page<WmsInventory> page, WmsInventory query) {
        LambdaQueryWrapper<WmsInventory> wrapper = buildInventoryQueryWrapper(query);
        wrapper.orderByDesc(WmsInventory::getId);
        return inventoryMapper.selectPage(page, wrapper);
    }

    @Override
    public List<WmsInventoryLog> listLogByProductId(Long productId) {
        LambdaQueryWrapper<WmsInventoryLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsInventoryLog::getProductId, productId);
        wrapper.orderByDesc(WmsInventoryLog::getId);
        return inventoryLogMapper.selectList(wrapper);
    }

    @Override
    public Page<WmsInventoryLog> pageLog(Page<WmsInventoryLog> page, WmsInventoryLog query) {
        LambdaQueryWrapper<WmsInventoryLog> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            if (query.getId() != null) {
                wrapper.eq(WmsInventoryLog::getId, query.getId());
            }
            if (query.getTraceId() != null) {
                wrapper.eq(WmsInventoryLog::getTraceId, query.getTraceId());
            }
            if (query.getProductId() != null) {
                wrapper.eq(WmsInventoryLog::getProductId, query.getProductId());
            }
            if (query.getWarehouseId() != null) {
                wrapper.eq(WmsInventoryLog::getWarehouseId, query.getWarehouseId());
            }
            if (query.getLocationId() != null) {
                wrapper.eq(WmsInventoryLog::getLocationId, query.getLocationId());
            }
            if (query.getBatchNo() != null) {
                wrapper.eq(WmsInventoryLog::getBatchNo, query.getBatchNo());
            }
            if (query.getChangeType() != null) {
                wrapper.eq(WmsInventoryLog::getChangeType, query.getChangeType());
            }
            if (query.getSourceType() != null) {
                wrapper.eq(WmsInventoryLog::getSourceType, query.getSourceType());
            }
            if (query.getSourceId() != null) {
                wrapper.eq(WmsInventoryLog::getSourceId, query.getSourceId());
            }
        }
        wrapper.orderByDesc(WmsInventoryLog::getId);
        return inventoryLogMapper.selectPage(page, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void increase(Long productId, Long warehouseId, Long locationId, String batchNo,
                         BigDecimal quantity, String traceId, String sourceType,
                         Long sourceId, String sourceNo, Long operatorId, String operatorName,
                         BigDecimal unitPrice) {
        log.info("库存增加: productId={}, warehouseId={}, quantity={}, costPrice={}, traceId={}",
                productId, warehouseId, quantity, unitPrice, traceId);

        WmsInventory inventory = selectForUpdate(productId, warehouseId, locationId, batchNo);

        BigDecimal beforeQty;
        BigDecimal beforeAvailable;

        if (inventory == null) {
            inventory = new WmsInventory();
            inventory.setProductId(productId);
            fillProductSnapshot(inventory, productId);
            inventory.setWarehouseId(warehouseId);
            inventory.setLocationId(locationId);
            inventory.setBatchNo(batchNo);
            inventory.setQuantity(quantity);
            inventory.setAvailableQuantity(quantity);
            inventory.setFrozenQuantity(BigDecimal.ZERO);
            // 首笔入库：unit_cost 直接取本次成本（调用方没给成本时留 null，不用 0 冒充）
            inventory.setUnitCost(unitPrice);
            beforeQty = BigDecimal.ZERO;
            beforeAvailable = BigDecimal.ZERO;
            inventoryMapper.insert(inventory);
            log.debug("新增库存记录: productId={}, locationId={}", productId, locationId);
        } else {
            beforeQty = inventory.getQuantity();
            beforeAvailable = inventory.getAvailableQuantity();
            inventory.setQuantity(inventory.getQuantity().add(quantity));
            inventory.setAvailableQuantity(inventory.getAvailableQuantity().add(quantity));
            // 移动加权平均成本：新单价 = (旧数量×旧单价 + 本次数量×本次单价) ÷ 新数量。
            // 只有在**本次带了成本**且旧数量 > 0 时才重算；否则保持原单价 —— 用 0 参与加权
            // 会把已经算对的平均成本稀释成错数（审计 A2）。
            inventory.setUnitCost(weightedAverageCost(
                    beforeQty, inventory.getUnitCost(), quantity, unitPrice));
            int affected = inventoryMapper.updateById(inventory);
            if (affected == 0) {
                throw new WmsBusinessException("库存更新失败，数据已被修改");
            }
        }

        recordLog(traceId, productId, warehouseId, locationId, batchNo,
                InventoryChangeType.INBOUND, InventoryDirection.IN, quantity,
                beforeQty, inventory.getQuantity(),
                beforeAvailable, inventory.getAvailableQuantity(),
                sourceType, sourceId, sourceNo, operatorId, operatorName);

        // 镜像增量到 ERP 轨仓库级汇总账 erp_stock（同事务；库位/批次维度丢弃）。
        // 成本单价一并镜像 —— 否则 ERP 轨的 unit_price 永远进不了采购价（审计 A2）。
        // 来源上下文也一并带过去：WMS 轨写 wms_inventory_log、ERP 轨写 erp_stock_log，
        // 两边带同一份 source/trace，才能按同一张单据把两轨流水对起来。
        // 返回 false 视为两轨不一致，抛异常回滚，不允许只成功一轨。
        if (!stockService.increaseStock(productId, warehouseId, quantity, unitPrice,
                new StockChangeContext(sourceType, sourceId, null, sourceNo, traceId, operatorId, operatorName))) {
            throw new WmsBusinessException(
                    String.format("ERP轨库存镜像失败(increaseStock返回false): productId=%d, warehouseId=%d, quantity=%s",
                            productId, warehouseId, quantity));
        }
    }

    /**
     * 移动加权平均成本：新单价 = (旧数量×旧单价 + 本次数量×本次单价) ÷ (旧数量+本次数量)。
     *
     * <p>三种保持原值的情形（都返回旧单价，不做"按 0 加权"）：
     * ① 本次没有成本（unitPrice == null）② 旧数量为 0（首笔直接取本次价）
     * ③ 旧单价缺失（历史行为 null，无法作为加权基数）。</p>
     */
    static BigDecimal weightedAverageCost(BigDecimal oldQty, BigDecimal oldPrice,
                                          BigDecimal inQty, BigDecimal inPrice) {
        if (inPrice == null) {
            return oldPrice;
        }
        if (oldPrice == null || oldQty == null || oldQty.signum() <= 0) {
            return inPrice;
        }
        BigDecimal newQty = oldQty.add(inQty);
        if (newQty.signum() <= 0) {
            return inPrice;
        }
        return oldQty.multiply(oldPrice).add(inQty.multiply(inPrice))
                .divide(newQty, 4, java.math.RoundingMode.HALF_UP);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void decrease(Long productId, Long warehouseId, Long locationId, String batchNo,
                         BigDecimal quantity, String traceId, String sourceType,
                         Long sourceId, String sourceNo, Long operatorId, String operatorName) {
        log.info("库存扣减: productId={}, warehouseId={}, quantity={}, traceId={}",
                productId, warehouseId, quantity, traceId);

        WmsInventory inventory = selectForUpdate(productId, warehouseId, locationId, batchNo);
        if (inventory == null) {
            throw new WmsBusinessException("库存记录不存在，无法扣减");
        }
        if (inventory.getAvailableQuantity().compareTo(quantity) < 0) {
            throw WmsBusinessException.insufficientStock(
                    inventory.getProductCode(), inventory.getLocationCode());
        }

        BigDecimal beforeQty = inventory.getQuantity();
        BigDecimal beforeAvailable = inventory.getAvailableQuantity();

        inventory.setQuantity(inventory.getQuantity().subtract(quantity));
        inventory.setAvailableQuantity(inventory.getAvailableQuantity().subtract(quantity));

        int affected = inventoryMapper.updateById(inventory);
        if (affected == 0) {
            throw new WmsBusinessException("库存扣减失败，数据已被修改");
        }

        recordLog(traceId, productId, warehouseId, locationId, batchNo,
                InventoryChangeType.OUTBOUND, InventoryDirection.OUT, quantity,
                beforeQty, inventory.getQuantity(),
                beforeAvailable, inventory.getAvailableQuantity(),
                sourceType, sourceId, sourceNo, operatorId, operatorName);

        // 镜像扣减到 ERP 轨仓库级汇总账 erp_stock（同事务；库位/批次维度丢弃）。
        // 以 erp_stock 为准（用户 2026-09-20 决策）：镜像失败必须回滚，否则两轨永久单向漂移。
        // 此前此处只记 error、不回滚（理由"避免历史漂移卡死仓库现场作业"），是双轨漂移的主要来源；
        // 历史差异已由迁移 V11.437.0 按 erp_stock 校准，此后若再失败说明 ERP 轨确实不足，
        // 应让本次作业失败并暴露出来，而不是悄悄放过继续累积差异。
        if (!stockService.decreaseStock(productId, warehouseId, quantity,
                new StockChangeContext(sourceType, sourceId, null, sourceNo, traceId, operatorId, operatorName))) {
            log.error("ERP轨库存镜像扣减失败(erp_stock 可用量不足，两轨不一致需对账): productId={}, warehouseId={}, 应扣量={}, traceId={}",
                    productId, warehouseId, quantity, traceId);
            throw new WmsBusinessException(String.format(
                    "ERP轨库存镜像扣减失败(erp_stock 可用量不足，两轨不一致需对账): productId=%d, warehouseId=%d, quantity=%s",
                    productId, warehouseId, quantity));
        }
    }

    /**
     * 出库物理扣减（发货确认用）：不镜像 erp_stock + 目标行逐级退化。见 {@link InventoryService} 接口注释。
     *
     * <p>与 {@link #decrease} 的差异只有两点：① 不发 erp_stock 镜像（erp 由出库过账事件唯一裁决）；
     * ② 目标行按「精确(库位+批次) → 仅库位 → 仓库级暂存桶」退化，避免期初只有仓库级行时发货直接失败。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void decreaseOutboundForShip(Long productId, Long warehouseId, Long locationId, String batchNo,
                                        BigDecimal quantity, String traceId, String sourceType,
                                        Long sourceId, String sourceNo, Long operatorId, String operatorName) {
        if (productId == null || warehouseId == null || quantity == null || quantity.signum() <= 0) {
            throw new WmsBusinessException("出库扣减参数非法：productId/warehouseId 必填、数量必须 > 0");
        }

        // 逐级退化解析目标行
        WmsInventory inventory = selectForUpdate(productId, warehouseId, locationId, batchNo);
        String fallbackNote = null;
        if (inventory == null && batchNo != null) {
            inventory = selectForUpdate(productId, warehouseId, locationId, null);
            if (inventory != null) {
                fallbackNote = "批次行不存在，改按库位行发出";
            }
        }
        if (inventory == null) {
            inventory = selectForUpdate(productId, warehouseId, null, null);
            if (inventory != null) {
                fallbackNote = "库位/批次行不存在，从仓库级暂存桶发出（未分配库存）";
            }
        }
        if (inventory == null) {
            throw new WmsBusinessException("库存记录不存在，无法扣减");
        }
        if (inventory.getAvailableQuantity().compareTo(quantity) < 0) {
            throw WmsBusinessException.insufficientStock(
                    inventory.getProductCode(), inventory.getLocationCode());
        }
        if (fallbackNote != null) {
            // 不静默：库位行积累起来后，要能区分"精确库位扣的"与"从暂存桶发的"
            log.warn("[出库回落] {}：productId={}, warehouseId={}, 请求locationId={}, 请求batchNo={}, 命中行 locationId={}, batchNo={}, 单据={}",
                    fallbackNote, productId, warehouseId, locationId, batchNo,
                    inventory.getLocationId(), inventory.getBatchNo(), sourceNo);
        }

        BigDecimal beforeQty = inventory.getQuantity();
        BigDecimal beforeAvailable = inventory.getAvailableQuantity();
        inventory.setQuantity(inventory.getQuantity().subtract(quantity));
        inventory.setAvailableQuantity(inventory.getAvailableQuantity().subtract(quantity));
        if (inventoryMapper.updateById(inventory) == 0) {
            throw new WmsBusinessException("库存扣减失败，数据已被修改");
        }

        recordLog(traceId, productId, warehouseId, inventory.getLocationId(), inventory.getBatchNo(),
                InventoryChangeType.OUTBOUND, InventoryDirection.OUT, quantity,
                beforeQty, inventory.getQuantity(),
                beforeAvailable, inventory.getAvailableQuantity(),
                sourceType, sourceId, sourceNo, operatorId, operatorName);

        // 刻意**不**镜像 erp_stock：erp 的减量唯一由出库过账事件（postOutbound → DECREASE）裁决，
        // 否则同一笔出库两处各扣一次。见 docs/库存扣减点裁决书-20261004.md §四-裁决3。
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void freeze(Long productId, Long warehouseId, Long locationId, String batchNo,
                       BigDecimal quantity, String traceId, String sourceType,
                       Long sourceId, Long operatorId, String operatorName) {
        log.info("库存冻结: productId={}, warehouseId={}, quantity={}, traceId={}",
                productId, warehouseId, quantity, traceId);

        WmsInventory inventory = selectForUpdate(productId, warehouseId, locationId, batchNo);
        if (inventory == null) {
            throw new WmsBusinessException("库存记录不存在，无法冻结");
        }
        if (inventory.getAvailableQuantity().compareTo(quantity) < 0) {
            throw WmsBusinessException.insufficientStock(
                    inventory.getProductCode(), inventory.getLocationCode());
        }

        BigDecimal beforeAvailable = inventory.getAvailableQuantity();
        BigDecimal beforeFrozen = inventory.getFrozenQuantity();

        inventory.setAvailableQuantity(inventory.getAvailableQuantity().subtract(quantity));
        inventory.setFrozenQuantity(inventory.getFrozenQuantity().add(quantity));

        int affected = inventoryMapper.updateById(inventory);
        if (affected == 0) {
            throw new WmsBusinessException("库存冻结失败，数据已被修改");
        }

        BigDecimal afterAvailable = inventory.getAvailableQuantity();
        BigDecimal afterFrozen = inventory.getFrozenQuantity();

        WmsInventoryLog log = new WmsInventoryLog();
        log.setTraceId(traceId);
        log.setProductId(productId);
        log.setWarehouseId(warehouseId);
        log.setLocationId(locationId);
        log.setBatchNo(batchNo);
        log.setChangeType(InventoryChangeType.FREEZE);
        log.setDirection(InventoryDirection.OUT);
        log.setQuantity(quantity);
        log.setBeforeQuantity(beforeAvailable);
        log.setAfterQuantity(afterAvailable);
        log.setSourceType(sourceType);
        log.setSourceId(sourceId);
        log.setOperatorId(operatorId);
        log.setOperatorName(operatorName);
        inventoryLogMapper.insert(log);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unfreeze(Long productId, Long warehouseId, Long locationId, String batchNo,
                         BigDecimal quantity, String traceId, String sourceType,
                         Long sourceId, Long operatorId, String operatorName) {
        log.info("库存解冻: productId={}, warehouseId={}, quantity={}, traceId={}",
                productId, warehouseId, quantity, traceId);

        WmsInventory inventory = selectForUpdate(productId, warehouseId, locationId, batchNo);
        if (inventory == null) {
            throw new WmsBusinessException("库存记录不存在，无法解冻");
        }
        if (inventory.getFrozenQuantity().compareTo(quantity) < 0) {
            throw new WmsBusinessException(
                    String.format("冻结库存不足: 当前冻结量=%s, 需解冻=%s",
                            inventory.getFrozenQuantity(), quantity));
        }

        BigDecimal beforeAvailable = inventory.getAvailableQuantity();
        BigDecimal beforeFrozen = inventory.getFrozenQuantity();

        inventory.setAvailableQuantity(inventory.getAvailableQuantity().add(quantity));
        inventory.setFrozenQuantity(inventory.getFrozenQuantity().subtract(quantity));

        int affected = inventoryMapper.updateById(inventory);
        if (affected == 0) {
            throw new WmsBusinessException("库存解冻失败，数据已被修改");
        }

        BigDecimal afterAvailable = inventory.getAvailableQuantity();
        BigDecimal afterFrozen = inventory.getFrozenQuantity();

        WmsInventoryLog log = new WmsInventoryLog();
        log.setTraceId(traceId);
        log.setProductId(productId);
        log.setWarehouseId(warehouseId);
        log.setLocationId(locationId);
        log.setBatchNo(batchNo);
        log.setChangeType(InventoryChangeType.UNFREEZE);
        log.setDirection(InventoryDirection.IN);
        log.setQuantity(quantity);
        log.setBeforeQuantity(beforeAvailable);
        log.setAfterQuantity(afterAvailable);
        log.setSourceType(sourceType);
        log.setSourceId(sourceId);
        log.setOperatorId(operatorId);
        log.setOperatorName(operatorName);
        inventoryLogMapper.insert(log);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void move(Long productId, Long warehouseId, Long fromLocationId, Long toLocationId,
                     String batchNo, BigDecimal quantity, String traceId, String sourceType,
                     Long sourceId, Long operatorId, String operatorName) {
        log.info("库存移库: productId={}, warehouseId={}, from={}, to={}, quantity={}, traceId={}",
                productId, warehouseId, fromLocationId, toLocationId, quantity, traceId);

        // 源库位扣减
        WmsInventory fromInventory = selectForUpdate(productId, warehouseId, fromLocationId, batchNo);
        if (fromInventory == null) {
            throw new WmsBusinessException("源库位库存记录不存在");
        }
        if (fromInventory.getAvailableQuantity().compareTo(quantity) < 0) {
            throw WmsBusinessException.insufficientStock(
                    fromInventory.getProductCode(), fromInventory.getLocationCode());
        }

        BigDecimal fromBeforeQty = fromInventory.getQuantity();
        BigDecimal fromBeforeAvailable = fromInventory.getAvailableQuantity();

        fromInventory.setQuantity(fromInventory.getQuantity().subtract(quantity));
        fromInventory.setAvailableQuantity(fromInventory.getAvailableQuantity().subtract(quantity));

        int affected = inventoryMapper.updateById(fromInventory);
        if (affected == 0) {
            throw new WmsBusinessException("源库位库存扣减失败，数据已被修改");
        }

        // 目标库位增加
        WmsInventory toInventory = selectForUpdate(productId, warehouseId, toLocationId, batchNo);
        BigDecimal toBeforeQty;
        BigDecimal toBeforeAvailable;

        if (toInventory == null) {
            toInventory = new WmsInventory();
            toInventory.setProductId(productId);
            toInventory.setWarehouseId(warehouseId);
            toInventory.setLocationId(toLocationId);
            toInventory.setBatchNo(batchNo);
            toInventory.setQuantity(quantity);
            toInventory.setAvailableQuantity(quantity);
            toInventory.setFrozenQuantity(BigDecimal.ZERO);
            toBeforeQty = BigDecimal.ZERO;
            toBeforeAvailable = BigDecimal.ZERO;
            // 复制源库位的商品信息
            toInventory.setProductCode(fromInventory.getProductCode());
            toInventory.setProductName(fromInventory.getProductName());
            toInventory.setProductSpec(fromInventory.getProductSpec());
            toInventory.setProductUnit(fromInventory.getProductUnit());
            inventoryMapper.insert(toInventory);
        } else {
            toBeforeQty = toInventory.getQuantity();
            toBeforeAvailable = toInventory.getAvailableQuantity();
            toInventory.setQuantity(toInventory.getQuantity().add(quantity));
            toInventory.setAvailableQuantity(toInventory.getAvailableQuantity().add(quantity));
            affected = inventoryMapper.updateById(toInventory);
            if (affected == 0) {
                throw new WmsBusinessException("目标库位库存更新失败，数据已被修改");
            }
        }

        // 记录日志 - 源库位出库
        recordLog(traceId, productId, warehouseId, fromLocationId, batchNo,
                InventoryChangeType.MOVE, InventoryDirection.OUT, quantity,
                fromBeforeQty, fromInventory.getQuantity(),
                fromBeforeAvailable, fromInventory.getAvailableQuantity(),
                sourceType, sourceId, null, operatorId, operatorName);

        // 记录日志 - 目标库位入库
        recordLog(traceId, productId, warehouseId, toLocationId, batchNo,
                InventoryChangeType.MOVE, InventoryDirection.IN, quantity,
                toBeforeQty, toInventory.getQuantity(),
                toBeforeAvailable, toInventory.getAvailableQuantity(),
                sourceType, sourceId, null, operatorId, operatorName);
    }

    // ==================== 私有方法 ====================

    /**
     * 悲观锁查询库存记录 (SELECT ... FOR UPDATE)
     */
    private WmsInventory selectForUpdate(Long productId, Long warehouseId, Long locationId, String batchNo) {
        LambdaQueryWrapper<WmsInventory> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsInventory::getProductId, productId);
        wrapper.eq(WmsInventory::getWarehouseId, warehouseId);
        // null 视为仓库级库存（无库位/无批次），显式匹配 IS NULL，避免 "= null" 永不命中导致重复插行
        wrapper.isNull(locationId == null, WmsInventory::getLocationId);
        wrapper.eq(locationId != null, WmsInventory::getLocationId, locationId);
        wrapper.isNull(batchNo == null, WmsInventory::getBatchNo);
        wrapper.eq(batchNo != null, WmsInventory::getBatchNo, batchNo);
        wrapper.last("FOR UPDATE");
        return inventoryMapper.selectOne(wrapper);
    }

    @Override
    public List<WmsInventory> listAvailableBatch(Long productId, Long warehouseId) {
        LambdaQueryWrapper<WmsInventory> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsInventory::getProductId, productId)
                .eq(WmsInventory::getWarehouseId, warehouseId)
                .isNotNull(WmsInventory::getBatchNo)
                .gt(WmsInventory::getAvailableQuantity, BigDecimal.ZERO)
                // FEFO 先进先出：近效期批次优先出库（validityDate 早者在前，NULL 在 PG ASC 排序时排最后）
                .orderByAsc(WmsInventory::getValidityDate)
                .orderByAsc(WmsInventory::getBatchNo);
        return inventoryMapper.selectList(wrapper);
    }

    /**
     * 库存建行时从商品主数据补冗余快照字段（productCode/productName/spec/unit）。
     * 收货/上架/移库等经 increase 建行时，若无商品信息，库存列表商品字段会为空。
     */
    private void fillProductSnapshot(WmsInventory inv, Long productId) {
        if (productId == null) return;
        try {
            Product p = productService.getById(productId);
            if (p != null) {
                inv.setProductCode(p.getProductCode());
                inv.setProductName(p.getProductName());
                inv.setProductSpec(p.getSpec());
                inv.setProductUnit(p.getUnit());
            }
        } catch (Exception e) {
            log.warn("库存建行补商品快照失败: productId={}", productId, e);
        }
    }

    /**
     * 构建库存分页查询条件
     */
    private LambdaQueryWrapper<WmsInventory> buildInventoryQueryWrapper(WmsInventory query) {
        LambdaQueryWrapper<WmsInventory> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            if (query.getId() != null) {
                wrapper.eq(WmsInventory::getId, query.getId());
            }
            if (query.getProductId() != null) {
                wrapper.eq(WmsInventory::getProductId, query.getProductId());
            }
            if (query.getProductCode() != null) {
                wrapper.like(WmsInventory::getProductCode, query.getProductCode());
            }
            if (query.getProductName() != null) {
                wrapper.like(WmsInventory::getProductName, query.getProductName());
            }
            if (query.getWarehouseId() != null) {
                wrapper.eq(WmsInventory::getWarehouseId, query.getWarehouseId());
            }
            if (query.getWarehouseName() != null) {
                wrapper.like(WmsInventory::getWarehouseName, query.getWarehouseName());
            }
            if (query.getLocationId() != null) {
                wrapper.eq(WmsInventory::getLocationId, query.getLocationId());
            }
            if (query.getLocationCode() != null) {
                wrapper.like(WmsInventory::getLocationCode, query.getLocationCode());
            }
            if (query.getBatchNo() != null) {
                wrapper.eq(WmsInventory::getBatchNo, query.getBatchNo());
            }
            if (query.getSupplierId() != null) {
                wrapper.eq(WmsInventory::getSupplierId, query.getSupplierId());
            }
        }
        return wrapper;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean rebalanceWarehouseLevelRow(Long productId, Long warehouseId,
                                             String traceId, String sourceType, Long sourceId, String sourceNo,
                                             Long operatorId, String operatorName) {
        if (productId == null || warehouseId == null) {
            return false;
        }
        Stock erp = stockService.getStockDetail(productId, warehouseId);
        if (erp == null) {
            log.error("库位账派生失败：ERP 账没有该「商品×仓库」的行，无法派生仓库级库位账。"
                            + "productId={}, warehouseId={}, 单据={}", productId, warehouseId, sourceNo);
            return false;
        }

        // 明细行 = 带库位或带批次的行；仓库级行（两者都为 null）是本次要重算的目标
        List<WmsInventory> details = inventoryMapper.selectList(new LambdaQueryWrapper<WmsInventory>()
                .eq(WmsInventory::getProductId, productId)
                .eq(WmsInventory::getWarehouseId, warehouseId)
                .and(w -> w.isNotNull(WmsInventory::getLocationId).or().isNotNull(WmsInventory::getBatchNo)));
        BigDecimal detailQty = BigDecimal.ZERO, detailAvail = BigDecimal.ZERO, detailFrozen = BigDecimal.ZERO;
        for (WmsInventory x : details) {
            detailQty = detailQty.add(nz(x.getQuantity()));
            detailAvail = detailAvail.add(nz(x.getAvailableQuantity()));
            detailFrozen = detailFrozen.add(nz(x.getFrozenQuantity()));
        }

        BigDecimal erpQty = nz(erp.getQuantity());
        BigDecimal erpAvail = nz(erp.getAvailableQuantity());
        BigDecimal erpFrozen = nz(erp.getFrozenQuantity());
        BigDecimal targetQty = erpQty.subtract(detailQty);
        BigDecimal targetAvail = erpAvail.subtract(detailAvail);
        BigDecimal targetFrozen = erpFrozen.subtract(detailFrozen);
        if (targetQty.signum() < 0 || targetAvail.signum() < 0) {
            log.error("库位账派生失败：明细行合计已超过 ERP 账，不写负行（库位账待校准）。"
                            + "productId={}, warehouseId={}, 单据={}, detailQty={} vs erpQty={}, detailAvail={} vs erpAvail={}",
                    productId, warehouseId, sourceNo, detailQty, erpQty, detailAvail, erpAvail);
            return false;
        }

        WmsInventory row = getByUniqueKey(productId, warehouseId, null, null);
        if (row == null) {
            row = new WmsInventory();
            row.setProductId(productId);
            fillProductSnapshot(row, productId);
            row.setWarehouseId(warehouseId);
            row.setLocationId(null);
            row.setBatchNo(null);
            row.setQuantity(targetQty);
            row.setAvailableQuantity(targetAvail);
            row.setFrozenQuantity(targetFrozen);
            row.setUnitCost(erp.getUnitPrice());
            inventoryMapper.insert(row);
            if (targetQty.signum() != 0) {
                recordLog(traceId, productId, warehouseId, null, null,
                        targetQty.signum() > 0 ? InventoryChangeType.INBOUND : InventoryChangeType.OUTBOUND,
                        targetQty.signum() > 0 ? InventoryDirection.IN : InventoryDirection.OUT,
                        targetQty.abs(), BigDecimal.ZERO, targetQty, BigDecimal.ZERO, targetAvail,
                        sourceType, sourceId, sourceNo, operatorId, operatorName);
            }
            log.info("库位账派生建档: productId={}, warehouseId={}, qty={}, avail={}",
                    productId, warehouseId, targetQty, targetAvail);
            return true;
        }

        BigDecimal beforeQty = nz(row.getQuantity());
        BigDecimal beforeAvail = nz(row.getAvailableQuantity());
        if (beforeQty.compareTo(targetQty) == 0 && beforeAvail.compareTo(targetAvail) == 0) {
            // 已经一致 ⇒ 不写多余流水（每次 ERP 变动都会调到这里，靠这条把日志量压住）
            return true;
        }
        row.setQuantity(targetQty);
        row.setAvailableQuantity(targetAvail);
        row.setFrozenQuantity(targetFrozen);
        if (erp.getUnitPrice() != null) {
            row.setUnitCost(erp.getUnitPrice());
        }
        if (inventoryMapper.updateById(row) == 0) {
            log.error("库位账派生失败：更新未命中（并发改动？）productId={}, warehouseId={}, 单据={}",
                    productId, warehouseId, sourceNo);
            return false;
        }
        BigDecimal delta = targetQty.subtract(beforeQty);
        recordLog(traceId, productId, warehouseId, null, null,
                delta.signum() >= 0 ? InventoryChangeType.INBOUND : InventoryChangeType.OUTBOUND,
                delta.signum() >= 0 ? InventoryDirection.IN : InventoryDirection.OUT,
                delta.abs(), beforeQty, targetQty, beforeAvail, targetAvail,
                sourceType, sourceId, sourceNo, operatorId, operatorName);
        return true;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /**
     * 记录库存异动日志
     */
    private void recordLog(String traceId, Long productId, Long warehouseId, Long locationId,
                           String batchNo, Integer changeType, Integer direction,
                           BigDecimal quantity, BigDecimal beforeQty, BigDecimal afterQty,
                           BigDecimal beforeAvailable, BigDecimal afterAvailable,
                           String sourceType, Long sourceId, String sourceNo,
                           Long operatorId, String operatorName) {
        WmsInventoryLog log = new WmsInventoryLog();
        log.setTraceId(traceId);
        log.setProductId(productId);
        log.setWarehouseId(warehouseId);
        log.setLocationId(locationId);
        log.setBatchNo(batchNo);
        log.setChangeType(changeType);
        log.setDirection(direction);
        log.setQuantity(quantity);
        log.setBeforeQuantity(beforeQty);
        log.setAfterQuantity(afterQty);
        log.setSourceType(sourceType);
        log.setSourceId(sourceId);
        log.setSourceNo(sourceNo);
        log.setOperatorId(operatorId);
        log.setOperatorName(operatorName);
        inventoryLogMapper.insert(log);
    }
}
