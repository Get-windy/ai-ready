package cn.aiedge.wms.receipt.service.impl;

import cn.aiedge.base.purchase.PurchaseOrderPriceProvider;
import cn.aiedge.common.event.PurchaseReceiptBackfillEvent;
import cn.aiedge.quality.service.QualityInspectionService;
import cn.aiedge.wms.controller.dto.WmsReceiptDetailVO;
import cn.aiedge.wms.entity.WmsLocation;
import cn.aiedge.wms.entity.WmsReceiptTask;
import cn.aiedge.wms.entity.WmsReceiptDetail;
import cn.aiedge.wms.enums.WmsTaskStatus;
import cn.aiedge.wms.inventory.service.InventoryService;
import cn.aiedge.wms.warehouse.service.WarehouseService;
import cn.aiedge.wms.exception.WmsBusinessException;
import cn.aiedge.wms.receipt.mapper.WmsReceiptTaskMapper;
import cn.aiedge.wms.receipt.mapper.WmsReceiptDetailMapper;
import cn.aiedge.wms.receipt.service.ReceiptService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

import java.util.HashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReceiptServiceImpl implements ReceiptService {

    private final WmsReceiptTaskMapper taskMapper;
    private final WmsReceiptDetailMapper detailMapper;
    private final InventoryService inventoryService;
    private final WarehouseService warehouseService;
    private final QualityInspectionService qualityInspectionService;

    /**
     * 采购订单收货回写：发布进程内事件，由 core-api 编排回写采购订单明细已收数。
     *
     * <p>不再用 HTTP 自调 —— 原实现在同一 JVM 内裸调 ERP 端点且不带 Authorization，
     * 必然被 SaInterceptor 拦成 401，异常还会回滚整个收货确认事务。
     * 详见 {@link PurchaseReceiptBackfillEvent}。</p>
     */
    private final ApplicationEventPublisher applicationEventPublisher;

    /**
     * 采购订单行单价提供方（SPI，实现在 erp-purchase）。
     *
     * <p>可选注入：wms 不依赖 erp-purchase（依赖方向约定），实现缺失时
     * {@code getIfAvailable()} 返回 null，收货明细又没带成本时退化为 null —
     * 与接入前行为逐字一致（数量照增、库存单价保持不动）。</p>
     */
    private final ObjectProvider<PurchaseOrderPriceProvider> purchaseOrderPriceProvider;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveTask(WmsReceiptTask task) {
        return taskMapper.insert(task) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateTask(WmsReceiptTask task) {
        WmsReceiptTask existing = taskMapper.selectById(task.getId());
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(task.getId(), "收货");
        }
        // 终态任务不允许再改（原先无任何状态校验：已完成/已取消的 WMS 任务照样能被改）
        if (existing.getStatus() != null
                && (existing.getStatus() == WmsTaskStatus.COMPLETED
                    || existing.getStatus() == WmsTaskStatus.CANCELLED)) {
            throw new WmsBusinessException("收货[" + existing.getTaskNo() + "]已"
                    + WmsTaskStatus.getText(existing.getStatus()) + "，不能修改");
        }
        // 禁止状态回退：新状态低于库内状态一律拒绝。PDA 扫码写回（0→1）与「开始/确认收货」全是前进，不受影响；
        // 堵的是通用更新端点（POST /api/wms/receipt/update）把 status 悄悄写回更小值（如 1→0、4→0）—— 界面与接口的口径必须一致。
        if (task.getStatus() != null && existing.getStatus() != null && task.getStatus() < existing.getStatus()) {
            throw new WmsBusinessException("收货[" + existing.getTaskNo() + "]当前为"
                    + WmsTaskStatus.getText(existing.getStatus()) + "，不允许回退为"
                    + WmsTaskStatus.getText(task.getStatus()));
        }
        return taskMapper.updateById(task) > 0;
    }

    @Override
    public WmsReceiptTask getTaskById(Long id) {
        return taskMapper.selectById(id);
    }

    @Override
    public WmsReceiptTask getByTaskNo(String taskNo) {
        LambdaQueryWrapper<WmsReceiptTask> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsReceiptTask::getTaskNo, taskNo);
        return taskMapper.selectOne(wrapper);
    }

    @Override
    public Page<WmsReceiptTask> pageTask(Page<WmsReceiptTask> page, WmsReceiptTask query) {
        LambdaQueryWrapper<WmsReceiptTask> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            if (query.getId() != null) {
                wrapper.eq(WmsReceiptTask::getId, query.getId());
            }
            // 单号/来源单号关键字模糊（Controller 将 keyword 注入 taskNo 与 sourceOrderNo，or 匹配）
            boolean hasTaskNo = StringUtils.hasText(query.getTaskNo());
            boolean hasSourceOrderNo = StringUtils.hasText(query.getSourceOrderNo());
            if (hasTaskNo || hasSourceOrderNo) {
                wrapper.and(w -> {
                    if (hasTaskNo) w.like(WmsReceiptTask::getTaskNo, query.getTaskNo());
                    if (hasSourceOrderNo) w.like(WmsReceiptTask::getSourceOrderNo, query.getSourceOrderNo());
                });
            }
            if (query.getSourceType() != null) {
                wrapper.eq(WmsReceiptTask::getSourceType, query.getSourceType());
            }
            if (query.getWarehouseId() != null) {
                wrapper.eq(WmsReceiptTask::getWarehouseId, query.getWarehouseId());
            }
            if (StringUtils.hasText(query.getWarehouseName())) {
                wrapper.like(WmsReceiptTask::getWarehouseName, query.getWarehouseName());
            }
            if (query.getStatus() != null) {
                wrapper.eq(WmsReceiptTask::getStatus, query.getStatus());
            }
            if (query.getPriority() != null) {
                wrapper.eq(WmsReceiptTask::getPriority, query.getPriority());
            }
            if (query.getDateStart() != null) {
                // 日期口径改用完成时间 completed_time（expected_time 由创建时间+3天派生，同样失真）
                wrapper.ge(WmsReceiptTask::getCompletedTime, query.getDateStart().atStartOfDay());
            }
            if (query.getDateEnd() != null) {
                wrapper.le(WmsReceiptTask::getCompletedTime, query.getDateEnd().atTime(java.time.LocalTime.MAX));
            }
        }
        wrapper.orderByDesc(WmsReceiptTask::getId);
        return taskMapper.selectPage(page, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeTask(Long id) {
        WmsReceiptTask existing = taskMapper.selectById(id);
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(id, "收货");
        }
        // 进行中/已完成的任务不能删除（原先直删：已完成任务也删得掉）
        if (existing.getStatus() != null
                && (existing.getStatus() == WmsTaskStatus.IN_PROGRESS
                    || existing.getStatus() == WmsTaskStatus.COMPLETED)) {
            throw new WmsBusinessException("收货[" + existing.getTaskNo() + "]已"
                    + WmsTaskStatus.getText(existing.getStatus()) + "，不能删除");
        }
        return taskMapper.deleteById(id) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveDetail(WmsReceiptDetail detail) {
        return detailMapper.insert(detail) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateDetail(WmsReceiptDetail detail) {
        WmsReceiptDetail existing = detail.getId() == null ? null : detailMapper.selectById(detail.getId());
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(detail.getId(), "收货明细");
        }
        // 明细行不能绕过主任务状态单独改：主任务已完成/已取消时，明细与 updateTask 同口径拒绝。
        WmsReceiptTask task = taskMapper.selectById(existing.getTaskId());
        if (task != null && task.getStatus() != null
                && (task.getStatus() == WmsTaskStatus.COMPLETED
                    || task.getStatus() == WmsTaskStatus.CANCELLED)) {
            throw new WmsBusinessException("收货[" + task.getTaskNo() + "]已"
                    + WmsTaskStatus.getText(task.getStatus()) + "，明细不能修改");
        }
        // 内控：入库成本单价不允许经明细更新接口（含 PDA 扫码写回）手工覆盖 ——
        // 只从采购订单价带入，改价需具备相应权限的角色；当前 wms:receipt:* 权限集内无合适权限码，
        // 先保守为"不可手工覆盖"，故此处强制保留库内原值。
        detail.setUnitCost(existing.getUnitCost());
        return detailMapper.updateById(detail) > 0;
    }

    @Override
    public WmsReceiptDetail getDetailById(Long id) {
        return detailMapper.selectById(id);
    }

    @Override
    public List<WmsReceiptDetail> listByTaskId(Long taskId) {
        LambdaQueryWrapper<WmsReceiptDetail> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsReceiptDetail::getTaskId, taskId);
        wrapper.orderByAsc(WmsReceiptDetail::getLineNo);
        return detailMapper.selectList(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveDetails(Long taskId, List<WmsReceiptDetail> details) {
        WmsReceiptTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "收货");
        if (task.getStatus() != WmsTaskStatus.PENDING) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        // 先删后插（逻辑删除旧明细）
        LambdaQueryWrapper<WmsReceiptDetail> delWrapper = new LambdaQueryWrapper<>();
        delWrapper.eq(WmsReceiptDetail::getTaskId, taskId);
        detailMapper.delete(delWrapper);
        int lineNo = 1;
        BigDecimal totalQuantity = BigDecimal.ZERO;
        for (WmsReceiptDetail detail : details) {
            detail.setId(null);
            detail.setTaskId(taskId);
            detail.setLineNo(lineNo++);
            if (detail.getStatus() == null) detail.setStatus(0);
            // 内控：入库成本单价不接受界面手工录入，保存时一律清空（只从采购订单价带入）。
            // 确认收货时 confirmReceipt 会按明细 unit_cost → 采购订单行单价 解析并传给库存。
            detail.setUnitCost(null);
            detailMapper.insert(detail);
            if (detail.getExpectedQuantity() != null) {
                totalQuantity = totalQuantity.add(detail.getExpectedQuantity());
            }
        }
        // 回写头表明细数/合计量
        task.setTotalItems(details.size());
        task.setTotalQuantity(totalQuantity);
        taskMapper.updateById(task);
        log.info("收货明细保存: taskId={}, items={}, totalQuantity={}", taskId, details.size(), totalQuantity);
    }

    @Override
    public Page<WmsReceiptDetailVO> pageDetail(Page<WmsReceiptDetailVO> page, String keyword, String sourceOrderNo,
                                               Integer sourceType, Integer status, Long warehouseId,
                                               String warehouseName, String productName, String batchNo,
                                               java.time.LocalDate dateStart, java.time.LocalDate dateEnd) {
        // 1. 单据级过滤（取满足条件的单据ID集合）
        LambdaQueryWrapper<WmsReceiptTask> docWrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(keyword)) {
            docWrapper.and(w -> w.like(WmsReceiptTask::getTaskNo, keyword)
                    .or().like(WmsReceiptTask::getSourceOrderNo, keyword));
        }
        if (StringUtils.hasText(sourceOrderNo)) {
            docWrapper.like(WmsReceiptTask::getSourceOrderNo, sourceOrderNo);
        }
        if (sourceType != null) {
            docWrapper.eq(WmsReceiptTask::getSourceType, sourceType);
        }
        if (status != null) {
            docWrapper.eq(WmsReceiptTask::getStatus, status);
        }
        if (warehouseId != null) {
            docWrapper.eq(WmsReceiptTask::getWarehouseId, warehouseId);
        }
        if (StringUtils.hasText(warehouseName)) {
            docWrapper.like(WmsReceiptTask::getWarehouseName, warehouseName);
        }
        if (dateStart != null) {
            // 日期口径改用完成时间 completed_time，不用导入时间 create_time
            docWrapper.ge(WmsReceiptTask::getCompletedTime, dateStart.atStartOfDay());
        }
        if (dateEnd != null) {
            docWrapper.le(WmsReceiptTask::getCompletedTime, dateEnd.atTime(java.time.LocalTime.MAX));
        }
        docWrapper.select(WmsReceiptTask::getId);
        List<WmsReceiptTask> docs = taskMapper.selectList(docWrapper);
        List<Long> docIds = docs.stream().map(WmsReceiptTask::getId).collect(Collectors.toList());
        if (docIds.isEmpty()) {
            return new Page<>(page.getCurrent(), page.getSize(), 0);
        }
        // 命中单据过多直接拒绝：下方按 docIds 一次性 IN 再交给数据库分页，分页语义决定无法拆批；
        // PostgreSQL 的 PreparedStatement 参数上限是 65535，超限会抛 PSQLException
        cn.aiedge.common.utils.BatchIds.requireInLimit(docIds.size());

        // 2. 明细级过滤分页
        LambdaQueryWrapper<WmsReceiptDetail> itemWrapper = new LambdaQueryWrapper<>();
        itemWrapper.in(WmsReceiptDetail::getTaskId, docIds);
        if (StringUtils.hasText(productName)) {
            itemWrapper.like(WmsReceiptDetail::getProductName, productName);
        }
        if (StringUtils.hasText(batchNo)) {
            itemWrapper.like(WmsReceiptDetail::getBatchNo, batchNo);
        }
        itemWrapper.orderByDesc(WmsReceiptDetail::getId);
        Page<WmsReceiptDetail> itemPage = detailMapper.selectPage(
                new Page<>(page.getCurrent(), page.getSize()), itemWrapper);

        // 3. 批量补齐单据级字段
        List<Long> pageDocIds = itemPage.getRecords().stream()
                .map(WmsReceiptDetail::getTaskId).distinct().collect(Collectors.toList());
        Map<Long, WmsReceiptTask> docMap = pageDocIds.isEmpty() ? Map.of() :
                taskMapper.selectBatchIds(pageDocIds).stream()
                        .collect(Collectors.toMap(WmsReceiptTask::getId, Function.identity()));

        List<WmsReceiptDetailVO> voList = new ArrayList<>();
        for (WmsReceiptDetail item : itemPage.getRecords()) {
            WmsReceiptDetailVO vo = new WmsReceiptDetailVO();
            BeanUtils.copyProperties(item, vo);
            WmsReceiptTask doc = docMap.get(item.getTaskId());
            if (doc != null) {
                vo.setTaskNo(doc.getTaskNo());
                vo.setSourceType(doc.getSourceType());
                vo.setSourceOrderNo(doc.getSourceOrderNo());
                vo.setWarehouseId(doc.getWarehouseId());
                vo.setWarehouseName(doc.getWarehouseName());
                vo.setSupplierId(doc.getSupplierId());
                vo.setSupplierName(doc.getSupplierName());
                vo.setDocStatus(doc.getStatus());
                vo.setTaskCreateTime(doc.getCreateTime());
            }
            voList.add(vo);
        }
        Page<WmsReceiptDetailVO> voPage = new Page<>(page.getCurrent(), page.getSize(), itemPage.getTotal());
        voPage.setRecords(voList);
        return voPage;
    }

    @Override
    public String generateNo() {
        // RC + yyyyMMdd + 6位随机大写（对齐报损单 generateNo 模式；前端保存时仍以表单传入为准）
        return "RC" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void startReceipt(Long taskId, Long userId, String userName) {
        WmsReceiptTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "收货");
        if (task.getStatus() != WmsTaskStatus.PENDING) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        task.setStatus(WmsTaskStatus.IN_PROGRESS);
        task.setAssigneeId(userId);
        task.setAssigneeName(userName);
        taskMapper.updateById(task);
        log.info("收货任务开始: taskId={}, userId={}", taskId, userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmReceipt(Long taskId, Long userId, String userName) {
        WmsReceiptTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "收货");
        if (task.getStatus() != WmsTaskStatus.IN_PROGRESS) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.IN_PROGRESS);
        }
        if (task.getWarehouseId() == null) {
            throw new WmsBusinessException("收货任务缺少仓库，无法入库");
        }
        // 未检不入库门禁(强制开启)：来源采购单质检未通过(PASS/CONCESSION)则拦截
        if (StringUtils.hasText(task.getSourceOrderNo())
                && !qualityInspectionService.hasPassed("PURCHASE_ORDER", task.getSourceOrderNo(), null)) {
            throw new WmsBusinessException("该来源采购单未质检通过，禁止收货入库，请先完成质检");
        }
        // 收货过账：逐明细增加可用库存（wms_inventory 货位/批次维度 + 镜像 erp_stock + 库存日志），同事务回滚
        List<WmsReceiptDetail> details = listByTaskId(taskId);
        for (WmsReceiptDetail d : details) {
            BigDecimal received = d.getReceivedQuantity() != null && d.getReceivedQuantity().compareTo(BigDecimal.ZERO) > 0
                    ? d.getReceivedQuantity() : d.getExpectedQuantity();
            BigDecimal broken = d.getBrokenQuantity() != null ? d.getBrokenQuantity() : BigDecimal.ZERO;
            // 破损不入库：净入库 = 实收 - 破损；破损大于实收则非法
            if (broken.compareTo(received) > 0) {
                throw new WmsBusinessException(String.format("商品[%s]破损数量[%s]大于实收[%s]，请核对",
                        d.getProductName() == null ? d.getProductCode() : d.getProductName(), broken, received));
            }
            BigDecimal qty = received.subtract(broken);
            if (qty == null || qty.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            // 批次/效期校验（FEFO 预留）：过期批次禁止收货入账
            if (d.getValidityDate() != null && d.getValidityDate().isBefore(LocalDateTime.now())) {
                throw new WmsBusinessException(String.format("商品[%s]批次[%s]有效期至[%s]已过期，禁止收货入库",
                        d.getProductName() == null ? d.getProductCode() : d.getProductName(),
                        d.getBatchNo() == null ? "无批次" : d.getBatchNo(),
                        d.getValidityDate().toLocalDate()));
            }
            Long locationId = d.getLocationId();
            if (locationId == null) {
                // 明细缺货位：取仓库推荐存储位首个作为默认收货暂存位
                List<WmsLocation> recs = warehouseService.recommendLocations(task.getWarehouseId(), d.getProductId(), qty);
                if (recs != null && !recs.isEmpty()) {
                    locationId = recs.get(0).getId();
                }
            }
            inventoryService.increase(d.getProductId(), task.getWarehouseId(), locationId, d.getBatchNo(),
                    qty, "RECEIPT-" + task.getTaskNo(), "RECEIPT",
                    task.getId(), task.getTaskNo(), userId, userName,
                    // 成本随数量一起入账（审计 A2 / D-5）：优先用明细上已带入的 unit_cost（下推时的采购订单价快照），
                    // 否则按 order_id + product_id 兜底解析采购订单行单价；两者都取不到传 null ——
                    // 库存侧数量照增、单价保持不动，绝不按 0 参与移动加权。
                    resolveReceiptCost(task, d));
        }
        // 跨模块：收货确认后回写采购订单明细已收数量（进程内事件 → core-api 编排）
        if (task.getSourceOrderId() != null) {
            publishReceiptBackfill(task, details);
        }
        task.setStatus(WmsTaskStatus.COMPLETED);
        task.setCompletedTime(LocalDateTime.now());
        taskMapper.updateById(task);
        log.info("收货任务完成: taskId={}, userId={}, items={}", taskId, userId, details.size());
    }

    /**
     * 收货入账成本单价的取值（审计 A2 / D-5「采购成本进库存」的最后一段）。
     *
     * <p>优先级：</p>
     * <ol>
     *   <li>明细上的 {@code unit_cost}（下推/带入时已写入，正数才有效）；</li>
     *   <li>采购订单行单价 —— 仅当来源是采购入库（{@code sourceType=0}）且能拿到
     *       {@code sourceOrderId} 时，经 {@link PurchaseOrderPriceProvider} 按
     *       order_id + product_id 解析；</li>
     *   <li>都取不到 → {@code null}（库存侧保持原单价，绝不按 0 兜底加权）。</li>
     * </ol>
     *
     * <p>非采购来源（生产/退货/调拨/其他）不得拿"来源单据 ID"去采购表里硬猜价格，
     * 否则会把别的单据号误当采购订单 → 取到错误成本污染移动加权。</p>
     */
    private BigDecimal resolveReceiptCost(WmsReceiptTask task, WmsReceiptDetail detail) {
        if (detail.getUnitCost() != null && detail.getUnitCost().compareTo(BigDecimal.ZERO) > 0) {
            return detail.getUnitCost();
        }
        // 仅采购入库（sourceType=0）才溯源采购订单价；其余来源的 sourceOrderId 指向别的单据
        if (task.getSourceType() == null || task.getSourceType() != 0
                || task.getSourceOrderId() == null || detail.getProductId() == null) {
            return null;
        }
        PurchaseOrderPriceProvider provider = purchaseOrderPriceProvider.getIfAvailable();
        if (provider == null) {
            return null;
        }
        BigDecimal poPrice = provider.resolveUnitPrice(task.getSourceOrderId(), detail.getProductId());
        return (poPrice != null && poPrice.compareTo(BigDecimal.ZERO) > 0) ? poPrice : null;
    }

    /**
     * WMS→ERP：按 productId 聚合本次实收净增量（已扣破损），发布进程内事件由 core-api 回写采购订单已收数。
     *
     * <p>监听方为同线程同步监听且带事务 ⇒ 回写失败会传播异常、收货确认一并回滚，
     * 与原 HTTP 实现的强一致语义一致，但不再依赖网络、端口与登录态。</p>
     */
    private void publishReceiptBackfill(WmsReceiptTask task, List<WmsReceiptDetail> details) {
        Map<Long, BigDecimal> byProduct = new HashMap<>();
        for (WmsReceiptDetail d : details) {
            if (d.getProductId() == null) continue;
            BigDecimal receivedQty = d.getReceivedQuantity() != null && d.getReceivedQuantity().compareTo(BigDecimal.ZERO) > 0
                    ? d.getReceivedQuantity() : d.getExpectedQuantity();
            if (receivedQty == null) continue;
            BigDecimal brokenQty = d.getBrokenQuantity() != null ? d.getBrokenQuantity() : BigDecimal.ZERO;
            BigDecimal qty = receivedQty.subtract(brokenQty);
            if (qty.compareTo(BigDecimal.ZERO) <= 0) continue;
            byProduct.merge(d.getProductId(), qty, BigDecimal::add);
        }
        if (byProduct.isEmpty()) return;
        List<PurchaseReceiptBackfillEvent.Line> lines = byProduct.entrySet().stream()
                .map(e -> new PurchaseReceiptBackfillEvent.Line(e.getKey(), e.getValue()))
                .collect(Collectors.toList());
        applicationEventPublisher.publishEvent(
                new PurchaseReceiptBackfillEvent(task.getSourceOrderId(), lines, task.getTaskNo()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelReceipt(Long taskId, String reason) {
        WmsReceiptTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "收货");
        if (task.getStatus() != WmsTaskStatus.PENDING
                && task.getStatus() != WmsTaskStatus.IN_PROGRESS) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        task.setStatus(WmsTaskStatus.CANCELLED);
        task.setRemark(reason);
        taskMapper.updateById(task);
        log.info("收货任务取消: taskId={}, reason={}", taskId, reason);
    }
}
