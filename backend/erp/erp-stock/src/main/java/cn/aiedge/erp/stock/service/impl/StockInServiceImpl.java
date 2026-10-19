package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import org.springframework.context.ApplicationEventPublisher;
import cn.aiedge.erp.stock.dto.StockInItemVO;
import cn.aiedge.erp.stock.dto.StockInQuery;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockIn;
import cn.aiedge.erp.stock.entity.StockInItem;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockInItemMapper;
import cn.aiedge.erp.stock.mapper.StockInMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.service.StockInService;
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
public class StockInServiceImpl extends ServiceImpl<StockInMapper, StockIn> implements StockInService {

    private final StockInItemMapper stockInItemMapper;
    private final ProductMapper productMapper;
    /** 只读联表：可用库存/账面库存按商品×仓库实时展示，不落明细快照。 */
    private final StockMapper stockMapper;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final ProductFeatureValidator productFeatureValidator;

    private static final String NO_PREFIX = "QTRKD-";

    @Override
    public String generateNo() {
        return NO_PREFIX + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** 从查询条件构建单据级过滤 wrapper（按单据/按明细共用） */
    private LambdaQueryWrapper<StockIn> buildDocWrapper(StockInQuery q) {
        LambdaQueryWrapper<StockIn> wrapper = new LambdaQueryWrapper<StockIn>()
                .like(StringUtils.hasText(q.getStockInNo()), StockIn::getStockInNo, q.getStockInNo())
                .like(StringUtils.hasText(q.getPartnerName()), StockIn::getPartnerName, q.getPartnerName())
                .like(StringUtils.hasText(q.getKeyword()), StockIn::getPartnerName, q.getKeyword())
                .like(StringUtils.hasText(q.getHandlerName()), StockIn::getHandlerName, q.getHandlerName())
                .like(StringUtils.hasText(q.getDeptName()), StockIn::getDeptName, q.getDeptName())
                .like(StringUtils.hasText(q.getCreatorName()), StockIn::getCreatorName, q.getCreatorName())
                .like(StringUtils.hasText(q.getBookkeeperName()), StockIn::getBookkeeperName, q.getBookkeeperName())
                .like(StringUtils.hasText(q.getRemark()), StockIn::getRemark, q.getRemark())
                .like(StringUtils.hasText(q.getWarehouseName()), StockIn::getWarehouseName, q.getWarehouseName())
                .eq(q.getWarehouseId() != null, StockIn::getWarehouseId, q.getWarehouseId())
                .eq(q.getStatus() != null, StockIn::getStatus, q.getStatus())
                .orderByDesc(StockIn::getStockInDate)
                .orderByDesc(StockIn::getCreateTime).orderByDesc(StockIn::getId);
        if (StringUtils.hasText(q.getDateStart())) {
            wrapper.ge(StockIn::getStockInDate, LocalDate.parse(q.getDateStart()));
        }
        if (StringUtils.hasText(q.getDateEnd())) {
            wrapper.le(StockIn::getStockInDate, LocalDate.parse(q.getDateEnd()));
        }
        return wrapper;
    }

    @Override
    public Page<StockIn> pageList(StockInQuery query) {
        return this.page(new Page<>(query.getPageNum(), query.getPageSize()), buildDocWrapper(query));
    }

    @Override
    public Page<StockInItemVO> pageDetail(StockInQuery query) {
        // 1. 先取满足单据级过滤的单据ID集合
        LambdaQueryWrapper<StockIn> docWrapper = buildDocWrapper(query);
        docWrapper.select(StockIn::getId);
        List<StockIn> docs = this.list(docWrapper);
        List<Long> docIds = docs.stream().map(StockIn::getId).collect(Collectors.toList());
        if (docIds.isEmpty()) {
            return new Page<>(query.getPageNum(), query.getPageSize(), 0);
        }
        // 命中单据过多直接拒绝：下方按 docIds 一次性 IN 再交给数据库分页，分页语义决定无法拆批；
        // PostgreSQL 的 PreparedStatement 参数上限是 65535，超限会抛 PSQLException
        cn.aiedge.common.utils.BatchIds.requireInLimit(docIds.size());

        // 2. 明细过滤
        LambdaQueryWrapper<StockInItem> itemWrapper = new LambdaQueryWrapper<StockInItem>()
                .in(StockInItem::getStockInId, docIds)
                .like(StringUtils.hasText(query.getProductName()), StockInItem::getProductName, query.getProductName())
                .like(StringUtils.hasText(query.getItemRemark()), StockInItem::getRemark, query.getItemRemark())
                .orderByDesc(StockInItem::getCreateTime).orderByDesc(StockInItem::getId);
        Page<StockInItem> itemPage = stockInItemMapper.selectPage(
                new Page<>(query.getPageNum(), query.getPageSize()), itemWrapper);
        // 口味来自商品主数据，不落明细快照
        fillTaste(itemPage.getRecords());

        // 3. 批量补齐单据级字段
        List<Long> pageDocIds = itemPage.getRecords().stream()
                .map(StockInItem::getStockInId).distinct().collect(Collectors.toList());
        Map<Long, StockIn> docMap = pageDocIds.isEmpty() ? Map.of() :
                this.listByIds(pageDocIds).stream().collect(Collectors.toMap(StockIn::getId, Function.identity()));
        // 可用库存/账面库存：erp_stock 联表实时展示
        fillStock(itemPage.getRecords(), docMap);

        List<StockInItemVO> voList = new ArrayList<>();
        for (StockInItem item : itemPage.getRecords()) {
            StockInItemVO vo = new StockInItemVO();
            BeanUtils.copyProperties(item, vo);
            StockIn doc = docMap.get(item.getStockInId());
            if (doc != null) {
                vo.setStockInDate(doc.getStockInDate());
                vo.setStockInNo(doc.getStockInNo());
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
        Page<StockInItemVO> voPage = new Page<>(query.getPageNum(), query.getPageSize(), itemPage.getTotal());
        voPage.setRecords(voList);
        return voPage;
    }

    @Override
    public StockIn getDetail(Long id) {
        StockIn d = this.getById(id);
        if (d == null) throw BusinessException.notFound("入库单不存在");
        d.setItems(getItems(id));
        return d;
    }

    @Override
    public List<StockInItem> getItems(Long stockInId) {
        List<StockInItem> items = stockInItemMapper.selectList(
                new LambdaQueryWrapper<StockInItem>().eq(StockInItem::getStockInId, stockInId)
                        .orderByAsc(StockInItem::getCreateTime).orderByAsc(StockInItem::getId));
        fillTaste(items);
        StockIn doc = this.getById(stockInId);
        if (doc != null && doc.getWarehouseId() != null) {
            fillStock(items, Map.of(stockInId, doc));
        }
        return items;
    }

    /** 可用库存/账面库存：按商品×仓库读取 erp_stock，明细表不重复落快照。 */
    private void fillStock(List<StockInItem> items, Map<Long, StockIn> docMap) {
        if (items == null || items.isEmpty() || docMap == null || docMap.isEmpty()) return;
        List<Long> productIds = items.stream().map(StockInItem::getProductId)
                .filter(java.util.Objects::nonNull).distinct().collect(Collectors.toList());
        List<Long> warehouseIds = docMap.values().stream().map(StockIn::getWarehouseId)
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
        for (StockInItem it : items) {
            StockIn doc = docMap.get(it.getStockInId());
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
    private void fillTaste(List<StockInItem> items) {
        if (items == null || items.isEmpty()) return;
        List<Long> ids = items.stream().map(StockInItem::getProductId)
                .filter(java.util.Objects::nonNull).distinct().collect(Collectors.toList());
        if (ids.isEmpty()) return;
        Map<Long, String> tasteMap = productMapper.selectByIds(ids).stream()
                .filter(p -> p.getId() != null && p.getTaste() != null)
                .collect(Collectors.toMap(Product::getId, Product::getTaste, (a, b) -> a));
        items.forEach(it -> it.setTaste(tasteMap.get(it.getProductId())));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockIn createStockIn(StockIn stockIn, List<StockInItem> items) {
        Long userId = StpUtil.getLoginIdAsLong();
        stockIn.setId(null);
        stockIn.setStockInNo(generateNo());
        stockIn.setTenantId(1L);
        if (stockIn.getStatus() == null) stockIn.setStatus(0);
        stockIn.setCreateBy(userId);
        stockIn.setCreatorName(String.valueOf(userId));
        stockIn.setCreateTime(LocalDateTime.now());
        fillTotals(stockIn, items);
        this.save(stockIn);
        saveItems(stockIn.getId(), items);
        return stockIn;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockIn updateStockIn(Long id, StockIn stockIn, List<StockInItem> items) {
        StockIn exist = this.getById(id);
        if (exist == null) throw BusinessException.notFound("入库单不存在");
        if (exist.getStatus() != 0) throw BusinessException.badRequest("只有草稿状态的入库单可以修改");
        stockIn.setId(id);
        stockIn.setTenantId(exist.getTenantId());
        if (stockIn.getStockInNo() == null) stockIn.setStockInNo(exist.getStockInNo());
        stockIn.setStatus(0);
        stockIn.setCreateBy(exist.getCreateBy());
        stockIn.setCreateTime(exist.getCreateTime());
        stockIn.setUpdateBy(StpUtil.getLoginIdAsLong());
        fillTotals(stockIn, items);
        this.updateById(stockIn);
        // 重建明细
        stockInItemMapper.delete(new LambdaQueryWrapper<StockInItem>().eq(StockInItem::getStockInId, id));
        saveItems(id, items);
        return stockIn;
    }

    private void fillTotals(StockIn stockIn, List<StockInItem> items) {
        BigDecimal totalQty = BigDecimal.ZERO;
        BigDecimal totalAmt = BigDecimal.ZERO;
        BigDecimal totalWeight = BigDecimal.ZERO;
        BigDecimal totalVolume = BigDecimal.ZERO;
        if (items != null) {
            for (StockInItem item : items) {
                if (item.getAmount() == null && item.getQuantity() != null) {
                    item.setAmount(item.getQuantity().multiply(item.getUnitPrice() != null ? item.getUnitPrice() : BigDecimal.ZERO));
                }
                totalQty = totalQty.add(item.getQuantity() != null ? item.getQuantity() : BigDecimal.ZERO);
                totalAmt = totalAmt.add(item.getAmount() != null ? item.getAmount() : BigDecimal.ZERO);
                totalWeight = totalWeight.add(item.getWeight() != null ? item.getWeight() : BigDecimal.ZERO);
                totalVolume = totalVolume.add(item.getVolume() != null ? item.getVolume() : BigDecimal.ZERO);
            }
        }
        stockIn.setTotalQuantity(totalQty);
        stockIn.setTotalAmount(totalAmt);
        stockIn.setTotalWeight(totalWeight);
        stockIn.setTotalVolume(totalVolume);
        stockIn.setTotalItems(items != null ? items.size() : 0);
    }

    private void saveItems(Long stockInId, List<StockInItem> items) {
        if (items == null) return;
        for (StockInItem item : items) {
            item.setId(null);
            item.setStockInId(stockInId);
            item.setCreateTime(LocalDateTime.now());
            stockInItemMapper.insert(item);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockIn submitForApproval(Long id) {
        StockIn d = getAndCheck(id, 0, "只有草稿状态的入库单可以提交审批");
        d.setStatus(1);
        d.setApplicantId(StpUtil.getLoginIdAsLong());
        d.setApplicantName(StpUtil.getLoginId().toString());
        d.setApplyTime(LocalDateTime.now());
        this.updateById(d);
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockIn approve(Long id, Long approverId, String note) {
        StockIn d = getAndCheck(id, 1, "只有待审批状态的入库单可以审批");
        d.setStatus(2);
        d.setApprovedBy(approverId);
        d.setApprovedTime(LocalDateTime.now());
        d.setApprovedNote(note);
        this.updateById(d);
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockIn reject(Long id, String reason) {
        StockIn d = getAndCheck(id, 1, "只有待审批状态的入库单可以拒绝");
        d.setStatus(4);
        d.setApprovedNote(reason);
        this.updateById(d);
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockIn execute(Long id) {
        // 执行入库：记账，增加库存
        StockIn d = getAndCheck(id, 2, "只有已审核状态的入库单可以入库");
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
        List<StockInItem> items = stockInItemMapper.selectList(new LambdaQueryWrapper<StockInItem>().eq(StockInItem::getStockInId, id));
        if (items != null && d.getWarehouseId() != null) {
            // 单据内一次预取商品档案，避免逐行 N+1；校验放在明细循环内、发事件前，
            // 与单据同一事务：校验失败时状态与库存变动一起回滚。
            Map<Long, Product> products = productFeatureValidator.prefetch(
                    items.stream().map(StockInItem::getProductId).toList());
            for (StockInItem it : items) {
                if (it.getProductId() == null || it.getQuantity() == null || it.getQuantity().signum() <= 0) continue;
                productFeatureValidator.validateStockMovement(
                        products.get(it.getProductId()), it.getBatchCode(),
                        it.getProductionDate(), it.getExpiryDate(), "其他入库");
                applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                        InventoryChangeEvent.ChangeType.INCREASE, it.getProductId(), d.getWarehouseId(), null,
                        it.getBatchCode(), it.getQuantity(), "STOCK_IN", id, it.getId(),
                        d.getStockInNo(), d.getHandlerId(), d.getHandlerName(),
                        // 其他入库同样带成本入层（明细单价），否则这批货在库存账里是 0 成本（审计 A2）
                        it.getUnitPrice(), it.getProductionDate(), it.getExpiryDate()));
            }
        }
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockIn cancel(Long id, String reason) {
        StockIn d = this.getById(id);
        if (d == null) throw BusinessException.notFound("入库单不存在");
        if (d.getStatus() >= 3) throw BusinessException.badRequest("已入库的入库单不能取消");
        d.setStatus(5);
        d.setCancelReason(reason);
        this.updateById(d);
        return d;
    }

    private StockIn getAndCheck(Long id, int expectedStatus, String msg) {
        StockIn d = this.getById(id);
        if (d == null) throw BusinessException.notFound("入库单不存在");
        if (d.getStatus() != expectedStatus) throw BusinessException.badRequest(msg);
        return d;
    }
}
