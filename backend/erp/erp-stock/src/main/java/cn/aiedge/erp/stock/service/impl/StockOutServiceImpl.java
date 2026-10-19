package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import org.springframework.context.ApplicationEventPublisher;
import cn.aiedge.erp.stock.dto.StockOutItemVO;
import cn.aiedge.erp.stock.dto.StockOutQuery;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockOut;
import cn.aiedge.erp.stock.entity.StockOutItem;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.mapper.StockOutItemMapper;
import cn.aiedge.erp.stock.mapper.StockOutMapper;
import cn.aiedge.erp.stock.service.StockOutService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class StockOutServiceImpl extends ServiceImpl<StockOutMapper, StockOut> implements StockOutService {

    private final StockOutItemMapper stockOutItemMapper;
    private final ProductMapper productMapper;
    /** 只读联表：可用库存/账面库存按商品×仓库实时展示，不落明细快照。 */
    private final StockMapper stockMapper;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final ProductFeatureValidator productFeatureValidator;

    private static final String NO_PREFIX = "QTCKD-";

    @Override
    public String generateNo() {
        return NO_PREFIX + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** 从查询条件构建单据级过滤 wrapper（按单据/按明细共用） */
    private LambdaQueryWrapper<StockOut> buildDocWrapper(StockOutQuery q) {
        LambdaQueryWrapper<StockOut> wrapper = new LambdaQueryWrapper<StockOut>()
                .like(StringUtils.hasText(q.getStockOutNo()), StockOut::getStockOutNo, q.getStockOutNo())
                .like(StringUtils.hasText(q.getPartnerName()), StockOut::getPartnerName, q.getPartnerName())
                .like(StringUtils.hasText(q.getKeyword()), StockOut::getPartnerName, q.getKeyword())
                .like(StringUtils.hasText(q.getHandlerName()), StockOut::getHandlerName, q.getHandlerName())
                .like(StringUtils.hasText(q.getDeptName()), StockOut::getDeptName, q.getDeptName())
                .like(StringUtils.hasText(q.getCreatorName()), StockOut::getCreatorName, q.getCreatorName())
                .like(StringUtils.hasText(q.getBookkeeperName()), StockOut::getBookkeeperName, q.getBookkeeperName())
                .like(StringUtils.hasText(q.getRemark()), StockOut::getRemark, q.getRemark())
                .like(StringUtils.hasText(q.getWarehouseName()), StockOut::getWarehouseName, q.getWarehouseName())
                .eq(q.getWarehouseId() != null, StockOut::getWarehouseId, q.getWarehouseId())
                .eq(q.getStatus() != null, StockOut::getStatus, q.getStatus())
                .orderByDesc(StockOut::getStockOutDate)
                .orderByDesc(StockOut::getCreateTime).orderByDesc(StockOut::getId);
        if (StringUtils.hasText(q.getDateStart())) {
            wrapper.ge(StockOut::getStockOutDate, LocalDate.parse(q.getDateStart()));
        }
        if (StringUtils.hasText(q.getDateEnd())) {
            wrapper.le(StockOut::getStockOutDate, LocalDate.parse(q.getDateEnd()));
        }
        return wrapper;
    }

    @Override
    public Page<StockOut> pageList(StockOutQuery query) {
        return this.page(new Page<>(query.getPageNum(), query.getPageSize()), buildDocWrapper(query));
    }

    @Override
    public Page<StockOutItemVO> pageDetail(StockOutQuery query) {
        // 1. 先取满足单据级过滤的单据ID集合
        LambdaQueryWrapper<StockOut> docWrapper = buildDocWrapper(query);
        docWrapper.select(StockOut::getId);
        List<StockOut> docs = this.list(docWrapper);
        List<Long> docIds = docs.stream().map(StockOut::getId).collect(Collectors.toList());
        if (docIds.isEmpty()) {
            return new Page<>(query.getPageNum(), query.getPageSize(), 0);
        }
        // 命中单据过多直接拒绝：下方按 docIds 一次性 IN 再交给数据库分页，分页语义决定无法拆批；
        // PostgreSQL 的 PreparedStatement 参数上限是 65535，超限会抛 PSQLException
        cn.aiedge.common.utils.BatchIds.requireInLimit(docIds.size());

        // 2. 明细过滤
        LambdaQueryWrapper<StockOutItem> itemWrapper = new LambdaQueryWrapper<StockOutItem>()
                .in(StockOutItem::getStockOutId, docIds)
                .like(StringUtils.hasText(query.getProductName()), StockOutItem::getProductName, query.getProductName())
                .like(StringUtils.hasText(query.getItemRemark()), StockOutItem::getRemark, query.getItemRemark())
                .orderByDesc(StockOutItem::getCreateTime).orderByDesc(StockOutItem::getId);
        Page<StockOutItem> itemPage = stockOutItemMapper.selectPage(
                new Page<>(query.getPageNum(), query.getPageSize()), itemWrapper);
        // 口味来自商品主数据，不落明细快照
        fillTaste(itemPage.getRecords());

        // 3. 批量补齐单据级字段
        List<Long> pageDocIds = itemPage.getRecords().stream()
                .map(StockOutItem::getStockOutId).distinct().collect(Collectors.toList());
        Map<Long, StockOut> docMap = pageDocIds.isEmpty() ? Map.of() :
                this.listByIds(pageDocIds).stream().collect(Collectors.toMap(StockOut::getId, Function.identity()));
        // 可用库存/账面库存：erp_stock 联表实时展示
        fillStock(itemPage.getRecords(), docMap);

        List<StockOutItemVO> voList = new ArrayList<>();
        for (StockOutItem item : itemPage.getRecords()) {
            StockOutItemVO vo = new StockOutItemVO();
            BeanUtils.copyProperties(item, vo);
            StockOut doc = docMap.get(item.getStockOutId());
            if (doc != null) {
                vo.setStockOutDate(doc.getStockOutDate());
                vo.setStockOutNo(doc.getStockOutNo());
                vo.setStatus(doc.getStatus());
                vo.setWarehouseId(doc.getWarehouseId());
                vo.setWarehouseName(doc.getWarehouseName());
                vo.setPartnerCode(doc.getPartnerCode());
                vo.setPartnerName(doc.getPartnerName());
                vo.setHandlerName(doc.getHandlerName());
                vo.setDeptName(doc.getDeptName());
                vo.setDocRemark(doc.getRemark());
                vo.setSummary(doc.getSummary());
                vo.setAttachment(doc.getAttachment());
                vo.setBookkeeperName(doc.getBookkeeperName());
                vo.setCreatorName(doc.getCreatorName());
                vo.setBookkeepingTime(doc.getBookkeepingTime());
                vo.setCreateTime(doc.getCreateTime());
                vo.setPrintCount(doc.getPrintCount());
            }
            voList.add(vo);
        }
        Page<StockOutItemVO> voPage = new Page<>(query.getPageNum(), query.getPageSize(), itemPage.getTotal());
        voPage.setRecords(voList);
        return voPage;
    }

    @Override
    public StockOut getDetail(Long id) {
        StockOut d = this.getById(id);
        if (d == null) throw BusinessException.notFound("出库单不存在");
        d.setItems(getItems(id));
        return d;
    }

    @Override
    public List<StockOutItem> getItems(Long stockOutId) {
        List<StockOutItem> items = stockOutItemMapper.selectList(
                new LambdaQueryWrapper<StockOutItem>().eq(StockOutItem::getStockOutId, stockOutId)
                        .orderByAsc(StockOutItem::getCreateTime).orderByAsc(StockOutItem::getId));
        fillTaste(items);
        StockOut doc = this.getById(stockOutId);
        if (doc != null && doc.getWarehouseId() != null) {
            fillStock(items, Map.of(stockOutId, doc));
        }
        return items;
    }

    /** 可用库存/账面库存：按商品×仓库读取 erp_stock，明细表不重复落快照。 */
    private void fillStock(List<StockOutItem> items, Map<Long, StockOut> docMap) {
        if (items == null || items.isEmpty() || docMap == null || docMap.isEmpty()) return;
        List<Long> productIds = items.stream().map(StockOutItem::getProductId)
                .filter(java.util.Objects::nonNull).distinct().collect(Collectors.toList());
        List<Long> warehouseIds = docMap.values().stream().map(StockOut::getWarehouseId)
                .filter(java.util.Objects::nonNull).distinct().collect(Collectors.toList());
        if (productIds.isEmpty() || warehouseIds.isEmpty()) return;
        Map<String, BigDecimal> stockMap = new HashMap<>();
        for (Stock s : stockMapper.selectList(new LambdaQueryWrapper<Stock>()
                .in(Stock::getProductId, productIds)
                .in(Stock::getWarehouseId, warehouseIds))) {
            String key = s.getProductId() + "_" + s.getWarehouseId();
            BigDecimal qty = s.getQuantity() != null ? s.getQuantity() : BigDecimal.ZERO;
            stockMap.merge(key, qty, BigDecimal::add);
        }
        for (StockOutItem it : items) {
            StockOut doc = docMap.get(it.getStockOutId());
            if (doc == null || doc.getWarehouseId() == null) continue;
            BigDecimal qty = stockMap.get(it.getProductId() + "_" + doc.getWarehouseId());
            if (qty != null) {
                it.setAvailableStock(qty);
                it.setAvailableStockConverted(qty);
                it.setBookStock(qty);
            }
        }
    }

    /** 口味来自 erp_product.taste，联表补齐到瞬态字段，避免明细表重复落快照。 */
    private void fillTaste(List<StockOutItem> items) {
        if (items == null || items.isEmpty()) return;
        List<Long> ids = items.stream().map(StockOutItem::getProductId)
                .filter(java.util.Objects::nonNull).distinct().collect(Collectors.toList());
        if (ids.isEmpty()) return;
        Map<Long, String> tasteMap = productMapper.selectByIds(ids).stream()
                .filter(p -> p.getId() != null && p.getTaste() != null)
                .collect(Collectors.toMap(Product::getId, Product::getTaste, (a, b) -> a));
        items.forEach(it -> it.setTaste(tasteMap.get(it.getProductId())));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockOut createStockOut(StockOut stockOut, List<StockOutItem> items) {
        Long userId = StpUtil.getLoginIdAsLong();
        stockOut.setId(null);
        stockOut.setStockOutNo(generateNo());
        stockOut.setTenantId(1L);
        if (stockOut.getStatus() == null) stockOut.setStatus(0);
        stockOut.setCreateBy(userId);
        stockOut.setCreatorName(String.valueOf(userId));
        stockOut.setCreateTime(LocalDateTime.now());
        fillTotals(stockOut, items);
        this.save(stockOut);
        saveItems(stockOut.getId(), items);
        return stockOut;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockOut updateStockOut(Long id, StockOut stockOut, List<StockOutItem> items) {
        StockOut exist = this.getById(id);
        if (exist == null) throw BusinessException.notFound("出库单不存在");
        if (exist.getStatus() != 0) throw BusinessException.badRequest("只有草稿状态的出库单可以修改");
        stockOut.setId(id);
        stockOut.setTenantId(exist.getTenantId());
        if (stockOut.getStockOutNo() == null) stockOut.setStockOutNo(exist.getStockOutNo());
        stockOut.setStatus(0);
        stockOut.setCreateBy(exist.getCreateBy());
        stockOut.setCreateTime(exist.getCreateTime());
        stockOut.setUpdateBy(StpUtil.getLoginIdAsLong());
        fillTotals(stockOut, items);
        this.updateById(stockOut);
        // 重建明细
        stockOutItemMapper.delete(new LambdaQueryWrapper<StockOutItem>().eq(StockOutItem::getStockOutId, id));
        saveItems(id, items);
        return stockOut;
    }

    private void fillTotals(StockOut stockOut, List<StockOutItem> items) {
        BigDecimal totalQty = BigDecimal.ZERO;
        BigDecimal totalAmt = BigDecimal.ZERO;
        BigDecimal totalWeight = BigDecimal.ZERO;
        BigDecimal totalVolume = BigDecimal.ZERO;
        if (items != null) {
            for (StockOutItem item : items) {
                if (item.getAmount() == null && item.getQuantity() != null) {
                    item.setAmount(item.getQuantity().multiply(item.getUnitPrice() != null ? item.getUnitPrice() : BigDecimal.ZERO));
                }
                totalQty = totalQty.add(item.getQuantity() != null ? item.getQuantity() : BigDecimal.ZERO);
                totalAmt = totalAmt.add(item.getAmount() != null ? item.getAmount() : BigDecimal.ZERO);
                totalWeight = totalWeight.add(item.getWeight() != null ? item.getWeight() : BigDecimal.ZERO);
                totalVolume = totalVolume.add(item.getVolume() != null ? item.getVolume() : BigDecimal.ZERO);
            }
        }
        stockOut.setTotalQuantity(totalQty);
        stockOut.setTotalAmount(totalAmt);
        stockOut.setTotalWeight(totalWeight);
        stockOut.setTotalVolume(totalVolume);
        stockOut.setTotalItems(items != null ? items.size() : 0);
    }

    private void saveItems(Long stockOutId, List<StockOutItem> items) {
        if (items == null) return;
        for (StockOutItem item : items) {
            item.setId(null);
            item.setStockOutId(stockOutId);
            item.setCreateTime(LocalDateTime.now());
            stockOutItemMapper.insert(item);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockOut submitForApproval(Long id) {
        StockOut d = getAndCheck(id, 0, "只有草稿状态的出库单可以提交审批");
        d.setStatus(1);
        d.setApplicantId(StpUtil.getLoginIdAsLong());
        d.setApplicantName(StpUtil.getLoginId().toString());
        d.setApplyTime(LocalDateTime.now());
        this.updateById(d);
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockOut approve(Long id, Long approverId, String note) {
        StockOut d = getAndCheck(id, 1, "只有待审批状态的出库单可以审批");
        d.setStatus(2);
        d.setApprovedBy(approverId);
        d.setApprovedTime(LocalDateTime.now());
        d.setApprovedNote(note);
        this.updateById(d);
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockOut reject(Long id, String reason) {
        StockOut d = getAndCheck(id, 1, "只有待审批状态的出库单可以拒绝");
        d.setStatus(4);
        d.setApprovedNote(reason);
        this.updateById(d);
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockOut execute(Long id) {
        // 执行出库：记账，扣减库存
        StockOut d = getAndCheck(id, 2, "只有已审核状态的出库单可以出库");
        d.setStatus(3);
        d.setExecutedBy(StpUtil.getLoginIdAsLong());
        d.setExecutedTime(LocalDateTime.now());
        d.setBookkeeperId(StpUtil.getLoginIdAsLong());
        d.setBookkeeperName(StpUtil.getLoginId().toString());
        d.setBookkeepingTime(LocalDateTime.now());
        this.updateById(d);
        // 库存收敛（2026-10-04 订正）：只发布 InventoryChangeEvent；由 InventoryChangeEventListener
        // 第一步经 StockService 裁决 erp_stock（基础模块，未买 WMS 也走这条路），开通 wms 时第二步派生跟随。
        // ⚠️ 原注释「由 WMS InventoryService 统一过账（唯一写入口）」是 L0 之前的口径，已不成立。
        List<StockOutItem> items = stockOutItemMapper.selectList(new LambdaQueryWrapper<StockOutItem>().eq(StockOutItem::getStockOutId, id));
        if (items != null && d.getWarehouseId() != null) {
            // 单据内一次预取商品档案，避免逐行 N+1；校验在明细循环内、发事件前完成。
            Map<Long, Product> products = productFeatureValidator.prefetch(
                    items.stream().map(StockOutItem::getProductId).toList());
            for (StockOutItem it : items) {
                if (it.getProductId() == null || it.getQuantity() == null || it.getQuantity().signum() <= 0) continue;
                productFeatureValidator.validateStockMovement(
                        products.get(it.getProductId()), it.getBatchCode(),
                        it.getProductionDate(), it.getExpiryDate(), "其他出库");
                applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                        InventoryChangeEvent.ChangeType.DECREASE, it.getProductId(), d.getWarehouseId(), null,
                        it.getBatchCode(), it.getQuantity(), "STOCK_OUT", id, it.getId(),
                        d.getStockOutNo(), d.getHandlerId(), d.getHandlerName(),
                        // 其他出库：只减数量，不参与移动平均重算
                        null, it.getProductionDate(), it.getExpiryDate()));
            }
        }
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockOut cancel(Long id, String reason) {
        StockOut d = this.getById(id);
        if (d == null) throw BusinessException.notFound("出库单不存在");
        if (d.getStatus() >= 3) throw BusinessException.badRequest("已出库的出库单不能取消");
        d.setStatus(5);
        d.setCancelReason(reason);
        this.updateById(d);
        return d;
    }

    private StockOut getAndCheck(Long id, int expectedStatus, String msg) {
        StockOut d = this.getById(id);
        if (d == null) throw BusinessException.notFound("出库单不存在");
        if (d.getStatus() != expectedStatus) throw BusinessException.badRequest(msg);
        return d;
    }
}
