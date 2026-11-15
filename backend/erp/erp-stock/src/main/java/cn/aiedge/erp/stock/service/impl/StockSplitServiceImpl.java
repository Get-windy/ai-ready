package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.stock.dto.StockSplitQuery;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockSplit;
import cn.aiedge.erp.stock.entity.StockSplitItem;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.mapper.StockSplitItemMapper;
import cn.aiedge.erp.stock.mapper.StockSplitMapper;
import cn.aiedge.erp.stock.service.StockSplitService;
import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

@Service
public class StockSplitServiceImpl extends ServiceImpl<StockSplitMapper, StockSplit> implements StockSplitService {

    @Autowired
    private StockSplitItemMapper stockSplitItemMapper;

    /** 库存行只读访问（原品出库前数量校验）；写一律走事件通道。 */
    @Autowired
    private StockMapper stockMapper;

    /** 库存变动唯一通道：发布 {@link InventoryChangeEvent}，由 wms 侧监听器过账（含 wms 库位账跟随）。 */
    @Autowired
    private ApplicationEventPublisher applicationEventPublisher;

    /** 商品批次/效期特性校验（子件明细有批次字段，出/入库均校验）。 */
    @Autowired
    private ProductFeatureValidator productFeatureValidator;

    @Override
    public String generateNo() {
        String dateStr = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String randomStr = IdUtil.randomUUID().substring(0, 6).toUpperCase();
        return "CXD-" + dateStr + randomStr;
    }

    @Override
    public Page<StockSplit> pageList(StockSplitQuery query) {
        if (query == null) query = new StockSplitQuery();
        LambdaQueryWrapper<StockSplit> wrapper = new LambdaQueryWrapper<>();
        String keyword = StrUtil.trimToNull(query.getKeyword());
        if (keyword != null) {
            wrapper.and(w -> w.like(StockSplit::getSplitNo, keyword)
                    .or().like(StockSplit::getProductName, keyword)
                    .or().like(StockSplit::getHandlerName, keyword));
        }
        wrapper.like(StrUtil.isNotBlank(query.getSplitNo()), StockSplit::getSplitNo, StrUtil.trimToNull(query.getSplitNo()))
                .like(StrUtil.isNotBlank(query.getHandlerName()), StockSplit::getHandlerName, StrUtil.trimToNull(query.getHandlerName()))
                .like(StrUtil.isNotBlank(query.getDeptName()), StockSplit::getDeptName, StrUtil.trimToNull(query.getDeptName()))
                .like(StrUtil.isNotBlank(query.getCreatorName()), StockSplit::getCreatorName, StrUtil.trimToNull(query.getCreatorName()))
                .like(StrUtil.isNotBlank(query.getBookkeeperName()), StockSplit::getBookkeeperName, StrUtil.trimToNull(query.getBookkeeperName()))
                .like(StrUtil.isNotBlank(query.getRemark()), StockSplit::getRemark, StrUtil.trimToNull(query.getRemark()))
                .like(StrUtil.isNotBlank(query.getSummary()), StockSplit::getSummary, StrUtil.trimToNull(query.getSummary()))
                .eq(query.getInWarehouseId() != null, StockSplit::getInWarehouseId, query.getInWarehouseId())
                .eq(query.getOutWarehouseId() != null, StockSplit::getOutWarehouseId, query.getOutWarehouseId())
                .eq(query.getStatus() != null, StockSplit::getStatus, query.getStatus());
        if (StrUtil.isNotBlank(query.getDateStart())) {
            wrapper.ge(StockSplit::getSplitDate, LocalDate.parse(query.getDateStart()).atStartOfDay());
        }
        if (StrUtil.isNotBlank(query.getDateEnd())) {
            wrapper.le(StockSplit::getSplitDate, LocalDate.parse(query.getDateEnd()).atTime(LocalTime.MAX));
        }
        wrapper.orderByDesc(StockSplit::getCreateTime).orderByDesc(StockSplit::getId);
        return this.page(new Page<>(query.getPageNum(), query.getPageSize()), wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockSplit createSplit(StockSplit split, List<StockSplitItem> items) {
        Long userId = StpUtil.getLoginIdAsLong();
        split.setTenantId(1L);
        split.setSplitNo(generateNo());
        split.setStatus(0);
        split.setApplicantId(userId);
        String loginName = getLoginName();
        split.setApplicantName(loginName);
        if (StrUtil.isBlank(split.getCreatorName())) {
            split.setCreatorName(loginName);
        }
        split.setApplyTime(LocalDateTime.now());
        split.setCreateBy(userId);
        split.setCreateTime(LocalDateTime.now());
        if (split.getSplitDate() == null) {
            split.setSplitDate(LocalDateTime.now());
        }
        if (split.getInWarehouseId() == null) {
            split.setInWarehouseId(split.getWarehouseId());
        }
        if (split.getOutWarehouseId() == null) {
            split.setOutWarehouseId(split.getWarehouseId());
        }
        this.save(split);

        BigDecimal subTotalCost = saveItems(split.getId(), items);
        BigDecimal totalCost = split.getTotalCost() != null ? split.getTotalCost() : subTotalCost;
        if (split.getOutputTotalCost() == null) {
            split.setOutputTotalCost(totalCost);
        }
        split.setSubTotalCost(subTotalCost);
        split.setTotalCost(totalCost);
        split.setTotalItems(items == null ? 0 : items.size());
        this.updateById(split);
        applyAllocationRatio(items, totalCost);

        return split;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockSplit updateSplit(Long id, StockSplit split, List<StockSplitItem> items) {
        StockSplit existing = this.getById(id);
        if (existing == null) {
            throw BusinessException.notFound("拆分单不存在");
        }
        if (existing.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的拆分单可以修改");
        }
        split.setId(id);
        split.setTenantId(1L);
        split.setSplitNo(existing.getSplitNo());
        split.setStatus(0);
        split.setApplicantId(existing.getApplicantId());
        split.setApplicantName(existing.getApplicantName());
        split.setApplyTime(existing.getApplyTime());
        split.setCreateBy(existing.getCreateBy());
        split.setCreateTime(existing.getCreateTime());
        if (split.getSplitDate() == null) {
            split.setSplitDate(existing.getSplitDate());
        }
        if (split.getInWarehouseId() == null) {
            split.setInWarehouseId(existing.getInWarehouseId() != null ? existing.getInWarehouseId() : existing.getWarehouseId());
        }
        if (split.getOutWarehouseId() == null) {
            split.setOutWarehouseId(existing.getOutWarehouseId() != null ? existing.getOutWarehouseId() : existing.getWarehouseId());
        }
        this.updateById(split);

        // 重建明细
        stockSplitItemMapper.delete(
                new LambdaQueryWrapper<StockSplitItem>().eq(StockSplitItem::getSplitId, id)
        );
        BigDecimal subTotalCost = saveItems(id, items);
        BigDecimal totalCost = split.getTotalCost() != null ? split.getTotalCost() : subTotalCost;
        if (split.getOutputTotalCost() == null) {
            split.setOutputTotalCost(totalCost);
        }
        split.setSubTotalCost(subTotalCost);
        split.setTotalCost(totalCost);
        split.setTotalItems(items == null ? 0 : items.size());
        this.updateById(split);
        applyAllocationRatio(items, totalCost);

        return split;
    }

    /**
     * 保存拆分明细（入库原料），并计算子件总成本
     */
    private BigDecimal saveItems(Long splitId, List<StockSplitItem> items) {
        if (items == null || items.isEmpty()) {
            return BigDecimal.ZERO;
        }
        BigDecimal subTotalCost = BigDecimal.ZERO;
        for (StockSplitItem item : items) {
            item.setId(null);
            item.setSplitId(splitId);
            item.setTenantId(1L);
            if (item.getQuantity() == null) {
                item.setQuantity(BigDecimal.ONE);
            }
            if (item.getUnitCost() == null) {
                item.setUnitCost(BigDecimal.ZERO);
            }
            item.setCost(item.getQuantity().multiply(item.getUnitCost()));
            item.setCreateTime(LocalDateTime.now());
            stockSplitItemMapper.insert(item);
            subTotalCost = subTotalCost.add(item.getCost());
        }
        return subTotalCost;
    }

    /**
     * 按成本占比回填拆分产出原料的分配比例
     */
    private void applyAllocationRatio(List<StockSplitItem> items, BigDecimal totalCost) {
        if (items == null || items.isEmpty() || totalCost == null || totalCost.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        for (StockSplitItem item : items) {
            if (item.getId() == null) {
                continue;
            }
            BigDecimal ratio = item.getCost().divide(totalCost, 4, RoundingMode.HALF_UP);
            item.setAllocationRatio(ratio);
            stockSplitItemMapper.updateById(item);
        }
    }

    private String getLoginName() {
        try {
            Object name = StpUtil.getSession().get("name");
            return name != null ? name.toString() : "";
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public StockSplit getItems(Long splitId) {
        StockSplit split = this.getById(splitId);
        if (split == null) {
            throw BusinessException.notFound("拆分单不存在");
        }
        return split;
    }

    @Override
    public List<StockSplitItem> getItemList(Long splitId) {
        return stockSplitItemMapper.selectList(
                new LambdaQueryWrapper<StockSplitItem>()
                        .eq(StockSplitItem::getSplitId, splitId)
                        .orderByAsc(StockSplitItem::getId)
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockSplit submitForApproval(Long id) {
        StockSplit split = this.getById(id);
        if (split == null) {
            throw BusinessException.notFound("拆分单不存在");
        }
        if (split.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的拆分单可以提交审批");
        }
        split.setStatus(1);
        split.setUpdateTime(LocalDateTime.now());
        this.updateById(split);
        return split;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockSplit approve(Long id, Long approverId, String note) {
        StockSplit split = this.getById(id);
        if (split == null) {
            throw BusinessException.notFound("拆分单不存在");
        }
        if (split.getStatus() != 1) {
            throw BusinessException.badRequest("只有待审批状态的拆分单可以审批通过");
        }
        LocalDateTime now = LocalDateTime.now();
        boolean approved = this.update(new LambdaUpdateWrapper<StockSplit>()
                .eq(StockSplit::getId, id)
                .eq(StockSplit::getStatus, 1)
                .set(StockSplit::getStatus, 2)
                .set(StockSplit::getApprovedBy, approverId)
                .set(StockSplit::getApprovedTime, now)
                .set(StockSplit::getApprovedNote, note)
                .set(StockSplit::getUpdateTime, now));
        if (!approved) {
            throw BusinessException.badRequest("拆分单已被他人审批，请刷新后重试");
        }
        split.setStatus(2);
        split.setApprovedBy(approverId);
        split.setApprovedTime(now);
        split.setApprovedNote(note);
        split.setUpdateTime(now);
        return split;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockSplit reject(Long id, String reason) {
        StockSplit split = this.getById(id);
        if (split == null) {
            throw BusinessException.notFound("拆分单不存在");
        }
        if (split.getStatus() != 1) {
            throw BusinessException.badRequest("只有待审批状态的拆分单可以拒绝");
        }
        LocalDateTime now = LocalDateTime.now();
        boolean rejected = this.update(new LambdaUpdateWrapper<StockSplit>()
                .eq(StockSplit::getId, id)
                .eq(StockSplit::getStatus, 1)
                .set(StockSplit::getStatus, 4)
                .set(StockSplit::getApprovedNote, reason)
                .set(StockSplit::getUpdateTime, now));
        if (!rejected) {
            throw BusinessException.badRequest("拆分单已被他人处理，请刷新后重试");
        }
        split.setStatus(4);
        split.setApprovedNote(reason);
        split.setUpdateTime(now);
        return split;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockSplit execute(Long id) {
        StockSplit split = this.getById(id);
        if (split == null) {
            throw BusinessException.notFound("拆分单不存在");
        }
        if (split.getStatus() != 2) {
            throw BusinessException.badRequest("只有已审核状态的拆分单可以执行");
        }

        Long userId = StpUtil.getLoginIdAsLong();

        // 成品出库仓库（兼容旧数据：无双仓库时回退到 warehouse_id）
        Long productWarehouseId = split.getOutWarehouseId() != null
                ? split.getOutWarehouseId()
                : split.getWarehouseId();
        // 原料入库仓库
        Long materialWarehouseId = split.getInWarehouseId() != null
                ? split.getInWarehouseId()
                : split.getWarehouseId();

        // 原品出库（成品仓库）：只发布 DECREASE 事件，不带成本（出库不重算单价）
        Stock originalStock = stockMapper.selectOne(
                new LambdaQueryWrapper<Stock>()
                        .eq(Stock::getWarehouseId, productWarehouseId)
                        .eq(Stock::getProductId, split.getProductId())
        );
        if (originalStock == null) {
            throw BusinessException.badRequest("产品「" + split.getProductName() + "」库存不足，无法执行拆分");
        }
        BigDecimal neededQuantity = split.getSplitQuantity();
        if (originalStock.getQuantity().compareTo(neededQuantity) < 0) {
            throw BusinessException.badRequest("产品「" + split.getProductName() + "」库存不足，需要" +
                    neededQuantity + "，当前库存" + originalStock.getQuantity());
        }
        applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                InventoryChangeEvent.ChangeType.DECREASE, split.getProductId(), productWarehouseId, null,
                null, neededQuantity, "STOCK_SPLIT", id,
                // 原品出库是单据级动作，没有独立明细行 → 传 null
                null, split.getSplitNo(), userId, null, null,
                null, null)); // 拆分单没有批次/效期列，批次台账自动跳过

        // 各子件入库（原料仓库）：INCREASE 的入库单价 = 「该子件分摊到的成本 ÷ 入库数量」。
        // 分摊口径**沿用本服务既有逻辑**（有 allocationRatio 按比例，否则按数量占比），不另发明一套；
        // 分摊额不可用（总成本或总数量为 0）或分摊额为 0 时传 null，绝不按 0 参与移动加权。
        List<StockSplitItem> items = getItemList(id);
        // 单据内一次预取商品档案，避免逐行 N+1。
        Map<Long, Product> products = productFeatureValidator.prefetch(
                items.stream().map(StockSplitItem::getProductId).toList());
        BigDecimal totalCost = split.getOutputTotalCost() != null ? split.getOutputTotalCost() : BigDecimal.ZERO;
        BigDecimal totalQuantity = items.stream()
                .map(StockSplitItem::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        for (StockSplitItem item : items) {
            BigDecimal addQuantity = item.getQuantity().multiply(neededQuantity);

            // 该子件分摊到的成本（口径与改造前逐字一致，含回填 allocationRatio/cost 的落库副作用）
            BigDecimal allocatedCost = null;
            if (totalCost.compareTo(BigDecimal.ZERO) > 0 && totalQuantity.compareTo(BigDecimal.ZERO) > 0) {
                if (item.getAllocationRatio() != null && item.getAllocationRatio().compareTo(BigDecimal.ZERO) > 0) {
                    allocatedCost = totalCost.multiply(item.getAllocationRatio());
                } else {
                    allocatedCost = totalCost.multiply(item.getQuantity()).divide(totalQuantity, 2, RoundingMode.HALF_UP);
                }
                item.setAllocationRatio(item.getAllocationRatio() != null ? item.getAllocationRatio()
                        : item.getQuantity().divide(totalQuantity, 4, RoundingMode.HALF_UP));
                item.setCost(allocatedCost);
                stockSplitItemMapper.updateById(item);
            }

            // 入库单价 = 分摊到的成本 ÷ 入库数量；入库数量非正或成本不可用（null / ≤0）时传 null
            BigDecimal unitPrice = null;
            if (allocatedCost != null && allocatedCost.signum() > 0 && addQuantity.signum() > 0) {
                unitPrice = allocatedCost.divide(addQuantity, 4, RoundingMode.HALF_UP);
            }
            String batchNo = item.getBatchNo() != null ? item.getBatchNo() : item.getBatchCode();
            // 子件明细有批次/效期字段：正向拆分入库按商品特性强校验。
            productFeatureValidator.validateStockMovement(
                    products.get(item.getProductId()), batchNo,
                    item.getProductionDate(), item.getExpiryDate(), "拆分入库");
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    InventoryChangeEvent.ChangeType.INCREASE, item.getProductId(), materialWarehouseId, null,
                    batchNo, addQuantity, "STOCK_SPLIT", id, item.getId(),
                    split.getSplitNo(), userId, null, unitPrice,
                    item.getProductionDate(), item.getExpiryDate()));
        }

        split.setStatus(3);
        split.setExecutedBy(userId);
        split.setExecutedTime(LocalDateTime.now());
        split.setBookkeeperId(userId);
        split.setBookkeeperName(getLoginName());
        split.setBookkeepingTime(LocalDateTime.now());
        split.setUpdateTime(LocalDateTime.now());
        this.updateById(split);

        return split;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockSplit cancel(Long id, String reason) {
        StockSplit split = this.getById(id);
        if (split == null) {
            throw BusinessException.notFound("拆分单不存在");
        }
        if (split.getStatus() == 3) {
            throw BusinessException.badRequest("已执行的拆分单不能取消");
        }
        split.setStatus(5);
        split.setCancelReason(reason);
        split.setUpdateTime(LocalDateTime.now());
        this.updateById(split);
        return split;
    }
}
