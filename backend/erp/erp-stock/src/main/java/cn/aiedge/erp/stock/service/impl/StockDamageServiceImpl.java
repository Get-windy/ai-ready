package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.service.BatchLedgerService;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.stock.dto.StockDamageItemVO;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.dto.StockDamageQuery;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockDamage;
import cn.aiedge.erp.stock.entity.StockDamageItem;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockDamageItemMapper;
import cn.aiedge.erp.stock.mapper.StockDamageMapper;
import cn.aiedge.erp.stock.service.StockDamageService;
import cn.aiedge.erp.stock.service.StockService;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class StockDamageServiceImpl extends ServiceImpl<StockDamageMapper, StockDamage> implements StockDamageService {

    private final StockDamageItemMapper damageItemMapper;
    private final ProductMapper productMapper;
    private final StockService stockService;
    /** 批次台账：报损走 StockService 直连（不经库存事件），必须在这里单独接上批次维度。 */
    private final BatchLedgerService batchLedgerService;
    /** 商品批次/效期特性校验（正向报损出库）。 */
    private final ProductFeatureValidator productFeatureValidator;

    private static final String NO_PREFIX = "BSD-";

    @Override
    public String generateNo() {
        return NO_PREFIX + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** 从查询条件构建单据级过滤 wrapper（按单据/按明细共用） */
    private LambdaQueryWrapper<StockDamage> buildDocWrapper(StockDamageQuery q) {
        LambdaQueryWrapper<StockDamage> wrapper = new LambdaQueryWrapper<StockDamage>()
                .like(StringUtils.hasText(q.getDamageNo()), StockDamage::getDamageNo, q.getDamageNo())
                .like(StringUtils.hasText(q.getKeyword()), StockDamage::getDamageNo, q.getKeyword())
                .like(StringUtils.hasText(q.getHandlerName()), StockDamage::getHandlerName, q.getHandlerName())
                .like(StringUtils.hasText(q.getDeptName()), StockDamage::getDeptName, q.getDeptName())
                .like(StringUtils.hasText(q.getCreatorName()), StockDamage::getCreatorName, q.getCreatorName())
                .like(StringUtils.hasText(q.getBookkeeperName()), StockDamage::getBookkeeperName, q.getBookkeeperName())
                .like(StringUtils.hasText(q.getRemark()), StockDamage::getRemark, q.getRemark())
                .like(StringUtils.hasText(q.getWarehouseName()), StockDamage::getWarehouseName, q.getWarehouseName())
                .eq(q.getWarehouseId() != null, StockDamage::getWarehouseId, q.getWarehouseId())
                .eq(q.getStatus() != null, StockDamage::getStatus, q.getStatus())
                .eq(q.getDamageCause() != null, StockDamage::getDamageCause, q.getDamageCause())
                .orderByDesc(StockDamage::getDamageDate)
                .orderByDesc(StockDamage::getCreateTime).orderByDesc(StockDamage::getId);
        if (StringUtils.hasText(q.getDateStart())) {
            wrapper.ge(StockDamage::getDamageDate, LocalDate.parse(q.getDateStart()));
        }
        if (StringUtils.hasText(q.getDateEnd())) {
            wrapper.le(StockDamage::getDamageDate, LocalDate.parse(q.getDateEnd()));
        }
        return wrapper;
    }

    @Override
    public Page<StockDamage> pageList(StockDamageQuery query) {
        return this.page(new Page<>(query.getPageNum(), query.getPageSize()), buildDocWrapper(query));
    }

    @Override
    public Page<StockDamageItemVO> pageDetail(StockDamageQuery query) {
        // 1. 先取满足单据级过滤的单据ID集合
        LambdaQueryWrapper<StockDamage> docWrapper = buildDocWrapper(query);
        docWrapper.select(StockDamage::getId);
        List<StockDamage> docs = this.list(docWrapper);
        List<Long> docIds = docs.stream().map(StockDamage::getId).collect(Collectors.toList());
        if (docIds.isEmpty()) {
            return new Page<>(query.getPageNum(), query.getPageSize(), 0);
        }
        // 命中单据过多直接拒绝：下方按 docIds 一次性 IN 再交给数据库分页，分页语义决定无法拆批；
        // PostgreSQL 的 PreparedStatement 参数上限是 65535，超限会抛 PSQLException
        cn.aiedge.common.utils.BatchIds.requireInLimit(docIds.size());

        // 2. 明细过滤
        LambdaQueryWrapper<StockDamageItem> itemWrapper = new LambdaQueryWrapper<StockDamageItem>()
                .in(StockDamageItem::getDamageId, docIds)
                .like(StringUtils.hasText(query.getProductName()), StockDamageItem::getProductName, query.getProductName())
                .like(StringUtils.hasText(query.getItemRemark()), StockDamageItem::getRemark, query.getItemRemark())
                .orderByDesc(StockDamageItem::getCreateTime).orderByDesc(StockDamageItem::getId);
        Page<StockDamageItem> itemPage = damageItemMapper.selectPage(
                new Page<>(query.getPageNum(), query.getPageSize()), itemWrapper);
        // 口味来自商品主数据，不落明细快照
        fillTaste(itemPage.getRecords());

        // 3. 批量补齐单据级字段
        List<Long> pageDocIds = itemPage.getRecords().stream()
                .map(StockDamageItem::getDamageId).distinct().collect(Collectors.toList());
        Map<Long, StockDamage> docMap = pageDocIds.isEmpty() ? Map.of() :
                this.listByIds(pageDocIds).stream().collect(Collectors.toMap(StockDamage::getId, Function.identity()));

        List<StockDamageItemVO> voList = new ArrayList<>();
        for (StockDamageItem item : itemPage.getRecords()) {
            StockDamageItemVO vo = new StockDamageItemVO();
            BeanUtils.copyProperties(item, vo);
            StockDamage doc = docMap.get(item.getDamageId());
            if (doc != null) {
                vo.setDamageDate(doc.getDamageDate());
                vo.setDamageNo(doc.getDamageNo());
                vo.setStatus(doc.getStatus());
                vo.setWarehouseId(doc.getWarehouseId());
                vo.setWarehouseName(doc.getWarehouseName());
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
        Page<StockDamageItemVO> voPage = new Page<>(query.getPageNum(), query.getPageSize(), itemPage.getTotal());
        voPage.setRecords(voList);
        return voPage;
    }

    @Override
    public StockDamage getDetail(Long id) {
        StockDamage d = this.getById(id);
        if (d == null) throw BusinessException.notFound("报损单不存在");
        d.setItems(getItems(id));
        return d;
    }

    @Override
    public List<StockDamageItem> getItems(Long damageId) {
        List<StockDamageItem> items = damageItemMapper.selectList(
                new LambdaQueryWrapper<StockDamageItem>().eq(StockDamageItem::getDamageId, damageId)
                        .orderByAsc(StockDamageItem::getCreateTime).orderByAsc(StockDamageItem::getId));
        fillTaste(items);
        return items;
    }

    /** 口味来自 erp_product.taste，联表补齐到瞬态字段，避免明细表重复落快照。 */
    private void fillTaste(List<StockDamageItem> items) {
        if (items == null || items.isEmpty()) return;
        List<Long> ids = items.stream().map(StockDamageItem::getProductId)
                .filter(java.util.Objects::nonNull).distinct().collect(Collectors.toList());
        if (ids.isEmpty()) return;
        Map<Long, String> tasteMap = productMapper.selectByIds(ids).stream()
                .filter(p -> p.getId() != null && p.getTaste() != null)
                .collect(Collectors.toMap(Product::getId, Product::getTaste, (a, b) -> a));
        items.forEach(it -> it.setTaste(tasteMap.get(it.getProductId())));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockDamage createStockDamage(StockDamage damage, List<StockDamageItem> items) {
        Long userId = StpUtil.getLoginIdAsLong();
        damage.setId(null);
        damage.setDamageNo(generateNo());
        damage.setTenantId(1L);
        if (damage.getStatus() == null) damage.setStatus(0);
        damage.setCreateBy(userId);
        if (damage.getCreatorName() == null) damage.setCreatorName(String.valueOf(userId));
        damage.setCreateTime(LocalDateTime.now());
        fillTotals(damage, items);
        this.save(damage);
        saveItems(damage.getId(), items);
        return damage;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockDamage updateStockDamage(Long id, StockDamage damage, List<StockDamageItem> items) {
        StockDamage exist = this.getById(id);
        if (exist == null) throw BusinessException.notFound("报损单不存在");
        if (exist.getStatus() != 0) throw BusinessException.badRequest("只有草稿状态的报损单可以修改");
        damage.setId(id);
        damage.setTenantId(exist.getTenantId());
        if (damage.getDamageNo() == null) damage.setDamageNo(exist.getDamageNo());
        damage.setStatus(0);
        damage.setCreateBy(exist.getCreateBy());
        damage.setCreateTime(exist.getCreateTime());
        damage.setUpdateBy(StpUtil.getLoginIdAsLong());
        fillTotals(damage, items);
        this.updateById(damage);
        // 重建明细
        damageItemMapper.delete(new LambdaQueryWrapper<StockDamageItem>().eq(StockDamageItem::getDamageId, id));
        saveItems(id, items);
        return damage;
    }

    private void fillTotals(StockDamage damage, List<StockDamageItem> items) {
        BigDecimal totalQty = BigDecimal.ZERO;
        BigDecimal totalAmt = BigDecimal.ZERO;
        BigDecimal totalWeight = BigDecimal.ZERO;
        BigDecimal totalVolume = BigDecimal.ZERO;
        if (items != null) {
            for (StockDamageItem item : items) {
                if (item.getAmount() == null && item.getQuantity() != null) {
                    item.setAmount(item.getQuantity().multiply(item.getUnitCost() != null ? item.getUnitCost() : BigDecimal.ZERO));
                }
                totalQty = totalQty.add(item.getQuantity() != null ? item.getQuantity() : BigDecimal.ZERO);
                totalAmt = totalAmt.add(item.getAmount() != null ? item.getAmount() : BigDecimal.ZERO);
                totalWeight = totalWeight.add(item.getWeight() != null ? item.getWeight() : BigDecimal.ZERO);
                totalVolume = totalVolume.add(item.getVolume() != null ? item.getVolume() : BigDecimal.ZERO);
            }
        }
        damage.setTotalQuantity(totalQty);
        damage.setTotalAmount(totalAmt);
        damage.setTotalWeight(totalWeight);
        damage.setTotalVolume(totalVolume);
        damage.setTotalItems(items != null ? items.size() : 0);
    }

    private void saveItems(Long damageId, List<StockDamageItem> items) {
        if (items == null) return;
        for (StockDamageItem item : items) {
            item.setId(null);
            item.setDamageId(damageId);
            item.setTenantId(1L);
            item.setCreateTime(LocalDateTime.now());
            damageItemMapper.insert(item);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)

    public StockDamage execute(Long id) {
        // 记帐（出库生效）：草稿 → 已记账，按批次扣减库存（报损出库）
        StockDamage d = getAndCheck(id, 0, "只有草稿状态的报损单可以记帐");
        List<StockDamageItem> items = getItems(id);
        if (items != null) {
            // 单据内一次预取商品档案，避免逐行 N+1；校验在明细循环内、写库存前完成。
            Map<Long, Product> products = productFeatureValidator.prefetch(
                    items.stream().map(StockDamageItem::getProductId).toList());
            for (StockDamageItem item : items) {
                if (item.getQuantity() == null || item.getQuantity().signum() <= 0) continue;
                Stock move = new Stock();
                move.setProductId(item.getProductId());
                move.setWarehouseId(d.getWarehouseId());
                move.setQuantity(item.getQuantity());
                String batchNo = item.getBatchCode() != null ? item.getBatchCode() : item.getBatchNo();
                productFeatureValidator.validateStockMovement(
                        products.get(item.getProductId()), batchNo,
                        item.getProductionDate(), item.getExpiryDate(), "报损出库");
                move.setBatchNo(batchNo);
                // 来源上下文：让 erp_stock_log 的流水能按报损单号回溯
                if (!stockService.recordStockOut(move, new cn.aiedge.erp.stock.service.StockService.StockChangeContext(
                        "STOCK_DAMAGE", d.getId(), item.getId(), d.getDamageNo(), null, null, null))) {
                    throw BusinessException.badRequest("报损出库失败（库存不足），商品：" + item.getProductName());
                }
                // 批次台账：仓库级账已扣减，同事务扣减批次可用量（批次不存在时该方法只记 warning 跳过）
                batchLedgerService.applyOutbound(new BatchLedgerService.Entry(
                        item.getProductId(), d.getWarehouseId(), null, batchNo, item.getQuantity(),
                        item.getProductionDate(), item.getExpiryDate(),
                        "STOCK_DAMAGE", d.getId(), item.getId(), d.getDamageNo(), null, null));
            }
        }
        d.setStatus(1);
        d.setBookkeeperId(StpUtil.getLoginIdAsLong());
        d.setBookkeeperName(StpUtil.getLoginId().toString());
        d.setBookkeepingTime(LocalDateTime.now());
        d.setExecutedBy(StpUtil.getLoginIdAsLong());
        d.setExecutedTime(LocalDateTime.now());
        this.updateById(d);
        return d;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockDamage cancel(Long id, String reason) {
        StockDamage d = getAndCheck(id, 0, "只有草稿状态的报损单可以作废");
        d.setStatus(2);
        d.setCancelReason(reason);
        this.updateById(d);
        return d;
    }

    private StockDamage getAndCheck(Long id, int expectedStatus, String msg) {
        StockDamage d = this.getById(id);
        if (d == null) throw BusinessException.notFound("报损单不存在");
        if (d.getStatus() != expectedStatus) throw BusinessException.badRequest(msg);
        return d;
    }
}
