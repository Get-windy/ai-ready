package cn.aiedge.erp.batchsn.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.entity.BatchFlowRecord;
import cn.aiedge.erp.batchsn.entity.BatchNumber;
import cn.aiedge.erp.batchsn.mapper.BatchFlowRecordMapper;
import cn.aiedge.erp.batchsn.mapper.BatchNumberMapper;
import cn.aiedge.erp.batchsn.service.BatchLedgerService;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Warehouse;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.WarehouseMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 批次台账实现：{@code batch_number}（批次在手量）+ {@code batch_flow_record}（批次流水）。
 *
 * <h3>为什么批次单独成账，而不是在 erp_stock 中拆行</h3>
 * <p>{@code erp_stock} 的唯一索引是
 * {@code (tenant_id, product_id, warehouse_id) WHERE deleted = 0} ⇒ 一个商品在一个仓库只有一行，
 * 无法按批次拆行。批次维度因此在 {@code batch_number} 单独记账，与仓库级汇总账同事务变动。</p>
 *
 * <h3>幂等</h3>
 * <p>先查 {@code batch_flow_record}，命中即视为这笔来源已经入过账，直接跳过。
 * 幂等键按「来源类型 + 批次 + 方向 + 来源行」组合，且分两套口径：</p>
 * <ul>
 *   <li>有明细行 ID：{@code (source_type, source_item_id, batch_id, flow_type)}；</li>
 *   <li>无明细行 ID：{@code (source_type, flow_id, batch_id, flow_type)}。</li>
 * </ul>
 * <p>数据库侧由迁移 V11.647.0 的两个部分唯一索引兜底。带上 {@code source_type}
 * 是因为不同来源表的单据 ID 可能相同；带上 {@code source_item_id} 是为了让同一单据
 * 里同商品同批次的多行明细各自入账（否则第二行会被误判为重复）。</p>
 *
 * <h3>有效期推导</h3>
 * <p>{@code 显式有效期 > 生产日期 + erp_product.shelf_life_days > null}。
 * 推导只在新建批次或原批次效期为空时补齐，绝不覆盖调用方明确给定的值。</p>
 *
 * @see BatchLedgerService
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BatchLedgerServiceImpl implements BatchLedgerService {

    /** 新建批次的初始状态（与 {@code BatchStatusEnum.ACTIVE} 的 code 一致）。 */
    private static final String STATUS_ACTIVE = "ACTIVE";

    /** 新建批次的初始质量状态（与表默认值一致）。 */
    private static final String QUALITY_NORMAL = "NORMAL";

    /** 乐观锁冲突时的最大重试次数（重试前重新读取最新行）。 */
    private static final int MAX_RETRY = 3;

    private final BatchNumberMapper batchNumberMapper;
    private final BatchFlowRecordMapper batchFlowRecordMapper;
    private final ProductMapper productMapper;
    private final WarehouseMapper warehouseMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean applyInbound(BatchLedgerService.Entry entry) {
        Product product = resolveManagedProduct(entry);
        if (product == null) {
            return false;
        }
        BatchNumber batch = findBatch(entry.productId(), entry.warehouseId(), entry.batchNo());
        if (batch == null) {
            return createBatchAndFlow(entry, product);
        }
        if (isDuplicate(batch.getId(), BatchLedgerService.FLOW_IN, entry)) {
            log.debug("批次入库重复事件已跳过: batchNo={}, flowId={}, sourceItemId={}, sourceType={}",
                    entry.batchNo(), entry.sourceId(), entry.sourceItemId(), entry.sourceType());
            return false;
        }
        BigDecimal before = increaseBatch(batch.getId(), entry, product);
        insertFlow(findBatchById(batch.getId()), BatchLedgerService.FLOW_IN,
                entry.quantity(), before, before.add(entry.quantity()), entry);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean applyOutbound(BatchLedgerService.Entry entry) {
        if (resolveManagedProduct(entry) == null) {
            return false;
        }
        BatchNumber batch = findBatch(entry.productId(), entry.warehouseId(), entry.batchNo());
        if (batch == null) {
            // 过渡期：存量单据没有批次档案，不能因为批次账缺行就阻断业务；只记 warning。
            log.warn("批次出库未找到批次档案，已跳过批次台账（erp_stock 已按仓库级口径处理）: "
                            + "productId={}, batchNo={}, quantity={}, sourceType={}, sourceNo={}",
                    entry.productId(), entry.batchNo(), entry.quantity(),
                    entry.sourceType(), entry.sourceNo());
            return false;
        }
        if (isDuplicate(batch.getId(), BatchLedgerService.FLOW_OUT, entry)) {
            log.debug("批次出库重复事件已跳过: batchNo={}, flowId={}, sourceItemId={}, sourceType={}",
                    entry.batchNo(), entry.sourceId(), entry.sourceItemId(), entry.sourceType());
            return false;
        }
        BigDecimal before = decreaseBatch(batch.getId(), entry);
        insertFlow(findBatchById(batch.getId()), BatchLedgerService.FLOW_OUT,
                entry.quantity().negate(), before, before.subtract(entry.quantity()), entry);
        return true;
    }

    /**
     * 有效期推导（纯函数，便于单测）：
     * {@code 显式有效期 > 生产日期 + 商品保质期天数 > null}。
     *
     * @param explicitValidity 调用方明确给定的有效期（优先）
     * @param productionDate   生产日期
     * @param shelfLifeDays    商品保质期天数（{@code erp_product.shelf_life_days}）
     * @return 推导出的有效期；都拿不到时返回 {@code null}
     */
    public static LocalDate resolveExpiryDate(LocalDate explicitValidity,
                                              LocalDate productionDate,
                                              Integer shelfLifeDays) {
        if (explicitValidity != null) {
            return explicitValidity;
        }
        if (productionDate != null && shelfLifeDays != null && shelfLifeDays > 0) {
            return productionDate.plusDays(shelfLifeDays);
        }
        return null;
    }

    /**
     * 商品是否开启批次特性（批次管理或保质期管理任一为 1）。
     * 纯函数，便于单测。
     */
    public static boolean isBatchManaged(Product product) {
        if (product == null) {
            return false;
        }
        return Integer.valueOf(1).equals(product.getIsBatchExpiryManaged())
                || Integer.valueOf(1).equals(product.getIsBatchManaged());
    }

    /**
     * 校验入参并返回开启了批次特性的商品；任何一项不满足都返回 null（调用方据此静默跳过）。
     */
    private Product resolveManagedProduct(BatchLedgerService.Entry entry) {
        if (entry == null || entry.productId() == null
                // 仓库是批次业务键的一部分：没有仓库就无法确定是哪一个批次的账，静默跳过。
                || entry.warehouseId() == null
                || !StringUtils.hasText(entry.batchNo())
                || entry.quantity() == null || entry.quantity().signum() <= 0) {
            return null;
        }
        Product product = productMapper.selectById(entry.productId());
        if (!isBatchManaged(product)) {
            return null;
        }
        return product;
    }

    /**
     * 按 {@code (product_id, warehouse_id, batch_no, is_deleted=0)} 查批次
     * （tenant_id 由租户拦截器注入）。
     *
     * <p>仓库必须在查询条件里：两个仓库可以有同一个批次号，
     * 只按商品 + 批次号查会把两边的数量混在一起。</p>
     */
    private BatchNumber findBatch(Long productId, Long warehouseId, String batchNo) {
        LambdaQueryWrapper<BatchNumber> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BatchNumber::getProductId, productId)
                .eq(BatchNumber::getWarehouseId, warehouseId)
                .eq(BatchNumber::getBatchNo, batchNo.trim())
                .eq(BatchNumber::getIsDeleted, 0)
                .orderByDesc(BatchNumber::getId)
                .last("LIMIT 1");
        List<BatchNumber> list = batchNumberMapper.selectList(wrapper);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    private BatchNumber findBatchById(Long batchId) {
        return batchNumberMapper.selectById(batchId);
    }

    /**
     * 幂等判定：与迁移 V11.647.0 的两个部分唯一索引保持同一口径。
     *
     * <ul>
     *   <li>有明细行 ID：{@code (source_type, source_item_id, batch_id, flow_type)}；</li>
     *   <li>无明细行 ID：{@code (source_type, flow_id, batch_id, flow_type)}；</li>
     *   <li>两者都没有：不做幂等拦截（无法定位来源）。</li>
     * </ul>
     *
     * <p>{@code source_type} 为空时按 {@code IS NULL} 匹配 —— 索引里 NULL 不互相判重，
     * 应用层仍保持"同来源同批次只入一次"的语义。</p>
     */
    private boolean isDuplicate(Long batchId, String flowType, BatchLedgerService.Entry entry) {
        if (batchId == null) {
            return false;
        }
        Long sourceItemId = entry.sourceItemId();
        Long sourceId = entry.sourceId();
        if (sourceItemId == null && sourceId == null) {
            return false;
        }
        LambdaQueryWrapper<BatchFlowRecord> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BatchFlowRecord::getBatchId, batchId)
                .eq(BatchFlowRecord::getFlowType, flowType);
        if (StringUtils.hasText(entry.sourceType())) {
            wrapper.eq(BatchFlowRecord::getSourceType, entry.sourceType());
        } else {
            wrapper.isNull(BatchFlowRecord::getSourceType);
        }
        if (sourceItemId != null) {
            wrapper.eq(BatchFlowRecord::getSourceItemId, sourceItemId);
        } else {
            wrapper.isNull(BatchFlowRecord::getSourceItemId)
                    .eq(BatchFlowRecord::getFlowId, sourceId);
        }
        Long count = batchFlowRecordMapper.selectCount(wrapper);
        return count != null && count > 0;
    }

    /**
     * 新建批次 + 写流水。
     *
     * <p>并发下两个事件同时判定"批次不存在"时，由
     * {@code uk_batch_number_tenant_product_warehouse_batch} 唯一索引裁决：后到的事务会失败并整体回滚
     * （PostgreSQL 约束冲突后当前事务已中止，捕获异常也无法继续执行 SQL），由调用方重试即可。
     * 这是刻意不在这里 catch 的原因 —— 不做"看起来能恢复、实际必然再次报错"的假兜底。</p>
     */
    private boolean createBatchAndFlow(BatchLedgerService.Entry entry, Product product) {
        LocalDateTime now = LocalDateTime.now();
        BatchNumber batch = new BatchNumber();
        batch.setBatchNo(entry.batchNo().trim());
        batch.setProductId(entry.productId());
        batch.setProductCode(product.getProductCode());
        batch.setProductName(product.getProductName());
        batch.setSpecification(product.getSpec());
        batch.setUnit(product.getUnit());
        batch.setProductionDate(entry.productionDate());
        batch.setExpirationDate(resolveExpiryDate(
                entry.validityDate(), entry.productionDate(), product.getShelfLifeDays()));
        batch.setBatchStatus(STATUS_ACTIVE);
        batch.setQualityStatus(QUALITY_NORMAL);
        batch.setTotalQuantity(entry.quantity());
        batch.setAvailableQuantity(entry.quantity());
        batch.setSourceType(entry.sourceType());
        batch.setSourceRefId(entry.sourceId());
        batch.setSourceRefNo(entry.sourceNo());
        batch.setWarehouseId(entry.warehouseId());
        batch.setWarehouseName(warehouseName(entry.warehouseId()));
        batch.setLocationId(entry.locationId());
        batch.setCreatedAt(now);
        batch.setUpdatedAt(now);
        batch.setVersion(0);
        batch.setIsDeleted(0);

        batchNumberMapper.insert(batch);

        insertFlow(batch, BatchLedgerService.FLOW_IN, entry.quantity(),
                BigDecimal.ZERO, entry.quantity(), entry);
        log.info("批次台账新建: batchNo={}, productId={}, warehouseId={}, quantity={}, sourceType={}",
                batch.getBatchNo(), entry.productId(), entry.warehouseId(),
                entry.quantity(), entry.sourceType());
        return true;
    }

    /**
     * 累加已有批次（含乐观锁重试）。
     *
     * @return 变动前的可用量（写流水用）
     */
    private BigDecimal increaseBatch(Long batchId, BatchLedgerService.Entry entry, Product product) {
        for (int attempt = 0; attempt < MAX_RETRY; attempt++) {
            BatchNumber current = findBatchById(batchId);
            if (current == null) {
                throw BusinessException.internalError("批次台账更新失败：批次已被删除, batchId=" + batchId);
            }
            BigDecimal before = nvl(current.getAvailableQuantity());
            current.setTotalQuantity(nvl(current.getTotalQuantity()).add(entry.quantity()));
            current.setAvailableQuantity(before.add(entry.quantity()));
            fillMissing(current, entry, product);
            current.setUpdatedAt(LocalDateTime.now());
            if (batchNumberMapper.updateById(current) > 0) {
                return before;
            }
            log.debug("批次台账入库乐观锁冲突，重试第 {} 次: batchId={}", attempt + 1, batchId);
        }
        throw BusinessException.internalError("批次台账入库失败：并发更新冲突, batchId=" + batchId);
    }

    /**
     * 扣减已有批次（含乐观锁重试）。可用量不足直接抛业务异常 —— 批次账不能为负。
     *
     * @return 变动前的可用量（写流水用）
     */
    private BigDecimal decreaseBatch(Long batchId, BatchLedgerService.Entry entry) {
        for (int attempt = 0; attempt < MAX_RETRY; attempt++) {
            BatchNumber current = findBatchById(batchId);
            if (current == null) {
                throw BusinessException.internalError("批次台账扣减失败：批次已被删除, batchId=" + batchId);
            }
            BigDecimal before = nvl(current.getAvailableQuantity());
            if (before.compareTo(entry.quantity()) < 0) {
                throw BusinessException.badRequest(String.format(
                        "批次可用量不足，无法出库：批次号=%s, 可用=%s, 本次=%s",
                        current.getBatchNo(), before, entry.quantity()));
            }
            current.setTotalQuantity(nvl(current.getTotalQuantity()).subtract(entry.quantity()));
            current.setAvailableQuantity(before.subtract(entry.quantity()));
            current.setUpdatedAt(LocalDateTime.now());
            if (batchNumberMapper.updateById(current) > 0) {
                return before;
            }
            log.debug("批次台账出库乐观锁冲突，重试第 {} 次: batchId={}", attempt + 1, batchId);
        }
        throw BusinessException.internalError("批次台账扣减失败：并发更新冲突, batchId=" + batchId);
    }

    /**
     * 补齐已有批次缺失的日期/库位/状态/商品信息（只补空值，不覆盖已有值）。
     */
    private void fillMissing(BatchNumber batch, BatchLedgerService.Entry entry, Product product) {
        if (batch.getProductionDate() == null) {
            batch.setProductionDate(entry.productionDate());
        }
        if (batch.getExpirationDate() == null) {
            batch.setExpirationDate(resolveExpiryDate(
                    entry.validityDate(), entry.productionDate(), product.getShelfLifeDays()));
        }
        // 不再补 warehouse_id：它已是业务键的一部分，能查到的批次必然属于本仓库；
        // 补写只会把旧仓库的脏行改到新仓库名下。
        if (batch.getLocationId() == null) {
            batch.setLocationId(entry.locationId());
        }
        if (!StringUtils.hasText(batch.getBatchStatus())) {
            batch.setBatchStatus(STATUS_ACTIVE);
        }
        if (!StringUtils.hasText(batch.getProductName())) {
            batch.setProductName(product.getProductName());
        }
        if (!StringUtils.hasText(batch.getProductCode())) {
            batch.setProductCode(product.getProductCode());
        }
    }

    /**
     * 写批次流水。
     *
     * @param flowType {@link BatchLedgerService#FLOW_IN} / {@link BatchLedgerService#FLOW_OUT}
     * @param change   数量变化量（入库为正、出库为负）
     * @param before   变动前可用量
     * @param after    变动后可用量
     */
    private void insertFlow(BatchNumber batch, String flowType, BigDecimal change,
                            BigDecimal before, BigDecimal after,
                            BatchLedgerService.Entry entry) {
        if (batch == null) {
            throw BusinessException.internalError("批次流水写入失败：批次不存在");
        }
        BatchFlowRecord flow = new BatchFlowRecord();
        flow.setBatchId(batch.getId());
        flow.setBatchNo(batch.getBatchNo());
        flow.setProductId(batch.getProductId());
        flow.setProductCode(batch.getProductCode());
        flow.setProductName(batch.getProductName());
        flow.setFlowType(flowType);
        flow.setFlowNo(entry.sourceNo());
        flow.setFlowId(entry.sourceId());
        // 幂等键的两列：来源类型 + 明细行 ID，必须与迁移 V11.647.0 的索引一致地落库。
        flow.setSourceType(entry.sourceType());
        flow.setSourceItemId(entry.sourceItemId());
        flow.setQuantityChange(change);
        flow.setBeforeQuantity(before);
        flow.setAfterQuantity(after);
        if (BatchLedgerService.FLOW_IN.equals(flowType)) {
            flow.setToWarehouseId(entry.warehouseId());
            flow.setToWarehouseName(warehouseName(entry.warehouseId()));
            flow.setToLocationId(entry.locationId());
        } else {
            flow.setFromWarehouseId(entry.warehouseId());
            flow.setFromWarehouseName(warehouseName(entry.warehouseId()));
            flow.setFromLocationId(entry.locationId());
        }
        flow.setOperatorId(entry.operatorId() == null ? null : String.valueOf(entry.operatorId()));
        flow.setOperatorName(entry.operatorName());
        flow.setRemark(entry.sourceType() == null ? null : "来源类型: " + entry.sourceType());
        flow.setCreatedAt(LocalDateTime.now());
        flow.setVersion(1);
        batchFlowRecordMapper.insert(flow);
    }

    /** 查询仓库名；仓库不存在时返回 null（不阻断台账写入）。 */
    private String warehouseName(Long warehouseId) {
        if (warehouseId == null) {
            return null;
        }
        Warehouse warehouse = warehouseMapper.selectById(warehouseId);
        return warehouse == null ? null : warehouse.getWarehouseName();
    }

    private static BigDecimal nvl(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
