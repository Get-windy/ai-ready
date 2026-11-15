package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.stock.dto.StockAssembleQuery;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockAssemble;
import cn.aiedge.erp.stock.entity.StockAssembleItem;
import cn.aiedge.erp.stock.mapper.StockAssembleItemMapper;
import cn.aiedge.erp.stock.mapper.StockAssembleMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.service.StockAssembleService;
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
public class StockAssembleServiceImpl extends ServiceImpl<StockAssembleMapper, StockAssemble> implements StockAssembleService {

    @Autowired
    private StockAssembleItemMapper stockAssembleItemMapper;

    /** 库存行只读访问（取子件移动加权单价 + 子件出库前数量校验）；写一律走事件通道。 */
    @Autowired
    private StockMapper stockMapper;

    /** 库存变动唯一通道：发布 {@link InventoryChangeEvent}，由 wms 侧监听器过账（含 wms 库位账跟随）。 */
    @Autowired
    private ApplicationEventPublisher applicationEventPublisher;

    /** 商品批次/效期特性校验（子件明细有批次字段，出库前校验）。 */
    @Autowired
    private ProductFeatureValidator productFeatureValidator;

    private String generateAssembleNo() {
        return generateNo();
    }

    @Override
    public String generateNo() {
        String dateStr = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String randomStr = IdUtil.randomUUID().substring(0, 6).toUpperCase();
        return "ZZD-" + dateStr + randomStr;
    }

    @Override
    public Page<StockAssemble> pageList(StockAssembleQuery query) {
        if (query == null) query = new StockAssembleQuery();
        LambdaQueryWrapper<StockAssemble> wrapper = new LambdaQueryWrapper<>();
        String keyword = StrUtil.trimToNull(query.getKeyword());
        if (keyword != null) {
            wrapper.and(w -> w.like(StockAssemble::getAssembleNo, keyword)
                    .or().like(StockAssemble::getProductName, keyword)
                    .or().like(StockAssemble::getHandlerName, keyword));
        }
        wrapper.like(StrUtil.isNotBlank(query.getAssembleNo()), StockAssemble::getAssembleNo, StrUtil.trimToNull(query.getAssembleNo()))
                .like(StrUtil.isNotBlank(query.getProduceUnit()), StockAssemble::getProduceUnit, StrUtil.trimToNull(query.getProduceUnit()))
                .like(StrUtil.isNotBlank(query.getHandlerName()), StockAssemble::getHandlerName, StrUtil.trimToNull(query.getHandlerName()))
                .like(StrUtil.isNotBlank(query.getDeptName()), StockAssemble::getDeptName, StrUtil.trimToNull(query.getDeptName()))
                .like(StrUtil.isNotBlank(query.getCreatorName()), StockAssemble::getCreatorName, StrUtil.trimToNull(query.getCreatorName()))
                .like(StrUtil.isNotBlank(query.getBookkeeperName()), StockAssemble::getBookkeeperName, StrUtil.trimToNull(query.getBookkeeperName()))
                .like(StrUtil.isNotBlank(query.getRemark()), StockAssemble::getRemark, StrUtil.trimToNull(query.getRemark()))
                .eq(query.getInWarehouseId() != null, StockAssemble::getInWarehouseId, query.getInWarehouseId())
                .eq(query.getOutWarehouseId() != null, StockAssemble::getOutWarehouseId, query.getOutWarehouseId())
                .eq(query.getStatus() != null, StockAssemble::getStatus, query.getStatus());
        if (StrUtil.isNotBlank(query.getDateStart())) {
            wrapper.ge(StockAssemble::getAssembleDate, LocalDate.parse(query.getDateStart()).atStartOfDay());
        }
        if (StrUtil.isNotBlank(query.getDateEnd())) {
            wrapper.le(StockAssemble::getAssembleDate, LocalDate.parse(query.getDateEnd()).atTime(LocalTime.MAX));
        }
        wrapper.orderByDesc(StockAssemble::getCreateTime).orderByDesc(StockAssemble::getId);
        return this.page(new Page<>(query.getPageNum(), query.getPageSize()), wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockAssemble createAssemble(StockAssemble assemble, List<StockAssembleItem> items) {
        Long userId = StpUtil.getLoginIdAsLong();
        assemble.setTenantId(1L);
        assemble.setAssembleNo(generateAssembleNo());
        assemble.setStatus(0);
        assemble.setApplicantId(userId);
        String loginName = getLoginName();
        assemble.setApplicantName(loginName);
        if (StrUtil.isBlank(assemble.getCreatorName())) {
            assemble.setCreatorName(loginName);
        }
        assemble.setApplyTime(LocalDateTime.now());
        assemble.setCreateBy(userId);
        assemble.setCreateTime(LocalDateTime.now());
        if (assemble.getAssembleDate() == null) {
            assemble.setAssembleDate(LocalDateTime.now());
        }
        if (assemble.getInWarehouseId() == null) {
            assemble.setInWarehouseId(assemble.getWarehouseId());
        }
        if (assemble.getOutWarehouseId() == null) {
            assemble.setOutWarehouseId(assemble.getWarehouseId());
        }
        this.save(assemble);

        BigDecimal subTotalCost = saveItems(assemble.getId(), items);
        BigDecimal fee = assemble.getAssembleFee() == null ? BigDecimal.ZERO : assemble.getAssembleFee();
        assemble.setSubTotalCost(subTotalCost);
        assemble.setTotalCost(subTotalCost.add(fee));
        assemble.setTotalItems(items == null ? 0 : items.size());
        this.updateById(assemble);

        return assemble;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockAssemble updateAssemble(Long id, StockAssemble assemble, List<StockAssembleItem> items) {
        StockAssemble existing = this.getById(id);
        if (existing == null) {
            throw BusinessException.notFound("组装单不存在");
        }
        if (existing.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的组装单可以修改");
        }
        assemble.setId(id);
        assemble.setTenantId(1L);
        assemble.setAssembleNo(existing.getAssembleNo());
        assemble.setStatus(0);
        assemble.setApplicantId(existing.getApplicantId());
        assemble.setApplicantName(existing.getApplicantName());
        assemble.setApplyTime(existing.getApplyTime());
        assemble.setCreateBy(existing.getCreateBy());
        assemble.setCreateTime(existing.getCreateTime());
        if (assemble.getAssembleDate() == null) {
            assemble.setAssembleDate(existing.getAssembleDate());
        }
        if (assemble.getInWarehouseId() == null) {
            assemble.setInWarehouseId(existing.getInWarehouseId() != null ? existing.getInWarehouseId() : existing.getWarehouseId());
        }
        if (assemble.getOutWarehouseId() == null) {
            assemble.setOutWarehouseId(existing.getOutWarehouseId() != null ? existing.getOutWarehouseId() : existing.getWarehouseId());
        }
        this.updateById(assemble);

        // 重建明细
        stockAssembleItemMapper.delete(
                new LambdaQueryWrapper<StockAssembleItem>().eq(StockAssembleItem::getAssembleId, id)
        );
        BigDecimal subTotalCost = saveItems(id, items);
        BigDecimal fee = assemble.getAssembleFee() == null ? BigDecimal.ZERO : assemble.getAssembleFee();
        assemble.setSubTotalCost(subTotalCost);
        assemble.setTotalCost(subTotalCost.add(fee));
        assemble.setTotalItems(items == null ? 0 : items.size());
        this.updateById(assemble);

        return assemble;
    }

    /**
     * 保存明细并计算子件总成本
     */
    private BigDecimal saveItems(Long assembleId, List<StockAssembleItem> items) {
        if (items == null || items.isEmpty()) {
            return BigDecimal.ZERO;
        }
        BigDecimal subTotalCost = BigDecimal.ZERO;
        for (StockAssembleItem item : items) {
            item.setId(null);
            item.setAssembleId(assembleId);
            item.setTenantId(1L);
            if (item.getQuantity() == null) {
                item.setQuantity(BigDecimal.ONE);
            }
            if (item.getUnitCost() == null) {
                item.setUnitCost(BigDecimal.ZERO);
            }
            item.setCost(item.getQuantity().multiply(item.getUnitCost()));
            item.setCreateTime(LocalDateTime.now());
            stockAssembleItemMapper.insert(item);
            subTotalCost = subTotalCost.add(item.getCost());
        }
        return subTotalCost;
    }

    private String getLoginName() {
        try {
            Object name = StpUtil.getSession().get("name");
            return name != null ? name.toString() : "";
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 取库存行**当时的移动加权单价**；无库存行 / 单价为空 / ≤0 一律返回 null。
     *
     * <p>返回 null 而不是 0：0 是"明确按 0 成本入账"的有效输入，会被 StockService 拿去
     * 参与移动加权，把已算对的均价拉低 —— "拿不到成本"与"成本就是 0"是两回事
     * （语义见 {@link cn.aiedge.common.event.InventoryChangeEvent#unitPrice}）。</p>
     */
    private static BigDecimal movingUnitPrice(Stock stock) {
        if (stock == null || stock.getUnitPrice() == null || stock.getUnitPrice().signum() <= 0) {
            return null;
        }
        return stock.getUnitPrice();
    }

    @Override
    public StockAssemble getItems(Long assembleId) {
        StockAssemble assemble = this.getById(assembleId);
        if (assemble == null) {
            throw BusinessException.notFound("组装单不存在");
        }
        return assemble;
    }

    @Override
    public List<StockAssembleItem> getItemList(Long assembleId) {
        return stockAssembleItemMapper.selectList(
                new LambdaQueryWrapper<StockAssembleItem>()
                        .eq(StockAssembleItem::getAssembleId, assembleId)
                        .orderByAsc(StockAssembleItem::getId)
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockAssemble submitForApproval(Long id) {
        StockAssemble assemble = this.getById(id);
        if (assemble == null) {
            throw BusinessException.notFound("组装单不存在");
        }
        if (assemble.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的组装单可以提交审批");
        }
        assemble.setStatus(1);
        assemble.setUpdateTime(LocalDateTime.now());
        this.updateById(assemble);
        return assemble;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockAssemble approve(Long id, Long approverId, String note) {
        StockAssemble assemble = this.getById(id);
        if (assemble == null) {
            throw BusinessException.notFound("组装单不存在");
        }
        if (assemble.getStatus() != 1) {
            throw BusinessException.badRequest("只有待审批状态的组装单可以审批通过");
        }
        LocalDateTime now = LocalDateTime.now();
        boolean approved = this.update(new LambdaUpdateWrapper<StockAssemble>()
                .eq(StockAssemble::getId, id)
                .eq(StockAssemble::getStatus, 1)
                .set(StockAssemble::getStatus, 2)
                .set(StockAssemble::getApprovedBy, approverId)
                .set(StockAssemble::getApprovedTime, now)
                .set(StockAssemble::getApprovedNote, note)
                .set(StockAssemble::getUpdateTime, now));
        if (!approved) {
            throw BusinessException.badRequest("组装单已被他人审批，请刷新后重试");
        }
        assemble.setStatus(2);
        assemble.setApprovedBy(approverId);
        assemble.setApprovedTime(now);
        assemble.setApprovedNote(note);
        assemble.setUpdateTime(now);
        return assemble;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockAssemble reject(Long id, String reason) {
        StockAssemble assemble = this.getById(id);
        if (assemble == null) {
            throw BusinessException.notFound("组装单不存在");
        }
        if (assemble.getStatus() != 1) {
            throw BusinessException.badRequest("只有待审批状态的组装单可以拒绝");
        }
        LocalDateTime now = LocalDateTime.now();
        boolean rejected = this.update(new LambdaUpdateWrapper<StockAssemble>()
                .eq(StockAssemble::getId, id)
                .eq(StockAssemble::getStatus, 1)
                .set(StockAssemble::getStatus, 4)
                .set(StockAssemble::getApprovedNote, reason)
                .set(StockAssemble::getUpdateTime, now));
        if (!rejected) {
            throw BusinessException.badRequest("组装单已被他人处理，请刷新后重试");
        }
        assemble.setStatus(4);
        assemble.setApprovedNote(reason);
        assemble.setUpdateTime(now);
        return assemble;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockAssemble execute(Long id) {
        StockAssemble assemble = this.getById(id);
        if (assemble == null) {
            throw BusinessException.notFound("组装单不存在");
        }
        if (assemble.getStatus() != 2) {
            throw BusinessException.badRequest("只有已审核状态的组装单可以执行");
        }

        Long userId = StpUtil.getLoginIdAsLong();

        // 原料出库仓库（兼容旧数据：无双仓库时回退到 warehouse_id）
        Long materialWarehouseId = assemble.getOutWarehouseId() != null
                ? assemble.getOutWarehouseId()
                : assemble.getWarehouseId();
        // 成品入库仓库
        Long productWarehouseId = assemble.getInWarehouseId() != null
                ? assemble.getInWarehouseId()
                : assemble.getWarehouseId();

        // 子件出库（原料仓库）：逐条发布 DECREASE 事件，同时累计成品入库成本。
        // 出库不带成本（DECREASE 传 null，出库不重算单价）。
        List<StockAssembleItem> items = getItemList(id);
        // 单据内一次预取商品档案，避免逐行 N+1。
        Map<Long, Product> products = productFeatureValidator.prefetch(
                items.stream().map(StockAssembleItem::getProductId).toList());
        BigDecimal componentCostTotal = BigDecimal.ZERO;
        boolean componentCostKnown = items != null && !items.isEmpty();
        for (StockAssembleItem item : items) {
            Stock stock = stockMapper.selectOne(
                    new LambdaQueryWrapper<Stock>()
                            .eq(Stock::getWarehouseId, materialWarehouseId)
                            .eq(Stock::getProductId, item.getProductId())
            );
            if (stock == null) {
                throw BusinessException.badRequest("子件产品「" + item.getProductName() + "」库存不足，无法执行组装");
            }
            BigDecimal neededQuantity = item.getQuantity();
            if (stock.getQuantity().compareTo(neededQuantity) < 0) {
                throw BusinessException.badRequest("子件产品「" + item.getProductName() + "」库存不足，需要" +
                        neededQuantity + "，当前库存" + stock.getQuantity());
            }
            String batchNo = item.getBatchNo() != null ? item.getBatchNo() : item.getBatchCode();
            // 子件明细有批次/效期字段：正向组装出库按商品特性强校验。
            productFeatureValidator.validateStockMovement(
                    products.get(item.getProductId()), batchNo,
                    item.getProductionDate(), item.getExpiryDate(), "组装出库");
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    InventoryChangeEvent.ChangeType.DECREASE, item.getProductId(), materialWarehouseId, null,
                    batchNo, neededQuantity, "STOCK_ASSEMBLE", id, item.getId(),
                    assemble.getAssembleNo(), userId, null, null,
                    item.getProductionDate(), item.getExpiryDate()));

            // 成品成本累计：Σ(子件数量 × 子件当时移动加权单价)。
            // 任一子件取不到可用单价（无库存行 / 单价为空或 ≤0）⇒ 合计不可确定，
            // 成品成本整体传 null（绝不按 0 参与移动加权，那会把成品均价稀释成错数）。
            BigDecimal subUnitPrice = movingUnitPrice(stock);
            if (subUnitPrice == null) {
                componentCostKnown = false;
            } else {
                componentCostTotal = componentCostTotal.add(neededQuantity.multiply(subUnitPrice));
            }
        }

        // 成品入库（成品仓库）
        BigDecimal outputQty = assemble.getOutputQuantity() != null
                ? assemble.getOutputQuantity()
                : assemble.getAssembleQuantity();
        if (outputQty == null) {
            outputQty = BigDecimal.ONE;
        }
        // 成本口径（审计 A2）：简单组装不增值，这是标准移动加权口径 ——
        // 成品入库单价 = Σ(子件数量 × 子件当时移动加权单价) ÷ 成品数量（子件成本按库存账
        // 的移动加权单价计，不用单据上的子件单价；组装费不摊进存货成本）。
        // 仅当「成品数量 > 0」且「每个子件都取到可用单价」时才成立，否则传 null：
        // 成品数量为 0 无法做除法，任一子件单价缺失则合计不可确定，合计为 0 同属不可确定。
        BigDecimal productUnitPrice = null;
        if (componentCostKnown && outputQty.signum() > 0) {
            productUnitPrice = componentCostTotal.divide(outputQty, 4, RoundingMode.HALF_UP);
            if (productUnitPrice.signum() <= 0) {
                productUnitPrice = null;
            }
        }
        applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                InventoryChangeEvent.ChangeType.INCREASE, assemble.getProductId(), productWarehouseId, null,
                null, outputQty, "STOCK_ASSEMBLE", id,
                // 成品入库是单据级动作（数量取单据 outputQuantity），没有独立明细行 → 传 null
                null, assemble.getAssembleNo(), userId, null, productUnitPrice,
                null, null)); // 组装明细没有批次/效期列，批次台账自动跳过

        // 记账信息
        assemble.setStatus(3);
        assemble.setExecutedBy(userId);
        assemble.setExecutedTime(LocalDateTime.now());
        assemble.setBookkeeperId(userId);
        assemble.setBookkeeperName(getLoginName());
        assemble.setBookkeepingTime(LocalDateTime.now());
        assemble.setUpdateTime(LocalDateTime.now());
        this.updateById(assemble);

        return assemble;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockAssemble cancel(Long id, String reason) {
        StockAssemble assemble = this.getById(id);
        if (assemble == null) {
            throw BusinessException.notFound("组装单不存在");
        }
        if (assemble.getStatus() == 3) {
            throw BusinessException.badRequest("已执行的组装单不能取消");
        }
        assemble.setStatus(5);
        assemble.setCancelReason(reason);
        assemble.setUpdateTime(LocalDateTime.now());
        this.updateById(assemble);
        return assemble;
    }
}
