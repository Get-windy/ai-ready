package cn.aiedge.erp.purchase.purchasereturn.service.impl;

import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.purchase.entity.PurchaseOrder;
import cn.aiedge.erp.purchase.entity.PurchaseOrderPartnerSnapshot;
import cn.aiedge.erp.purchase.mapper.PurchaseOrderMapper;
import cn.aiedge.erp.purchase.mapper.PurchaseOrderPartnerSnapshotMapper;
import cn.aiedge.erp.purchase.purchasereturn.entity.PurchaseReturn;
import cn.aiedge.erp.purchase.purchasereturn.entity.PurchaseReturnItem;
import cn.aiedge.erp.purchase.purchasereturn.enums.ReturnStatus;
import cn.aiedge.erp.purchase.purchasereturn.mapper.PurchaseReturnItemMapper;
import cn.aiedge.erp.purchase.purchasereturn.mapper.PurchaseReturnMapper;
import cn.aiedge.erp.purchase.purchasereturn.service.PurchaseReturnService;
import cn.aiedge.erp.purchase.service.integration.PurchaseAccountingService;
import cn.aiedge.erp.stock.service.StockService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseReturnServiceImpl extends ServiceImpl<PurchaseReturnMapper, PurchaseReturn> implements PurchaseReturnService {

    private final PurchaseReturnItemMapper returnItemMapper;
    private final StockService stockService;
    private final ApplicationEventPublisher eventPublisher;

    /** 「从订单生成退货单」需要读源单（见 {@link #fillSourceOrder}） */
    private final PurchaseOrderMapper purchaseOrderMapper;
    /** 源单的供应商快照（订单表 supplier_name 常空，快照才是有效来源） */
    private final PurchaseOrderPartnerSnapshotMapper partnerSnapshotMapper;

    /** 退货完成时的应付冲减与红字凭证（与入库记账对称） */
    private final PurchaseAccountingService purchaseAccountingService;
    /** 商品批次/效期特性校验（正向退货出库）。 */
    private final ProductFeatureValidator productFeatureValidator;
    /** 单据归属权限判定（查看/修改他人草稿等）。 */
    private final DocOwnershipGuard docOwnershipGuard;

    @Override
    public PurchaseReturn getByReturnNo(String returnNo) {
        return lambdaQuery()
                .eq(PurchaseReturn::getReturnNo, returnNo)
                .eq(PurchaseReturn::getDeleted, 0)
                .one();
    }

    @Override
    public Page<PurchaseReturn> pageList(String keyword, Long supplierId, Long orderId, Long warehouseId, Integer status, Integer settleStatus, String dateStart, String dateEnd, int pageNum, int pageSize) {
        LambdaQueryWrapper<PurchaseReturn> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseReturn::getDeleted, 0);
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(PurchaseReturn::getReturnNo, keyword)
                    .or().like(PurchaseReturn::getPurchaseOrderNo, keyword)
                    .or().like(PurchaseReturn::getSupplierName, keyword)
                    .or().like(PurchaseReturn::getSupplierNo, keyword)
                    .or().like(PurchaseReturn::getContactName, keyword)
                    .or().like(PurchaseReturn::getContactPhone, keyword)
                    .or().like(PurchaseReturn::getPurchaserName, keyword)
                    .or().like(PurchaseReturn::getDepartmentName, keyword)
                    .or().like(PurchaseReturn::getCreateByName, keyword)
                    .or().like(PurchaseReturn::getPosterName, keyword)
                    .or().like(PurchaseReturn::getWarehouseName, keyword)
                    .or().like(PurchaseReturn::getRemark, keyword)
                    .or().like(PurchaseReturn::getExtText1, keyword)
                    .or().like(PurchaseReturn::getExtText2, keyword)
                    .or().like(PurchaseReturn::getExtText3, keyword));
        }
        if (supplierId != null) {
            wrapper.eq(PurchaseReturn::getSupplierId, supplierId);
        }
        if (orderId != null) {
            wrapper.eq(PurchaseReturn::getPurchaseOrderId, orderId);
        }
        if (warehouseId != null) {
            wrapper.eq(PurchaseReturn::getWarehouseId, warehouseId);
        }
        if (status != null) {
            wrapper.eq(PurchaseReturn::getStatus, status);
        }
        if (settleStatus != null) {
            wrapper.eq(PurchaseReturn::getSettleStatus, settleStatus);
        }
        // 单据日期区间：return_date 是业务日期（DATE 类型），
        // 不能用 create_time —— 外链同步批量导入时 create_time 是导入时刻，按它筛会把历史单据算到导入日。
        LocalDate start = parseDate(dateStart);
        LocalDate end = parseDate(dateEnd);
        wrapper.ge(start != null, PurchaseReturn::getReturnDate, start)
                .le(end != null, PurchaseReturn::getReturnDate, end);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseReturn::getCreateTime).orderByDesc(PurchaseReturn::getId);
        return page(new Page<>(pageNum, pageSize), wrapper);
    }

    /**
     * 单据归属范围（采购退货单）。
     *
     * <p>默认只看自己经手/无归属（历史数据）的单据：他人草稿需要
     * {@code doc:draft:view-others}，他人非草稿需要 {@code doc:view-others}。
     * 两种权限都具备时不追加任何条件。</p>
     */
    private void applyDocOwnershipScope(LambdaQueryWrapper<PurchaseReturn> wrapper) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            return;
        }
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            // create_by 为空的历史单据按「无归属」放行，避免权限上线后存量单据全部消失
            w.isNull(PurchaseReturn::getCreateBy);
            if (me != null) {
                w.or().eq(PurchaseReturn::getCreateBy, me);
            }
            if (viewOthersDraft) {
                w.or().eq(PurchaseReturn::getStatus, ReturnStatus.DRAFT.getCode());
            }
            if (viewOthers) {
                w.or().ne(PurchaseReturn::getStatus, ReturnStatus.DRAFT.getCode());
            }
        });
    }

    /**
     * 导出归属范围（采购退货单）。
     *
     * <p>导出比查看更敏感：没有 {@code doc:export-others} 时，导出结果只保留
     * 「无归属（create_by 为空）或本人」的单据 —— 即使具备
     * {@code doc:view-others} / {@code doc:draft:view-others} 也不放宽。
     * 具备导出他人权限时沿用查看范围，不额外放宽到「看都看不到」的单据。</p>
     */
    private void applyDocExportScope(LambdaQueryWrapper<PurchaseReturn> wrapper) {
        if (!docOwnershipGuard.canExportOthers()) {
            Long me = SecurityUtils.getCurrentUserId();
            wrapper.and(w -> {
                // create_by 为空的历史单据按「无归属」放行
                w.isNull(PurchaseReturn::getCreateBy);
                if (me != null) {
                    w.or().eq(PurchaseReturn::getCreateBy, me);
                }
            });
            return;
        }
        applyDocOwnershipScope(wrapper);
    }

    @Override
    public List<PurchaseReturn> exportList(String keyword, Long supplierId, Long orderId, Long warehouseId, Integer status, Integer settleStatus, String dateStart, String dateEnd) {
        // 基础导出权：没有 doc:export 连自己的单据也不能导出
        if (!docOwnershipGuard.canExportBasic()) {
            throw BusinessException.forbidden("无权导出单据");
        }
        LambdaQueryWrapper<PurchaseReturn> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseReturn::getDeleted, 0);
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(PurchaseReturn::getReturnNo, keyword)
                    .or().like(PurchaseReturn::getPurchaseOrderNo, keyword)
                    .or().like(PurchaseReturn::getSupplierName, keyword)
                    .or().like(PurchaseReturn::getSupplierNo, keyword)
                    .or().like(PurchaseReturn::getContactName, keyword)
                    .or().like(PurchaseReturn::getContactPhone, keyword)
                    .or().like(PurchaseReturn::getPurchaserName, keyword)
                    .or().like(PurchaseReturn::getDepartmentName, keyword)
                    .or().like(PurchaseReturn::getCreateByName, keyword)
                    .or().like(PurchaseReturn::getPosterName, keyword)
                    .or().like(PurchaseReturn::getWarehouseName, keyword)
                    .or().like(PurchaseReturn::getRemark, keyword)
                    .or().like(PurchaseReturn::getExtText1, keyword)
                    .or().like(PurchaseReturn::getExtText2, keyword)
                    .or().like(PurchaseReturn::getExtText3, keyword));
        }
        if (supplierId != null) {
            wrapper.eq(PurchaseReturn::getSupplierId, supplierId);
        }
        if (orderId != null) {
            wrapper.eq(PurchaseReturn::getPurchaseOrderId, orderId);
        }
        if (warehouseId != null) {
            wrapper.eq(PurchaseReturn::getWarehouseId, warehouseId);
        }
        if (status != null) {
            wrapper.eq(PurchaseReturn::getStatus, status);
        }
        if (settleStatus != null) {
            wrapper.eq(PurchaseReturn::getSettleStatus, settleStatus);
        }
        // 与列表页同口径：导出同样按单据日期 return_date 过滤（非 create_time）
        LocalDate start = parseDate(dateStart);
        LocalDate end = parseDate(dateEnd);
        wrapper.ge(start != null, PurchaseReturn::getReturnDate, start)
                .le(end != null, PurchaseReturn::getReturnDate, end);
        // 导出单独授权：无 doc:export-others 时只导出本人/无归属单据
        applyDocExportScope(wrapper);
        // 无范围条件时全表导出：先 count 拦住超限，避免整表读进内存（阈值 50000，与全站 export 口径一致）
        long exportCount = count(wrapper);
        cn.aiedge.common.utils.BatchIds.requireInLimit(exportCount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) exportCount);
        wrapper.orderByDesc(PurchaseReturn::getCreateTime).orderByDesc(PurchaseReturn::getId);
        return baseMapper.selectList(wrapper);
    }

    /** 宽松解析前端传来的 yyyy-MM-dd；空串/格式非法一律忽略该边界，避免筛选条件整体报错 */
    private LocalDate parseDate(String dateStr) {
        if (dateStr == null || dateStr.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(dateStr);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public List<PurchaseReturn> listBySupplierId(Long supplierId) {
        // 关联单据列表同样受单据归属范围约束（原为注解 SQL 全量返回）
        LambdaQueryWrapper<PurchaseReturn> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseReturn::getSupplierId, supplierId)
                .eq(PurchaseReturn::getDeleted, 0);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseReturn::getCreateTime);
        return list(wrapper);
    }

    @Override
    public List<PurchaseReturn> listByOrderId(Long orderId) {
        LambdaQueryWrapper<PurchaseReturn> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseReturn::getPurchaseOrderId, orderId)
                .eq(PurchaseReturn::getDeleted, 0);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseReturn::getCreateTime);
        return list(wrapper);
    }

    @Override
    public String generateReturnNo() {
        String prefix = "PR";
        String dateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        LambdaQueryWrapper<PurchaseReturn> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(PurchaseReturn::getReturnNo, prefix + dateStr)
                .eq(PurchaseReturn::getDeleted, 0)
                .orderByDesc(PurchaseReturn::getReturnNo)
                .last("LIMIT 1");
        PurchaseReturn last = getOne(wrapper);
        int seq = 1;
        if (last != null) {
            String lastNo = last.getReturnNo();
            seq = Integer.parseInt(lastNo.substring(lastNo.length() - 4)) + 1;
        }
        return prefix + dateStr + String.format("%04d", seq);
    }

    @Override
    public void batchPrint(List<Long> ids, String template) {
        if (ids == null || ids.isEmpty()) {
            throw new RuntimeException("请选择要打印的退货单");
        }
        for (Long id : ids) {
            PurchaseReturn ret = baseMapper.selectById(id);
            if (ret == null) continue;
            int pc = (ret.getPrintCount() != null ? ret.getPrintCount() : 0) + 1;
            PurchaseReturn upd = new PurchaseReturn();
            upd.setId(id);
            upd.setPrintCount(pc);
            baseMapper.updateById(upd);
        }
        log.info("批量打印 {} 条退货单，模板: {}", ids.size(), template);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturn createReturn(PurchaseReturn returnOrder, List<PurchaseReturnItem> items) {
        returnOrder.setReturnNo(generateReturnNo());
        returnOrder.setStatus(ReturnStatus.DRAFT.getCode());
        if (returnOrder.getReturnDate() == null) {
            returnOrder.setReturnDate(LocalDate.now());
        }
        if (returnOrder.getReturnType() == null) {
            returnOrder.setReturnType(1);
        }
        returnOrder.setTotalQuantity(BigDecimal.ZERO);
        returnOrder.setTotalAmount(BigDecimal.ZERO);
        returnOrder.setTaxAmount(BigDecimal.ZERO);
        returnOrder.setTotalAmountWithTax(BigDecimal.ZERO);
        returnOrder.setSettleStatus(0);
        save(returnOrder);
        if (items != null && !items.isEmpty()) {
            for (int i = 0; i < items.size(); i++) {
                PurchaseReturnItem item = items.get(i);
                item.setReturnId(returnOrder.getId());
                item.setLineNo(i + 1);
                item.setTenantId(returnOrder.getTenantId());
                calculateItemAmounts(item);
                returnItemMapper.insert(item);
            }
        }
        calculateTotals(returnOrder.getId());
        return getById(returnOrder.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturn createFromOrder(Long orderId) {
        PurchaseReturn ret = new PurchaseReturn();
        ret.setPurchaseOrderId(orderId);
        ret.setReturnDate(LocalDate.now());
        ret.setReturnType(1);
        fillSourceOrder(ret, orderId);
        return createReturn(ret, null);
    }

    /**
     * 从源采购订单带出「单号 + 供应商」，避免退货单只挂一个 id、主体全空（PUR-BREAK-04）。
     *
     * <p>原实现只写 {@code purchase_order_id}：退货单建出来没有单号、没有供应商，
     * 源单只能靠 id 匹配（而 `PurchaseOrderMapper.xml` 的退货聚合正是 `GROUP BY r.purchase_order_id`
     * —— 只要这个 id 没写对，聚合就永远匹配不上），列表里也带不出往来单位。</p>
     *
     * <p>名称只从**供应商快照**取，不从订单表取 —— 这不是偷懒：{@code PurchaseOrder} 实体
     * **根本没有 supplierName 字段**（DB 列 `erp_purchase_order.supplier_name` 存在，
     * 但实体没有对应属性 ⇒ 任何写入路径都不可能写它，实测 0/11 非空就是这么来的）。
     * 而 `erp_purchase_order_partner_snapshot` 有值（采购列表页正是靠它兜底）。</p>
     */
    private void fillSourceOrder(PurchaseReturn ret, Long orderId) {
        if (orderId == null) {
            return;
        }
        PurchaseOrder order = purchaseOrderMapper.selectById(orderId);
        if (order == null) {
            throw BusinessException.notFound("采购订单不存在: " + orderId);
        }
        ret.setPurchaseOrderNo(order.getOrderNo());
        ret.setSupplierId(order.getSupplierId());

        PurchaseOrderPartnerSnapshot snapshot = partnerSnapshotMapper.selectOne(
                new LambdaQueryWrapper<PurchaseOrderPartnerSnapshot>()
                        .eq(PurchaseOrderPartnerSnapshot::getOrderId, orderId)
                        .last("LIMIT 1"));
        if (snapshot != null) {
            ret.setSupplierName(snapshot.getSupplierName());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturn updateReturn(Long returnId, PurchaseReturn returnOrder, List<PurchaseReturnItem> items) {
        PurchaseReturn existing = getById(returnId);
        if (existing == null) {
            throw new RuntimeException("退货单不存在");
        }
        if (existing.getStatus() != ReturnStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的退货单可以修改");
        }
        // 他人草稿：默认不可改，需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(existing.getCreateBy())) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }
        returnOrder.setId(returnId);
        returnOrder.setReturnNo(existing.getReturnNo());
        returnOrder.setStatus(ReturnStatus.DRAFT.getCode());
        returnOrder.setCreateTime(existing.getCreateTime());
        returnOrder.setCreateBy(existing.getCreateBy());
        updateById(returnOrder);
        if (items != null) {
            List<PurchaseReturnItem> existingItems = getItems(returnId);
            for (PurchaseReturnItem oldItem : existingItems) {
                returnItemMapper.deleteById(oldItem.getId());
            }
            for (int i = 0; i < items.size(); i++) {
                PurchaseReturnItem item = items.get(i);
                item.setId(null);
                item.setReturnId(returnId);
                item.setLineNo(i + 1);
                item.setTenantId(existing.getTenantId());
                calculateItemAmounts(item);
                returnItemMapper.insert(item);
            }
        }
        calculateTotals(returnId);
        return getById(returnId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturn submitForApproval(Long returnId) {
        PurchaseReturn ret = getById(returnId);
        if (ret == null) {
            throw new RuntimeException("退货单不存在");
        }
        if (ret.getStatus() != ReturnStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的退货单可以提交审批");
        }
        // 提交他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(ret.getCreateBy())) {
            throw BusinessException.forbidden("无权提交他人的草稿");
        }
        ret.setStatus(ReturnStatus.PENDING_APPROVAL.getCode());
        ret.setApplyTime(LocalDateTime.now());
        updateById(ret);
        return ret;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturn approve(Long returnId, Long approverId, String note) {
        PurchaseReturn ret = getById(returnId);
        if (ret == null) {
            throw new RuntimeException("退货单不存在");
        }
        if (ret.getStatus() != ReturnStatus.PENDING_APPROVAL.getCode()) {
            throw new RuntimeException("只有待审批状态的退货单可以审批");
        }
        ret.setStatus(ReturnStatus.APPROVED.getCode());
        ret.setApprovedBy(approverId);
        ret.setApprovedTime(LocalDateTime.now());
        ret.setApprovedNote(note);
        updateById(ret);
        return ret;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturn reject(Long returnId, String reason) {
        PurchaseReturn ret = getById(returnId);
        if (ret == null) {
            throw new RuntimeException("退货单不存在");
        }
        if (ret.getStatus() != ReturnStatus.PENDING_APPROVAL.getCode()) {
            throw new RuntimeException("只有待审批状态的退货单可以拒绝");
        }
        ret.setStatus(ReturnStatus.REJECTED.getCode());
        ret.setApprovedNote(reason);
        ret.setRemark(reason);
        updateById(ret);
        return ret;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturn complete(Long returnId) {
        PurchaseReturn ret = getById(returnId);
        if (ret == null) {
            throw new RuntimeException("退货单不存在");
        }
        if (ret.getStatus() != ReturnStatus.APPROVED.getCode()) {
            throw new RuntimeException("只有已审批状态的退货单可以完成出库");
        }
        ret.setStatus(ReturnStatus.COMPLETED.getCode());
        updateById(ret);
        updateStock(returnId);

        // 业财直调：退货出库要冲减应付（负数应付 + 红字凭证 Dr 2202 / Cr 1403）。
        // 此前只减库存不碰应付 → 退货金额永久挂在应付上，应付账款虚增（2026-09-22 审计 P0）。
        // 语义同入库：记账失败不阻断单据（与 PurchaseInboundServiceImpl.confirmWarehouse 一致）。
        BigDecimal payableAmount = ret.getTotalAmountWithTax() != null
                ? ret.getTotalAmountWithTax()
                : (ret.getTotalAmount() != null ? ret.getTotalAmount() : BigDecimal.ZERO);
        if (ret.getSupplierId() != null && payableAmount.compareTo(BigDecimal.ZERO) > 0) {
            try {
                purchaseAccountingService.createPayableReversalOnReturn(
                        ret.getId(), ret.getReturnNo(),
                        String.valueOf(ret.getSupplierId()), ret.getSupplierName(),
                        payableAmount, ret.getReturnDate());
                // 结算状态置为已结算：退货额已被红字应付抵掉，不再挂在待结口径里
                ret.setSettleStatus(2);
                updateById(ret);
            } catch (Exception e) {
                log.error("采购退货自动冲减应付失败，退货单ID={}, 原因={}", returnId, e.getMessage(), e);
            }
        }
        return ret;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturn cancel(Long returnId, String reason) {
        PurchaseReturn ret = getById(returnId);
        if (ret == null) {
            throw new RuntimeException("退货单不存在");
        }
        if (ret.getStatus() == ReturnStatus.COMPLETED.getCode()) {
            throw new RuntimeException("已完成的退货单不能取消");
        }
        ret.setStatus(ReturnStatus.CANCELLED.getCode());
        ret.setRemark(reason);
        updateById(ret);
        return ret;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void calculateTotals(Long returnId) {
        BigDecimal totalQuantity = returnItemMapper.sumReturnQuantityByReturnId(returnId);
        BigDecimal totalAmount = returnItemMapper.sumLineAmountByReturnId(returnId);
        BigDecimal taxAmount = returnItemMapper.sumTaxAmountByReturnId(returnId);
        BigDecimal totalWithTax = returnItemMapper.sumLineTotalByReturnId(returnId);
        PurchaseReturn ret = getById(returnId);
        ret.setTotalQuantity(totalQuantity != null ? totalQuantity : BigDecimal.ZERO);
        ret.setTotalAmount(totalAmount != null ? totalAmount : BigDecimal.ZERO);
        ret.setTaxAmount(taxAmount != null ? taxAmount : BigDecimal.ZERO);
        ret.setTotalAmountWithTax(totalWithTax != null ? totalWithTax : BigDecimal.ZERO);
        // 折后金额默认等于金额，本单金额等于价税合计
        if (ret.getDiscountAmount() == null) {
            ret.setDiscountAmount(ret.getTotalAmount());
        }
        updateById(ret);
    }

    @Override
    public List<PurchaseReturnItem> getItems(Long returnId) {
        return returnItemMapper.selectByReturnId(returnId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturnItem addItem(Long returnId, PurchaseReturnItem item) {
        PurchaseReturn ret = getById(returnId);
        if (ret == null) {
            throw new RuntimeException("退货单不存在");
        }
        if (ret.getStatus() != ReturnStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的退货单可以添加明细");
        }
        List<PurchaseReturnItem> existingItems = getItems(returnId);
        item.setReturnId(returnId);
        item.setLineNo(existingItems.size() + 1);
        item.setTenantId(ret.getTenantId());
        calculateItemAmounts(item);
        returnItemMapper.insert(item);
        calculateTotals(returnId);
        return item;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseReturnItem updateItem(Long itemId, PurchaseReturnItem item) {
        PurchaseReturnItem existing = returnItemMapper.selectById(itemId);
        if (existing == null) {
            throw new RuntimeException("退货明细不存在");
        }
        PurchaseReturn ret = getById(existing.getReturnId());
        if (ret.getStatus() != ReturnStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的退货单可以修改明细");
        }
        item.setId(itemId);
        calculateItemAmounts(item);
        returnItemMapper.updateById(item);
        calculateTotals(existing.getReturnId());
        return returnItemMapper.selectById(itemId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeItem(Long itemId) {
        PurchaseReturnItem item = returnItemMapper.selectById(itemId);
        if (item == null) {
            throw new RuntimeException("退货明细不存在");
        }
        PurchaseReturn ret = getById(item.getReturnId());
        if (ret.getStatus() != ReturnStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的退货单可以删除明细");
        }
        returnItemMapper.deleteById(itemId);
        calculateTotals(item.getReturnId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteReturns(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        for (Long id : ids) {
            PurchaseReturn ret = getById(id);
            if (ret == null) {
                throw BusinessException.notFound("退货单不存在: " + id);
            }
            // 只有草稿可删：已审批/已完成的退货单已经参与库存与应付冲销
            if (!ReturnStatus.DRAFT.getCode().equals(ret.getStatus())) {
                throw BusinessException.badRequest("只有草稿状态的退货单才能删除，当前状态: "
                        + statusDesc(ret.getStatus()));
            }
            // 删除他人草稿等同于修改他人草稿
            if (!docOwnershipGuard.canEditDraft(ret.getCreateBy())) {
                throw BusinessException.forbidden("无权删除他人的草稿");
            }
            // 级联软删明细，避免孤儿明细
            LambdaQueryWrapper<PurchaseReturnItem> wrapper = new LambdaQueryWrapper<>();
            wrapper.eq(PurchaseReturnItem::getReturnId, id);
            returnItemMapper.delete(wrapper);
            removeById(id);
        }
        return true;
    }

    /** 状态码 → 中文描述（删除失败文案用） */
    private String statusDesc(Integer status) {
        if (status == null) {
            return "未知";
        }
        for (ReturnStatus s : ReturnStatus.values()) {
            if (s.getCode().equals(status)) {
                return s.getDesc();
            }
        }
        return "未知(" + status + ")";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStock(Long returnId) {
        PurchaseReturn ret = getById(returnId);
        Long warehouseId = ret.getWarehouseId();
        if (warehouseId == null) {
            throw new RuntimeException("退货单未指定出库仓库，无法回写库存");
        }
        List<PurchaseReturnItem> items = getItems(returnId);
        // 单据内一次预取商品档案，避免逐行 N+1；校验在明细循环内、发事件前完成。
        Map<Long, Product> products = productFeatureValidator.prefetch(
                items.stream().map(PurchaseReturnItem::getProductId).toList());
        for (PurchaseReturnItem item : items) {
            BigDecimal qty = item.getReturnQuantity();
            if (qty != null && qty.compareTo(BigDecimal.ZERO) > 0 && item.getProductId() != null) {
                String batchNo = item.getBatchNo() != null ? item.getBatchNo() : item.getBatchCode();
                productFeatureValidator.validateStockMovement(
                        products.get(item.getProductId()), batchNo,
                        item.getProductionDate(), item.getExpiryDate(), "采购退货");
                // 统一走 WMS 唯一写入口（发事件），不再直写 erp_stock：此前只写 ERP 轨、不动 wms_inventory，
                // 会造成两轨单向漂移（2026-09-20 修复）。库存不足由 WMS 侧抛异常并回滚本事务。
                eventPublisher.publishEvent(new InventoryChangeEvent(
                        InventoryChangeEvent.ChangeType.DECREASE, item.getProductId(), warehouseId, null,
                        // 批次号优先 batchNo，历史数据可能只有 batchCode
                        batchNo, qty,
                        "PURCHASE_RETURN", returnId, item.getId(), ret.getReturnNo(), null, null,
                        // 退货出库：只减数量，不动移动平均单价
                        null, item.getProductionDate(), item.getExpiryDate()));
                log.info("采购退货回写库存(WMS 过账): 退货单ID={}, 产品ID={}, 仓库ID={}, 数量={}",
                        returnId, item.getProductId(), warehouseId, qty);
            }
        }
    }

    private void calculateItemAmounts(PurchaseReturnItem item) {
        BigDecimal quantity = item.getReturnQuantity() != null ? item.getReturnQuantity() : BigDecimal.ZERO;
        BigDecimal unitPrice = item.getUnitPrice() != null ? item.getUnitPrice() : BigDecimal.ZERO;
        BigDecimal lineAmount = quantity.multiply(unitPrice).setScale(2, RoundingMode.HALF_UP);
        item.setLineAmount(lineAmount);
        BigDecimal taxRate = item.getTaxRate() != null ? item.getTaxRate() : BigDecimal.ZERO;
        BigDecimal taxAmount = lineAmount.multiply(taxRate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        item.setTaxAmount(taxAmount);
        // ql361 mtaxedprice 税后单价 = 含税单价；税率按百分数存储
        item.setUnitPriceWithTax(unitPrice.multiply(
                BigDecimal.ONE.add(taxRate.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP)))
                .setScale(4, RoundingMode.HALF_UP));
        BigDecimal unitCost = item.getUnitCost() != null ? item.getUnitCost() : BigDecimal.ZERO;
        item.setCostAmount(quantity.multiply(unitCost).setScale(2, RoundingMode.HALF_UP));
        BigDecimal lineTotal = lineAmount.add(taxAmount);
        item.setLineTotal(lineTotal);
    }
}
