package cn.aiedge.erp.batchsn.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.entity.BatchNumber;
import cn.aiedge.erp.batchsn.entity.SerialFlowRecord;
import cn.aiedge.erp.batchsn.entity.SerialNumber;
import cn.aiedge.erp.batchsn.enums.SnStatusEnum;
import cn.aiedge.erp.batchsn.mapper.BatchNumberMapper;
import cn.aiedge.erp.batchsn.mapper.SerialFlowRecordMapper;
import cn.aiedge.erp.batchsn.mapper.SerialNumberMapper;
import cn.aiedge.erp.batchsn.service.SerialCaptureCommand;
import cn.aiedge.erp.batchsn.service.SerialCaptureService;
import cn.aiedge.erp.stock.entity.Product;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 单据序列号采集实现。
 *
 * <h3>状态机</h3>
 * <pre>
 *   入库：null --IN--> AVAILABLE / WAREHOUSE
 *   出库：AVAILABLE / WAREHOUSE --OUT--> IN_USE / EOF_CUSTOMER
 * </pre>
 * <p>{@link SnStatusEnum} 没有 SOLD 取值，按最贴近的语义使用 {@code IN_USE}
 * （已售出、不再属于可用库存）；阶段沿用实体注释里的 {@code EOF_CUSTOMER}。</p>
 *
 * <h3>幂等</h3>
 * <p>入库：同号 + 同来源明细 + AVAILABLE → 跳过；出库：同号 + 同来源明细 +
 * 已是目标状态 → 跳过。并发插入同号时以唯一索引
 * {@code uk_serial_number_tenant_serial_no} 为准：PostgreSQL 在唯一冲突后
 * 当前事务已中止，捕获异常后**无法继续查询**，因此这里抛出可读业务异常让整单回滚，
 * 不做「catch 后重新查询判定」的假恢复。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SerialCaptureServiceImpl implements SerialCaptureService {

    /** 阶段：仓库（与 SerialNumber 实体注释一致）。 */
    private static final String STAGE_WAREHOUSE = "WAREHOUSE";

    /** 阶段：最终客户（与 SerialNumberServiceImpl#outbound 的既有口径一致）。 */
    private static final String STAGE_CUSTOMER = "EOF_CUSTOMER";

    /** 质量状态：正常（与表默认值一致）。 */
    private static final String QUALITY_NORMAL = "NORMAL";

    /** 流水类型：入库。 */
    private static final String FLOW_IN = "IN";

    /** 流水类型：出库。 */
    private static final String FLOW_OUT = "OUT";

    private final SerialNumberMapper serialNumberMapper;
    private final SerialFlowRecordMapper serialFlowRecordMapper;
    private final BatchNumberMapper batchNumberMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void captureInbound(SerialCaptureCommand command) {
        List<String> serialNos = prepare(command);
        if (serialNos == null) {
            return;
        }
        Product product = command.getProduct();
        String scene = scene(command);
        for (String serialNo : serialNos) {
            SerialNumber existing = serialNumberMapper.selectBySerialNo(serialNo);
            if (existing != null) {
                // 同一来源明细行重复过账：这一件已经登记过，直接跳过。
                if (isSameSource(existing, command)
                        && SnStatusEnum.AVAILABLE.getCode().equals(existing.getSnStatus())) {
                    log.debug("入库序列号重复登记已跳过: serialNo={}, sourceItemId={}",
                            serialNo, command.getSourceItemId());
                    continue;
                }
                if (!SnStatusEnum.AVAILABLE.getCode().equals(existing.getSnStatus())) {
                    throw BusinessException.badRequest("序列号 " + serialNo
                            + " 已出库/不可用（当前状态：" + existing.getSnStatus() + "），不能重复入库（"
                            + scene + "）");
                }
                throw BusinessException.badRequest("序列号 " + serialNo
                        + " 已存在（来源：" + Objects.toString(existing.getSourceType(), "-")
                        + "/" + Objects.toString(existing.getSourceItemId(), "-")
                        + "），不能重复入库（" + scene + "）");
            }

            SerialNumber serial = buildInboundSerial(serialNo, command);
            try {
                serialNumberMapper.insert(serial);
            } catch (DuplicateKeyException e) {
                // 并发下另一个请求已插入同号。唯一索引已裁决，本事务必须回滚；
                // PostgreSQL 冲突后事务处于 aborted 状态，这里不能再 select 一次。
                throw BusinessException.badRequest("序列号 " + serialNo
                        + " 已存在（并发录入冲突），请刷新后重试（" + scene + "）");
            }
            insertFlow(serial, FLOW_IN, null, SnStatusEnum.AVAILABLE.getCode(),
                    null, STAGE_WAREHOUSE, null, serial.getCurrentLocation(),
                    command, "采购入库登记");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void captureOutbound(SerialCaptureCommand command) {
        List<String> serialNos = prepare(command);
        if (serialNos == null) {
            return;
        }
        String scene = scene(command);
        for (String serialNo : serialNos) {
            SerialNumber serial = serialNumberMapper.selectBySerialNo(serialNo);
            if (serial == null) {
                throw BusinessException.badRequest("序列号 " + serialNo
                        + " 不存在，无法出库（" + scene + "）");
            }

            // 同一来源明细行重复过账：已核销到本行且状态已是目标状态 → 幂等跳过。
            if (SnStatusEnum.IN_USE.getCode().equals(serial.getSnStatus())
                    && isSameSource(serial, command)) {
                log.debug("出库序列号重复核销已跳过: serialNo={}, sourceItemId={}",
                        serialNo, command.getSourceItemId());
                continue;
            }

            if (!SnStatusEnum.AVAILABLE.getCode().equals(serial.getSnStatus())) {
                throw BusinessException.badRequest("序列号 " + serialNo
                        + " 状态为 " + serial.getSnStatus() + "，不是可用状态，不能出库（"
                        + scene + "）");
            }
            if (command.getProduct().getId() != null
                    && !Objects.equals(serial.getProductId(), command.getProduct().getId())) {
                throw BusinessException.badRequest("序列号 " + serialNo
                        + " 不属于商品「" + productName(command.getProduct()) + "」，不能出库（"
                        + scene + "）");
            }
            if (command.getWarehouseId() != null
                    && !Objects.equals(serial.getWarehouseId(), command.getWarehouseId())) {
                throw BusinessException.badRequest("序列号 " + serialNo
                        + " 不在当前发货仓库（序列号仓库=" + serial.getWarehouseId()
                        + "，出库仓库=" + command.getWarehouseId() + "），不能出库（"
                        + scene + "）");
            }

            String fromStage = serial.getSnStage();
            String fromLocation = serial.getCurrentLocation();
            LocalDateTime now = LocalDateTime.now();
            serial.setSnStatus(SnStatusEnum.IN_USE.getCode());
            // 枚举没有 SOLD，IN_USE 表示已售出/使用中；阶段用 EOF_CUSTOMER 表示货已到客户。
            serial.setSnStage(STAGE_CUSTOMER);
            serial.setSaleOrderId(command.getSaleOrderId());
            serial.setSaleOrderNo(command.getSaleOrderNo());
            // 来源改为本次出库明细行：serial_number 只保留「最近一次来源」，
            // 完整历史在 serial_flow_record 中。
            serial.setSourceType(command.getSourceType());
            serial.setSourceId(command.getSourceId());
            serial.setSourceItemId(command.getSourceItemId());
            serial.setUpdatedBy(command.getOperatorId());
            serial.setUpdatedAt(now);
            serialNumberMapper.updateById(serial);

            String remark = "销售出库核销"
                    + (StringUtils.hasText(command.getSourceNo())
                            ? "，出库单：" + command.getSourceNo() : "")
                    + (StringUtils.hasText(command.getSaleOrderNo())
                            ? "，销售订单：" + command.getSaleOrderNo() : "");
            insertFlow(serial, FLOW_OUT, SnStatusEnum.AVAILABLE.getCode(),
                    SnStatusEnum.IN_USE.getCode(), fromStage, STAGE_CUSTOMER,
                    fromLocation, "客户", command, remark);
        }
    }

    /**
     * 公共前置校验：未启用序列号管理直接返回 {@code null}；数量/序列号不合法抛业务异常。
     *
     * @return 去重后的序列号列表；{@code null} 表示本商品不需要采集
     */
    private List<String> prepare(SerialCaptureCommand command) {
        if (command == null || command.getProduct() == null
                || !isSerialManaged(command.getProduct())) {
            return null;
        }
        Product product = command.getProduct();
        String scene = scene(command);
        int expected = requireIntegerQuantity(product, command.getQuantity(), scene);

        List<String> raw = command.getSerialNos();
        if (raw == null || raw.isEmpty()) {
            throw BusinessException.badRequest("商品「" + productName(product)
                    + "」启用了序列号管理，序列号必填（" + scene + "）");
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String value : raw) {
            if (!StringUtils.hasText(value)) {
                throw BusinessException.badRequest("商品「" + productName(product)
                        + "」的序列号不能为空（" + scene + "）");
            }
            distinct.add(value.trim());
        }
        if (distinct.size() != expected) {
            throw BusinessException.badRequest("商品「" + productName(product)
                    + "」序列号数量与数量不一致：数量=" + expected
                    + "，去重后序列号=" + distinct.size() + " 个（" + scene + "）");
        }
        return new ArrayList<>(distinct);
    }

    /**
     * 数量必须是正整数。返回 int 便于与序列号个数比较。
     */
    private int requireIntegerQuantity(Product product, BigDecimal quantity, String scene) {
        if (quantity == null || quantity.signum() <= 0) {
            throw BusinessException.badRequest("商品「" + productName(product)
                    + "」启用了序列号管理，数量必须大于 0（" + scene + "）");
        }
        try {
            // stripTrailingZeros 让 3.0 也能通过整数校验；3.5 会抛 ArithmeticException。
            return quantity.stripTrailingZeros().intValueExact();
        } catch (ArithmeticException e) {
            throw BusinessException.badRequest("商品「" + productName(product)
                    + "」启用了序列号管理，数量必须为整数，当前="
                    + quantity.stripTrailingZeros().toPlainString() + "（" + scene + "）");
        }
    }

    /**
     * 构建入库序列号主表行（状态 AVAILABLE / 阶段 WAREHOUSE）。
     */
    private SerialNumber buildInboundSerial(String serialNo, SerialCaptureCommand command) {
        Product product = command.getProduct();
        LocalDateTime now = LocalDateTime.now();
        SerialNumber serial = new SerialNumber();
        serial.setSerialNo(serialNo);
        serial.setProductId(product.getId());
        serial.setProductCode(product.getProductCode());
        serial.setProductName(product.getProductName());
        serial.setSpecification(product.getSpec());
        serial.setBatchId(resolveBatchId(command));
        serial.setBatchNo(command.getBatchNo());
        serial.setSnStatus(SnStatusEnum.AVAILABLE.getCode());
        serial.setSnStage(STAGE_WAREHOUSE);
        serial.setQualityStatus(QUALITY_NORMAL);
        serial.setWarehouseId(command.getWarehouseId());
        serial.setLocationId(command.getLocationId());
        serial.setCurrentLocation(resolveLocationName(command));
        serial.setPurchaseOrderId(command.getPurchaseOrderId());
        serial.setPurchaseOrderNo(command.getPurchaseOrderNo());
        serial.setSourceType(command.getSourceType());
        serial.setSourceId(command.getSourceId());
        serial.setSourceItemId(command.getSourceItemId());
        serial.setCreatedBy(command.getOperatorId());
        serial.setCreatedByName(command.getOperatorName());
        serial.setUpdatedBy(command.getOperatorId());
        serial.setUpdatedByName(command.getOperatorName());
        serial.setCreatedAt(now);
        serial.setUpdatedAt(now);
        serial.setVersion(1);
        serial.setIsDeleted(0);
        return serial;
    }

    /**
     * 解析批次 ID：调用方给了就用；否则按 (product, warehouse, batchNo) 查批次台账。
     * 查不到返回 null（序列号仍可登记，不因批次账缺行而阻断）。
     */
    private Long resolveBatchId(SerialCaptureCommand command) {
        if (command.getBatchId() != null) {
            return command.getBatchId();
        }
        Product product = command.getProduct();
        if (product.getId() == null || command.getWarehouseId() == null
                || !StringUtils.hasText(command.getBatchNo())) {
            return null;
        }
        LambdaQueryWrapper<BatchNumber> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BatchNumber::getProductId, product.getId())
                .eq(BatchNumber::getWarehouseId, command.getWarehouseId())
                .eq(BatchNumber::getBatchNo, command.getBatchNo().trim())
                .eq(BatchNumber::getIsDeleted, 0)
                .orderByDesc(BatchNumber::getId)
                .last("LIMIT 1");
        BatchNumber batch = batchNumberMapper.selectOne(wrapper);
        return batch == null ? null : batch.getId();
    }

    /**
     * 写序列号流转流水。
     *
     * <p>{@code flow_id} 统一取 sourceItemId（来源明细行）：同一单据的多行明细
     * 各自独立，按明细行追溯比按单据头更精确；没有明细行 ID 时退化为 sourceId。</p>
     */
    private void insertFlow(SerialNumber serial, String flowType,
                            String fromStatus, String toStatus,
                            String fromStage, String toStage,
                            String fromLocation, String toLocation,
                            SerialCaptureCommand command, String remark) {
        SerialFlowRecord flow = new SerialFlowRecord();
        flow.setSerialId(serial.getId());
        flow.setSerialNo(serial.getSerialNo());
        flow.setProductId(serial.getProductId());
        flow.setProductCode(serial.getProductCode());
        flow.setProductName(serial.getProductName());
        flow.setFlowType(flowType);
        flow.setFlowNo(command.getSourceNo());
        flow.setFlowId(command.getSourceItemId() != null
                ? command.getSourceItemId() : command.getSourceId());
        flow.setFromStatus(fromStatus);
        flow.setToStatus(toStatus);
        flow.setFromStage(fromStage);
        flow.setToStage(toStage);
        flow.setFromLocation(fromLocation);
        flow.setToLocation(toLocation);
        flow.setOperatorId(command.getOperatorId());
        flow.setOperatorName(command.getOperatorName());
        flow.setRemark(remark);
        flow.setCreatedAt(LocalDateTime.now());
        flow.setVersion(1);
        serialFlowRecordMapper.insert(flow);
    }

    /**
     * 是否为同一来源（入库/出库幂等判据）。
     *
     * <p>与迁移 V11.648.0 的索引口径一致：source_type + source_id + source_item_id。
     * 只比 source_item_id 在理论上也够（雪花 ID 全局唯一），但显式带上类型与单据 ID
     * 可以避免不同来源表 ID 碰撞时误判，且与幂等键的文档口径一致。</p>
     */
    private boolean isSameSource(SerialNumber serial, SerialCaptureCommand command) {
        return Objects.equals(serial.getSourceType(), command.getSourceType())
                && Objects.equals(serial.getSourceId(), command.getSourceId())
                && Objects.equals(serial.getSourceItemId(), command.getSourceItemId());
    }

    /** 位置可读名：优先库位，其次仓库。 */
    private String resolveLocationName(SerialCaptureCommand command) {
        if (StringUtils.hasText(command.getLocationName())) {
            return command.getLocationName();
        }
        return command.getWarehouseName();
    }

    private String scene(SerialCaptureCommand command) {
        return StringUtils.hasText(command.getScene()) ? command.getScene() : "序列号采集";
    }

    /** 与 ProductFeatureValidator 的口径一致：只有 1 视为启用。 */
    private static boolean isSerialManaged(Product product) {
        return product != null && Integer.valueOf(1).equals(product.getIsSerialManaged());
    }

    /** 商品名缺失时退回编码/ID，保证异常文案仍可定位。 */
    private static String productName(Product product) {
        if (product == null) {
            return "未知商品";
        }
        if (StringUtils.hasText(product.getProductName())) {
            return product.getProductName();
        }
        if (StringUtils.hasText(product.getProductCode())) {
            return product.getProductCode();
        }
        return product.getId() == null ? "未知商品" : String.valueOf(product.getId());
    }
}
