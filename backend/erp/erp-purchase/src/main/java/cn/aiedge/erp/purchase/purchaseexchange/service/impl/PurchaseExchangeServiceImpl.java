package cn.aiedge.erp.purchase.purchaseexchange.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.purchase.purchaseexchange.entity.ExchangeApprovalRecord;
import cn.aiedge.erp.purchase.purchaseexchange.entity.PurchaseExchange;
import cn.aiedge.erp.purchase.purchaseexchange.entity.PurchaseExchangeItem;
import cn.aiedge.erp.purchase.purchaseexchange.mapper.ExchangeApprovalRecordMapper;
import cn.aiedge.erp.purchase.purchaseexchange.mapper.PurchaseExchangeItemMapper;
import cn.aiedge.erp.purchase.purchaseexchange.mapper.PurchaseExchangeMapper;
import cn.aiedge.erp.purchase.purchaseexchange.service.PurchaseExchangeService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
public class PurchaseExchangeServiceImpl extends ServiceImpl<PurchaseExchangeMapper, PurchaseExchange> implements PurchaseExchangeService {

    @Autowired
    private PurchaseExchangeItemMapper purchaseExchangeItemMapper;

    @Autowired
    private ExchangeApprovalRecordMapper exchangeApprovalRecordMapper;

    /** 单据归属权限判定（查看/修改他人草稿等）。 */
    @Autowired
    private DocOwnershipGuard docOwnershipGuard;

    /**
     * 换货完成要双向过账库存：换出发扣减、换入发增加，都走 `InventoryChangeEvent` 这一条唯一入口
     * （与采购入库同一条）；具体落到 WMS 库位账还是 ERP 账由模块门分流。
     */
    @Autowired
    private ApplicationEventPublisher applicationEventPublisher;

    /** 商品批次/效期特性校验（换出/换入均为正向业务动作）。 */
    @Autowired
    private ProductFeatureValidator productFeatureValidator;

    /**
     * 导出归属范围（采购换货单，归属字段为 created_by）。
     *
     * <p>导出比查看更敏感：没有 {@code doc:export-others} 时，导出结果只保留
     * 「无归属（created_by 为空）或本人」的单据 —— 即使具备
     * {@code doc:view-others} / {@code doc:draft:view-others} 也不放宽。
     * 具备导出他人权限时沿用查看范围，不额外放宽到「看都看不到」的单据。</p>
     */
    private void applyDocExportScope(LambdaQueryWrapper<PurchaseExchange> wrapper) {
        if (!docOwnershipGuard.canExportOthers()) {
            Long me = SecurityUtils.getCurrentUserId();
            wrapper.and(w -> {
                // created_by 为空的历史单据按「无归属」放行
                w.isNull(PurchaseExchange::getCreatedBy);
                if (me != null) {
                    w.or().eq(PurchaseExchange::getCreatedBy, me);
                }
            });
            return;
        }
        applyDocOwnershipScope(wrapper);
    }

    @Override
    public Page<PurchaseExchange> pageList(String keyword, Long supplierId, Integer status, Integer exchangeType,
                                           String startDate, String endDate, int pageNum, int pageSize) {
        LambdaQueryWrapper<PurchaseExchange> wrapper = new LambdaQueryWrapper<>();
        applyBaseFilters(wrapper, keyword, supplierId, status, exchangeType, startDate, endDate);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseExchange::getCreateTime).orderByDesc(PurchaseExchange::getId);
        return this.page(new Page<>(pageNum, pageSize), wrapper);
    }

    /**
     * 单据归属范围（采购换货单，归属字段为 created_by）。
     *
     * <p>默认只看自己经手/无归属（历史数据）的单据：他人草稿需要
     * {@code doc:draft:view-others}，他人非草稿需要 {@code doc:view-others}。
     * 两种权限都具备时不追加任何条件。</p>
     */
    private void applyDocOwnershipScope(LambdaQueryWrapper<PurchaseExchange> wrapper) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            return;
        }
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            // created_by 为空的历史单据按「无归属」放行，避免权限上线后存量单据全部消失
            w.isNull(PurchaseExchange::getCreatedBy);
            if (me != null) {
                w.or().eq(PurchaseExchange::getCreatedBy, me);
            }
            if (viewOthersDraft) {
                w.or().eq(PurchaseExchange::getStatus, 0);
            }
            if (viewOthers) {
                w.or().ne(PurchaseExchange::getStatus, 0);
            }
        });
    }

    @Override
    public Page<PurchaseExchange> pageListExtended(Map<String, Object> params, int pageNum, int pageSize) {
        LambdaQueryWrapper<PurchaseExchange> wrapper = new LambdaQueryWrapper<>();

        String keyword = getStr(params, "keyword");
        Long supplierId = getLong(params, "supplierId");
        Integer status = getInt(params, "status");
        Integer exchangeType = getInt(params, "exchangeType");
        String startDate = getStr(params, "startDate");
        String endDate = getStr(params, "endDate");
        String exchangeNo = getStr(params, "exchangeNo");
        String supplierName = getStr(params, "supplierName");
        String handlerName = getStr(params, "handlerName");
        String deptName = getStr(params, "deptName");
        String creatorName = getStr(params, "creatorName");
        String bookkeeperName = getStr(params, "bookkeeperName");
        String inWarehouseName = getStr(params, "inWarehouseName");
        String outWarehouseName = getStr(params, "outWarehouseName");
        String remark = getStr(params, "remark");
        String settleStatus = getStr(params, "settleStatus");

        Long inWarehouseId = getLong(params, "inWarehouseId");
        Long outWarehouseId = getLong(params, "outWarehouseId");
        Long handlerId = getLong(params, "handlerId");

        // 组合关键词：单号/供应商/经手人等
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(PurchaseExchange::getExchangeNo, keyword)
                    .or().like(PurchaseExchange::getSupplierName, keyword)
                    .or().like(PurchaseExchange::getHandlerName, keyword));
        }
        wrapper.like(exchangeNo != null && !exchangeNo.isEmpty(), PurchaseExchange::getExchangeNo, exchangeNo)
                .like(supplierName != null && !supplierName.isEmpty(), PurchaseExchange::getSupplierName, supplierName)
                .like(handlerName != null && !handlerName.isEmpty(), PurchaseExchange::getHandlerName, handlerName)
                .like(deptName != null && !deptName.isEmpty(), PurchaseExchange::getDeptName, deptName)
                .like(creatorName != null && !creatorName.isEmpty(), PurchaseExchange::getCreatedByName, creatorName)
                .like(bookkeeperName != null && !bookkeeperName.isEmpty(), PurchaseExchange::getBookkeeperName, bookkeeperName)
                .like(inWarehouseName != null && !inWarehouseName.isEmpty(), PurchaseExchange::getInWarehouseName, inWarehouseName)
                .like(outWarehouseName != null && !outWarehouseName.isEmpty(), PurchaseExchange::getOutWarehouseName, outWarehouseName)
                .like(remark != null && !remark.isEmpty(), PurchaseExchange::getRemark, remark)
                .eq(settleStatus != null && !settleStatus.isEmpty(), PurchaseExchange::getSettleStatus, settleStatus)
                .eq(supplierId != null, PurchaseExchange::getSupplierId, supplierId)
                .eq(inWarehouseId != null, PurchaseExchange::getInWarehouseId, inWarehouseId)
                .eq(outWarehouseId != null, PurchaseExchange::getOutWarehouseId, outWarehouseId)
                .eq(handlerId != null, PurchaseExchange::getHandlerId, handlerId)
                .eq(status != null, PurchaseExchange::getStatus, status)
                .eq(exchangeType != null, PurchaseExchange::getExchangeType, exchangeType);

        applyDateRange(wrapper, startDate, endDate);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseExchange::getCreateTime).orderByDesc(PurchaseExchange::getId);
        return this.page(new Page<>(pageNum, pageSize), wrapper);
    }

    private void applyBaseFilters(LambdaQueryWrapper<PurchaseExchange> wrapper, String keyword, Long supplierId,
                                  Integer status, Integer exchangeType, String startDate, String endDate) {
        wrapper.like(keyword != null, PurchaseExchange::getExchangeNo, keyword)
                .eq(supplierId != null, PurchaseExchange::getSupplierId, supplierId)
                .eq(status != null, PurchaseExchange::getStatus, status)
                .eq(exchangeType != null, PurchaseExchange::getExchangeType, exchangeType);
        applyDateRange(wrapper, startDate, endDate);
    }

    private void applyDateRange(LambdaQueryWrapper<PurchaseExchange> wrapper, String startDate, String endDate) {
        LocalDate start = parseDate(startDate);
        LocalDate end = parseDate(endDate);
        wrapper.ge(start != null, PurchaseExchange::getExchangeDate, start)
                .le(end != null, PurchaseExchange::getExchangeDate, end);
    }

    private LocalDate parseDate(String dateStr) {
        if (dateStr == null || dateStr.isEmpty()) return null;
        try {
            return LocalDate.parse(dateStr);
        } catch (Exception e) {
            return null;
        }
    }

    private String getStr(Map<String, Object> params, String key) {
        Object v = params.get(key);
        return v == null ? null : v.toString();
    }

    private Long getLong(Map<String, Object> params, String key) {
        Object v = params.get(key);
        if (v == null || v.toString().isEmpty()) return null;
        try { return Long.valueOf(v.toString()); } catch (Exception e) { return null; }
    }

    private Integer getInt(Map<String, Object> params, String key) {
        Object v = params.get(key);
        if (v == null || v.toString().isEmpty()) return null;
        try { return Integer.valueOf(v.toString()); } catch (Exception e) { return null; }
    }

    @Override
    public List<PurchaseExchange> exportList(String keyword, Long supplierId, Integer status, Integer exchangeType,
                                             String startDate, String endDate) {
        // 基础导出权：没有 doc:export 连自己的单据也不能导出
        if (!docOwnershipGuard.canExportBasic()) {
            throw BusinessException.forbidden("无权导出单据");
        }
        LambdaQueryWrapper<PurchaseExchange> wrapper = new LambdaQueryWrapper<>();
        applyBaseFilters(wrapper, keyword, supplierId, status, exchangeType, startDate, endDate);
        // 导出单独授权：无 doc:export-others 时只导出本人/无归属单据
        applyDocExportScope(wrapper);
        // 无范围条件时全表导出：先 count 拦住超限，避免整表读进内存（阈值 50000，与全站 export 口径一致）
        long exportCount = count(wrapper);
        cn.aiedge.common.utils.BatchIds.requireInLimit(exportCount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) exportCount);
        wrapper.orderByDesc(PurchaseExchange::getCreateTime).orderByDesc(PurchaseExchange::getId);
        return this.baseMapper.selectList(wrapper);
    }

    @Override
    public String generateExchangeNo() {
        String prefix = "CGHD";
        String dateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        LambdaQueryWrapper<PurchaseExchange> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(PurchaseExchange::getExchangeNo, prefix + "-" + dateStr)
                .eq(PurchaseExchange::getDeleted, 0)
                .orderByDesc(PurchaseExchange::getExchangeNo)
                .last("LIMIT 1");
        PurchaseExchange last = getOne(wrapper);
        int seq = 1;
        if (last != null && last.getExchangeNo() != null) {
            String lastNo = last.getExchangeNo();
            String tail = lastNo.substring(lastNo.lastIndexOf('-') + 1);
            try {
                seq = Integer.parseInt(tail) + 1;
            } catch (NumberFormatException ignored) {
                seq = 1;
            }
        }
        return prefix + "-" + dateStr + "-" + String.format("%03d", seq);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseExchange createExchange(PurchaseExchange exchange, List<PurchaseExchangeItem> items) {
        Long loginId = currentLoginId();
        String loginName = currentLoginName();

        // 租户取会话，不能写死：写死 1 会让租户 2 新建的单据落成租户 1（自己查不到、还污染别人）
        exchange.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());
        exchange.setExchangeNo(generateExchangeNo());
        exchange.setStatus(0);
        exchange.setCreatedBy(loginId);
        exchange.setCreatedByName(loginName);
        exchange.setCreateTime(LocalDateTime.now());
        exchange.setUpdateTime(LocalDateTime.now());
        this.save(exchange);

        persistItems(exchange, items);

        calculateTotals(exchange.getId());
        return this.getById(exchange.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseExchange updateExchange(Long id, PurchaseExchange exchange, List<PurchaseExchangeItem> items) {
        PurchaseExchange existing = this.getById(id);
        if (existing == null) {
            throw BusinessException.notFound("换货单不存在");
        }
        if (existing.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的换货单可以修改");
        }
        // 他人草稿：默认不可改，需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(existing.getCreatedBy())) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }

        exchange.setId(id);
        // 保持原租户；兜底也走会话租户而非写死 1
        exchange.setTenantId(existing.getTenantId() != null
                ? existing.getTenantId() : MyBatisPlusConfig.getCurrentTenantIdValue());
        exchange.setCreatedBy(existing.getCreatedBy());
        exchange.setCreatedByName(existing.getCreatedByName());
        exchange.setExchangeNo(existing.getExchangeNo());
        exchange.setCreateTime(existing.getCreateTime());
        exchange.setUpdateTime(LocalDateTime.now());
        this.updateById(exchange);

        // 删除并重建明细
        purchaseExchangeItemMapper.delete(
                new LambdaQueryWrapper<PurchaseExchangeItem>()
                        .eq(PurchaseExchangeItem::getExchangeId, id)
        );
        persistItems(exchange, items);

        calculateTotals(id);
        return this.getById(id);
    }

    private void persistItems(PurchaseExchange exchange, List<PurchaseExchangeItem> items) {
        if (items == null || items.isEmpty()) return;
        int line = 1;
        for (PurchaseExchangeItem item : items) {
            item.setId(null);
            item.setExchangeId(exchange.getId());
            item.setTenantId(exchange.getTenantId() != null
                    ? exchange.getTenantId() : MyBatisPlusConfig.getCurrentTenantIdValue());
            item.setWarehouseType(item.getWarehouseType() == null ? 1 : item.getWarehouseType());
            item.setCreateTime(LocalDateTime.now());
            item.setUpdateTime(LocalDateTime.now());
            purchaseExchangeItemMapper.insert(item);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseExchange submitForApproval(Long id) {
        PurchaseExchange exchange = this.getById(id);
        if (exchange == null) {
            throw BusinessException.notFound("换货单不存在");
        }
        if (exchange.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的换货单可以提交审批");
        }
        // 提交他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(exchange.getCreatedBy())) {
            throw BusinessException.forbidden("无权提交他人的草稿");
        }

        exchange.setStatus(1);
        exchange.setUpdateTime(LocalDateTime.now());
        this.updateById(exchange);

        saveApprovalRecord(id, "submit", "提交审批", null);
        return exchange;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseExchange approve(Long id, Long approverId, String approvedByName, String remark) {
        PurchaseExchange exchange = this.getById(id);
        if (exchange == null) {
            throw BusinessException.notFound("换货单不存在");
        }
        if (exchange.getStatus() != 1) {
            throw BusinessException.badRequest("只有待审批状态的换货单可以审批");
        }

        LocalDateTime now = LocalDateTime.now();
        boolean approved = this.update(new LambdaUpdateWrapper<PurchaseExchange>()
                .eq(PurchaseExchange::getId, id)
                .eq(PurchaseExchange::getStatus, 1)
                .set(PurchaseExchange::getStatus, 2)
                .set(PurchaseExchange::getApprovedBy, approverId)
                .set(PurchaseExchange::getApprovedByName, approvedByName)
                .set(PurchaseExchange::getApprovedTime, now)
                .set(PurchaseExchange::getUpdateTime, now));
        if (!approved) {
            throw BusinessException.badRequest("换货单已被他人审批，请刷新后重试");
        }
        exchange.setStatus(2);
        exchange.setApprovedBy(approverId);
        exchange.setApprovedByName(approvedByName);
        exchange.setApprovedTime(now);
        exchange.setUpdateTime(now);

        saveApprovalRecord(id, "approve", "审批通过", remark);
        return exchange;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseExchange reject(Long id, String remark) {
        PurchaseExchange exchange = this.getById(id);
        if (exchange == null) {
            throw BusinessException.notFound("换货单不存在");
        }
        if (exchange.getStatus() != 1) {
            throw BusinessException.badRequest("只有待审批状态的换货单可以拒绝");
        }

        LocalDateTime now = LocalDateTime.now();
        boolean rejected = this.update(new LambdaUpdateWrapper<PurchaseExchange>()
                .eq(PurchaseExchange::getId, id)
                .eq(PurchaseExchange::getStatus, 1)
                .set(PurchaseExchange::getStatus, 5)
                .set(PurchaseExchange::getUpdateTime, now));
        if (!rejected) {
            throw BusinessException.badRequest("换货单已被他人处理，请刷新后重试");
        }
        exchange.setStatus(5);
        exchange.setUpdateTime(now);

        saveApprovalRecord(id, "reject", "审批拒绝", remark);
        return exchange;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseExchange cancel(Long id, String reason) {
        PurchaseExchange exchange = this.getById(id);
        if (exchange == null) {
            throw BusinessException.notFound("换货单不存在");
        }
        if (exchange.getStatus() == 6) {
            throw BusinessException.badRequest("换货单已取消");
        }
        // 已完成的换货单不能取消：换出/换入两侧库存都已过账、应付也已冲销
        // （原先只挡「已取消」，已完成的单据照样能被改成取消态）
        if (exchange.getStatus() == 4) {
            throw BusinessException.badRequest("已完成的换货单不能取消");
        }

        exchange.setStatus(6);
        exchange.setRemark(reason);
        exchange.setUpdateTime(LocalDateTime.now());
        this.updateById(exchange);

        saveApprovalRecord(id, "cancel", "取消换货单", reason);
        return exchange;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseExchange complete(Long id) {
        PurchaseExchange exchange = this.getById(id);
        if (exchange == null) {
            throw BusinessException.notFound("换货单不存在");
        }
        if (exchange.getStatus() != 2) {
            throw BusinessException.badRequest("只有已审批状态的换货单可以完成");
        }

        exchange.setStatus(4);
        exchange.setCompletedTime(LocalDateTime.now());
        exchange.setUpdateTime(LocalDateTime.now());
        this.updateById(exchange);

        // 换货的本质是「一出一进」，两边的库存都必须动。
        // 此前 complete() 只置状态、全类没有任何库存调用 → 换货对库存零影响（2026-09-22 审计 P0）。
        postInventoryChanges(exchange);

        saveApprovalRecord(id, "complete", "完成换货", null);
        return exchange;
    }

    /**
     * 换货完成时的库存双向过账：换出行（warehouseType=2）扣减、换入行（warehouseType=1）增加。
     *
     * <p>走 {@link InventoryChangeEvent} 交 WMS {@code InventoryService} 统一过账 ——
     * 与采购入库/退货同一条唯一写入口，ERP 侧不直写 {@code erp_stock}。</p>
     *
     * <p>仓库或商品缺失时**显式抛错**而不是静默跳过：静默跳过正是本次审计要根治的
     * 「单据完成但账实不动」形态。</p>
     */
    private void postInventoryChanges(PurchaseExchange exchange) {
        Long inWarehouseId = exchange.getInWarehouseId();
        Long outWarehouseId = exchange.getOutWarehouseId();
        String exchangeNo = exchange.getExchangeNo();
        List<PurchaseExchangeItem> items = getItems(exchange.getId());
        // 单据内一次预取商品档案，避免逐行 N+1；校验在明细循环内、发事件前完成。
        Map<Long, Product> products = productFeatureValidator.prefetch(
                items.stream().map(PurchaseExchangeItem::getProductId).toList());

        for (PurchaseExchangeItem item : items) {
            BigDecimal qty = qty(item);
            if (qty.compareTo(BigDecimal.ZERO) <= 0 || item.getProductId() == null) {
                continue;
            }
            boolean isOut = item.getWarehouseType() != null && item.getWarehouseType() == 2;
            Long warehouseId = isOut ? outWarehouseId : inWarehouseId;
            if (warehouseId == null) {
                throw BusinessException.badRequest((isOut ? "换出" : "换入") + "仓库未指定，无法完成换货");
            }
            productFeatureValidator.validateStockMovement(
                    products.get(item.getProductId()), item.getBatchBarcode(),
                    item.getProductionDate(), item.getExpiryDate(),
                    isOut ? "采购换货换出" : "采购换货换入");
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    isOut ? InventoryChangeEvent.ChangeType.DECREASE : InventoryChangeEvent.ChangeType.INCREASE,
                    item.getProductId(), warehouseId, null,
                    item.getBatchBarcode(), qty,
                    isOut ? "PURCHASE_EXCHANGE_OUT" : "PURCHASE_EXCHANGE_IN",
                    exchange.getId(), item.getId(), exchangeNo, null, null,
                    // 换入按明细单价入层；换出只减数量、不参与成本重算（审计 A2）
                    isOut ? null : item.getUnitPrice(),
                    item.getProductionDate(), item.getExpiryDate()));
            log.info("采购换货库存过账({}): 换货单={}, 商品ID={}, 仓库ID={}, 数量={}",
                    isOut ? "换出" : "换入", exchangeNo, item.getProductId(), warehouseId, qty);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void print(Long id) {
        PurchaseExchange exchange = this.getById(id);
        if (exchange == null) {
            throw BusinessException.notFound("换货单不存在");
        }
        int count = exchange.getPrintCount() == null ? 0 : exchange.getPrintCount();
        exchange.setPrintCount(count + 1);
        exchange.setUpdateTime(LocalDateTime.now());
        this.updateById(exchange);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void batchPrint(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        for (Long id : ids) {
            print(id);
        }
    }

    @Override
    public List<PurchaseExchangeItem> getItems(Long exchangeId) {
        return purchaseExchangeItemMapper.selectList(
                new LambdaQueryWrapper<PurchaseExchangeItem>()
                        .eq(PurchaseExchangeItem::getExchangeId, exchangeId)
                        .orderByAsc(PurchaseExchangeItem::getId)
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteExchange(Long id) {
        PurchaseExchange exchange = this.getById(id);
        if (exchange == null) {
            throw BusinessException.notFound("换货单不存在");
        }
        // 只有草稿可删：已提交/已审批/已完成的换货单参与库存与应付，删除即账实不符
        if (!Integer.valueOf(0).equals(exchange.getStatus())) {
            throw BusinessException.badRequest(
                    "只有草稿状态的换货单才能删除，当前状态: " + statusDesc(exchange.getStatus()));
        }
        // 删除他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(exchange.getCreatedBy())) {
            throw BusinessException.forbidden("无权删除他人的草稿");
        }
        // 级联软删明细（草稿态不会有审批记录，审批记录无需处理）
        purchaseExchangeItemMapper.delete(new LambdaQueryWrapper<PurchaseExchangeItem>()
                .eq(PurchaseExchangeItem::getExchangeId, id));
        removeById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteExchanges(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        for (Long id : ids) {
            deleteExchange(id);
        }
        return true;
    }

    /** 状态码 → 中文描述（删除失败文案用） */
    private String statusDesc(Integer status) {
        if (status == null) {
            return "未知";
        }
        switch (status) {
            case 0: return "草稿";
            case 1: return "待审批";
            case 2: return "已审批";
            case 4: return "已完成";
            case 5: return "已驳回";
            case 6: return "已取消";
            default: return "未知(" + status + ")";
        }
    }

    @Override
    public List<ExchangeApprovalRecord> getApprovalRecords(Long exchangeId) {
        return exchangeApprovalRecordMapper.selectList(
                new LambdaQueryWrapper<ExchangeApprovalRecord>()
                        .eq(ExchangeApprovalRecord::getExchangeId, exchangeId)
                        .orderByAsc(ExchangeApprovalRecord::getId)
        );
    }

    @Override
    public Map<String, Object> getTracking(Long exchangeId) {
        PurchaseExchange exchange = this.getById(exchangeId);
        if (exchange == null) {
            throw BusinessException.notFound("换货单不存在");
        }

        List<PurchaseExchangeItem> items = getItems(exchangeId);
        List<ExchangeApprovalRecord> records = getApprovalRecords(exchangeId);

        List<Map<String, Object>> timeline = new ArrayList<>();

        Map<String, Object> createEvent = new LinkedHashMap<>();
        createEvent.put("time", exchange.getCreateTime());
        createEvent.put("title", "创建换货单");
        createEvent.put("content", "换货单 " + exchange.getExchangeNo() + " 已创建");
        createEvent.put("status", "success");
        timeline.add(createEvent);

        for (ExchangeApprovalRecord record : records) {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("time", record.getCreateTime());
            event.put("title", record.getActionName());
            event.put("content", record.getRemark() != null ? record.getRemark() : "");
            String status = "processing";
            if ("approve".equals(record.getAction()) || "complete".equals(record.getAction())) {
                status = "success";
            } else if ("reject".equals(record.getAction()) || "cancel".equals(record.getAction())) {
                status = "error";
            }
            event.put("status", status);
            timeline.add(event);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exchange", exchange);
        result.put("items", items);
        result.put("approvalRecords", records);
        result.put("timeline", timeline);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public void calculateTotals(Long exchangeId) {
        List<PurchaseExchangeItem> items = getItems(exchangeId);

        List<PurchaseExchangeItem> inItems = items.stream()
                .filter(i -> i.getWarehouseType() == null || i.getWarehouseType() == 1)
                .collect(Collectors.toList());
        List<PurchaseExchangeItem> outItems = items.stream()
                .filter(i -> i.getWarehouseType() != null && i.getWarehouseType() == 2)
                .collect(Collectors.toList());

        BigDecimal inQty = inItems.stream().map(this::qty).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal outQty = outItems.stream().map(this::qty).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal productAmount = items.stream().map(this::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal discountAmount = items.stream().map(this::discountAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalWeight = items.stream().map(this::weight).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalVolume = items.stream().map(this::volume).reduce(BigDecimal.ZERO, BigDecimal::add);

        PurchaseExchange exchange = this.getById(exchangeId);
        if (exchange == null) return;
        exchange.setInQuantityTotal(inQty);
        exchange.setOutQuantityTotal(outQty);
        exchange.setProductAmount(productAmount);
        exchange.setDiscountAmount(discountAmount);
        exchange.setTotalAmount(discountAmount);
        exchange.setTotalWeight(totalWeight);
        exchange.setTotalVolume(totalVolume);
        exchange.setUpdateTime(LocalDateTime.now());
        this.updateById(exchange);
    }

    private BigDecimal qty(PurchaseExchangeItem i) {
        return i.getQuantity() != null ? i.getQuantity() : BigDecimal.ZERO;
    }

    private BigDecimal amount(PurchaseExchangeItem i) {
        return i.getAmount() != null ? i.getAmount() : BigDecimal.ZERO;
    }

    private BigDecimal discountAmount(PurchaseExchangeItem i) {
        return i.getDiscountAmount() != null ? i.getDiscountAmount() : BigDecimal.ZERO;
    }

    private BigDecimal weight(PurchaseExchangeItem i) {
        return i.getWeight() != null ? i.getWeight() : BigDecimal.ZERO;
    }

    private BigDecimal volume(PurchaseExchangeItem i) {
        return i.getVolume() != null ? i.getVolume() : BigDecimal.ZERO;
    }

    private void saveApprovalRecord(Long exchangeId, String action, String actionName, String remark) {
        ExchangeApprovalRecord record = new ExchangeApprovalRecord();
        record.setExchangeId(exchangeId);
        record.setAction(action);
        record.setActionName(actionName);
        record.setOperatorId(currentLoginId());
        record.setOperatorName(currentLoginName());
        record.setRemark(remark);
        record.setCreateTime(LocalDateTime.now());
        exchangeApprovalRecordMapper.insert(record);
    }

    /** 无会话时返回 null，避免匿名调用抛异常 */
    private Long currentLoginId() {
        try {
            return StpUtil.getLoginIdAsLong();
        } catch (Exception e) {
            return null;
        }
    }

    private String currentLoginName() {
        try {
            return StpUtil.getLoginIdAsString();
        } catch (Exception e) {
            return "系统";
        }
    }
}
