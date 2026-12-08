package cn.aiedge.erp.sale.outbound.service.impl;

import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.batchsn.service.SerialCaptureCommand;
import cn.aiedge.erp.batchsn.service.SerialCaptureService;
import cn.aiedge.common.event.SaleOutboundReleasedEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.erp.party.service.PartyCreditService;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.entity.SaleOrderItem;
import cn.aiedge.erp.sale.mapper.SaleOrderItemMapper;
import cn.aiedge.erp.sale.mapper.SaleOrderMapper;
import cn.aiedge.erp.sale.outbound.dto.SaleOutboundQueryDTO;
import cn.aiedge.erp.sale.outbound.entity.SaleOutbound;
import cn.aiedge.erp.sale.outbound.entity.SaleOutboundItem;
import cn.aiedge.erp.sale.outbound.enums.OutboundStatus;
import cn.aiedge.erp.sale.outbound.mapper.SaleOutboundItemMapper;
import cn.aiedge.erp.sale.outbound.mapper.SaleOutboundMapper;
import cn.aiedge.erp.sale.outbound.service.SaleOutboundService;
import cn.aiedge.erp.sale.service.ISaleOrderService;
import cn.aiedge.erp.sale.service.integration.SalesAccountingService;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.ProductCategory;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.service.ProductCategoryService;
import cn.aiedge.erp.stock.service.StockService;
import cn.aiedge.erp.stock.service.UnitConversionRateResolver;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SaleOutboundServiceImpl extends ServiceImpl<SaleOutboundMapper, SaleOutbound> implements SaleOutboundService {

    private final SaleOutboundItemMapper outboundItemMapper;
    private final ISaleOrderService saleOrderService;
    private final SaleOrderItemMapper saleOrderItemMapper;
    private final SaleOrderMapper saleOrderMapper;
    private final StockService stockService;
    /** 批量回填库存快照用（避免逐行 getStockDetail 的 N+1） */
    private final StockMapper stockMapper;
    /** 审计 D1：服务端唯一取价入口（替代从未装载规则的 PriceEngineService） */
    private final PricingService pricingService;
    /** 信用归属 ERP（erp-partner）：入参 outbound.getCustomerId() 就是往来单位 ID，ID 域一致 */
    private final PartyCreditService partyCreditService;
    private final SalesAccountingService salesAccountingService;
    private final ProductMapper productMapper;
    private final ProductCategoryService productCategoryService;
    /** 换算率快照解析器（审计 A7）：出库行建单/改单时把当时的档案换算率写死 */
    private final UnitConversionRateResolver unitConversionRateResolver;
    /** 出库单发号走库内号段（行锁原子递增），见 {@link #generateOutboundNo()}。 */
    private final BizNumberGeneratorService bizNumberGeneratorService;
    /**
     * 库存变动的**唯一入口是事件**（`InventoryChangeEvent`）：本类只发布请求，不写 `erp_stock`。
     * 事件由 `InventoryChangeEventListener` 按**固定两步**处理（2026-10-02 用户裁定后改的口径）：
     * ① 先写 `erp_stock`（唯一裁决者，不足即拒单）；② 若租户开通 `wms`，再让 WMS 库位账
     * 按 ERP 派生跟随（跟不上只记 ERROR，**不阻断**单据）。原先"按模块门二选一"的写法已废。
     * 口径见 `InventoryChangeEvent` 与 `InventoryChangeEventListener` 的类注释。
     */
    private final ApplicationEventPublisher applicationEventPublisher;
    /** 商品批次/效期特性校验（正向出库；取消回冲不校验）。 */
    private final ProductFeatureValidator productFeatureValidator;

    /** 单据归属权限（默认只看自己经手/无归属的历史单据）。 */
    private final DocOwnershipGuard docOwnershipGuard;

    /**
     * 序列号采集（销售出库校验/核销）。
     *
     * <p>只在正向过账 {@code postOutbound} 时调用；取消/回冲 {@code reverseStock}
     * 刻意不处理序列号（保持现状），避免因序列号已核销导致历史单据无法取消。</p>
     */
    private final SerialCaptureService serialCaptureService;

    @Override
    public SaleOutbound getByOutboundNo(String outboundNo) {
        LambdaQueryWrapper<SaleOutbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SaleOutbound::getOutboundNo, outboundNo)
                .eq(SaleOutbound::getDeleted, 0);
        applyDocOwnershipScope(wrapper);
        return getOne(wrapper);
    }

    /**
     * 单据归属范围（销售出库单）。
     *
     * <p>默认只看自己经手/无归属（历史数据）的单据：他人草稿需要
     * {@code doc:draft:view-others}，他人非草稿需要 {@code doc:view-others}。</p>
     */
    private void applyDocOwnershipScope(LambdaQueryWrapper<SaleOutbound> wrapper) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            return;
        }
        Long me = SecurityUtils.getCurrentUserId();
        Integer draft = OutboundStatus.DRAFT.getCode();
        wrapper.and(w -> {
            // create_by 为空的历史单据按「无归属」放行，避免权限上线后存量单据全部消失
            w.isNull(SaleOutbound::getCreateBy);
            if (me != null) {
                w.or().eq(SaleOutbound::getCreateBy, me);
            }
            if (viewOthersDraft) {
                w.or().eq(SaleOutbound::getStatus, draft);
            }
            if (viewOthers) {
                w.or().ne(SaleOutbound::getStatus, draft);
            }
        });
    }

    /**
     * 导出范围（销售出库单）：没有 {@code doc:export-others} 时，导出文件只包含
     * 本人经手或 {@code create_by} 为空的历史单据。
     *
     * <p>与查看范围是 AND 关系：查看他人单据的权限不能替代导出授权。</p>
     */
    private void applyDocExportScope(LambdaQueryWrapper<SaleOutbound> wrapper) {
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            w.isNull(SaleOutbound::getCreateBy);
            if (me != null) {
                w.or().eq(SaleOutbound::getCreateBy, me);
            }
        });
    }

    /** 详情入口：无查看权时拒绝（列表已过滤，详情仍需独立校验，防止直连 ID 越权）。 */
    @Override
    public SaleOutbound getDetail(Long id) {
        SaleOutbound outbound = getById(id);
        if (outbound == null) {
            return null;
        }
        boolean draft = OutboundStatus.DRAFT.getCode().equals(outbound.getStatus());
        if (!docOwnershipGuard.canViewDoc(outbound.getCreateBy(), draft)) {
            throw BusinessException.forbidden("无权查看他人的单据");
        }
        return outbound;
    }

    @Override
    public Page<SaleOutbound> pageList(SaleOutboundQueryDTO query) {
        LambdaQueryWrapper<SaleOutbound> wrapper = buildDocWrapper(query);
        wrapper.orderByDesc(SaleOutbound::getCreateTime).orderByDesc(SaleOutbound::getId);
        return page(new Page<>(query.getPageNum(), query.getPageSize()), wrapper);
    }

    /**
     * 构建单据级查询条件（对标文档「按单据」40 项查询条件 + 按明细 Tab 的单据维度条件）。
     * <p>单一实现点：按单据分页 / 按明细分页 / 导出 均复用本方法，避免条件漂移。</p>
     */
    private LambdaQueryWrapper<SaleOutbound> buildDocWrapper(SaleOutboundQueryDTO q) {
        LambdaQueryWrapper<SaleOutbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SaleOutbound::getDeleted, 0);
        // 单据归属：列表 / 按明细分页 / 导出统一复用本条件，避免口径漂移
        applyDocOwnershipScope(wrapper);
        if (q == null) {
            return wrapper;
        }
        // 1 日期
        if (StringUtils.isNotBlank(q.getDateStart())) {
            wrapper.ge(SaleOutbound::getOutboundDate, LocalDate.parse(q.getDateStart()));
        }
        if (StringUtils.isNotBlank(q.getDateEnd())) {
            wrapper.le(SaleOutbound::getOutboundDate, LocalDate.parse(q.getDateEnd()));
        }
        // 2 单据编号
        if (StringUtils.isNotBlank(q.getOutboundNo())) {
            wrapper.like(SaleOutbound::getOutboundNo, q.getOutboundNo());
        }
        // 3 客户
        if (q.getCustomerId() != null) {
            wrapper.eq(SaleOutbound::getCustomerId, q.getCustomerId());
        }
        if (StringUtils.isNotBlank(q.getCustomerName())) {
            wrapper.like(SaleOutbound::getCustomerName, q.getCustomerName());
        }
        // 4 经手人 / 5 部门 / 6 仓库
        if (q.getSalesPersonId() != null) {
            wrapper.eq(SaleOutbound::getSalesPersonId, q.getSalesPersonId());
        }
        if (StringUtils.isNotBlank(q.getSalesPersonName())) {
            wrapper.like(SaleOutbound::getSalesPersonName, q.getSalesPersonName());
        }
        if (StringUtils.isNotBlank(q.getDepartmentName())) {
            wrapper.like(SaleOutbound::getDepartmentName, q.getDepartmentName());
        }
        if (q.getWarehouseId() != null) {
            wrapper.eq(SaleOutbound::getWarehouseId, q.getWarehouseId());
        }
        if (StringUtils.isNotBlank(q.getWarehouseName())) {
            wrapper.like(SaleOutbound::getWarehouseName, q.getWarehouseName());
        }
        // 7 单据状态 / 8 结算状态 / 9 结款方式
        if (q.getStatus() != null) {
            wrapper.eq(SaleOutbound::getStatus, q.getStatus());
        }
        if (StringUtils.isNotBlank(q.getSettlementStatus())) {
            wrapper.eq(SaleOutbound::getSettlementStatus, q.getSettlementStatus());
        }
        if (StringUtils.isNotBlank(q.getSettlementMethod())) {
            wrapper.eq(SaleOutbound::getSettlementMethod, q.getSettlementMethod());
        }
        // 10 来源订单
        if (StringUtils.isNotBlank(q.getSourceOrder())) {
            wrapper.like(SaleOutbound::getOrderNo, q.getSourceOrder());
        }
        // 11-13 备注/摘要
        if (StringUtils.isNotBlank(q.getRemark())) {
            wrapper.like(SaleOutbound::getRemark, q.getRemark());
        }
        if (StringUtils.isNotBlank(q.getBuyerRemark())) {
            wrapper.like(SaleOutbound::getBuyerRemark, q.getBuyerRemark());
        }
        if (StringUtils.isNotBlank(q.getSummary())) {
            wrapper.like(SaleOutbound::getSummary, q.getSummary());
        }
        // 14-16 制单人/审核人/记账人
        if (StringUtils.isNotBlank(q.getCreatorName())) {
            wrapper.like(SaleOutbound::getCreatorName, q.getCreatorName());
        }
        if (StringUtils.isNotBlank(q.getAuditorName())) {
            wrapper.like(SaleOutbound::getAuditorName, q.getAuditorName());
        }
        if (StringUtils.isNotBlank(q.getBookkeeperName())) {
            wrapper.like(SaleOutbound::getBookkeeperName, q.getBookkeeperName());
        }
        // 17-21 表头自定义字段
        if (q.getExtNum1() != null) {
            wrapper.eq(SaleOutbound::getExtNum1, q.getExtNum1());
        }
        if (q.getExtNum2() != null) {
            wrapper.eq(SaleOutbound::getExtNum2, q.getExtNum2());
        }
        if (StringUtils.isNotBlank(q.getExtText1())) {
            wrapper.like(SaleOutbound::getExtText1, q.getExtText1());
        }
        if (StringUtils.isNotBlank(q.getExtText2())) {
            wrapper.like(SaleOutbound::getExtText2, q.getExtText2());
        }
        if (StringUtils.isNotBlank(q.getExtText3())) {
            wrapper.like(SaleOutbound::getExtText3, q.getExtText3());
        }
        // 22-24 收货信息
        if (StringUtils.isNotBlank(q.getReceiverName())) {
            wrapper.like(SaleOutbound::getReceiverName, q.getReceiverName());
        }
        if (StringUtils.isNotBlank(q.getReceiverPhone())) {
            wrapper.like(SaleOutbound::getReceiverPhone, q.getReceiverPhone());
        }
        if (StringUtils.isNotBlank(q.getShippingAddress())) {
            wrapper.like(SaleOutbound::getShippingAddress, q.getShippingAddress());
        }
        // 25-26 物流公司/运单号
        if (StringUtils.isNotBlank(q.getLogisticsCompany())) {
            wrapper.like(SaleOutbound::getLogisticsCompany, q.getLogisticsCompany());
        }
        if (StringUtils.isNotBlank(q.getTrackingNumber())) {
            wrapper.and(w -> w.like(SaleOutbound::getTrackingNumber, q.getTrackingNumber())
                    .or().like(SaleOutbound::getWaybillNo, q.getTrackingNumber()));
        }
        if (StringUtils.isNotBlank(q.getLogisticsRemark())) {
            wrapper.like(SaleOutbound::getLogisticsRemark, q.getLogisticsRemark());
        }
        if (StringUtils.isNotBlank(q.getDeliveryDriver())) {
            wrapper.like(SaleOutbound::getDeliveryDriver, q.getDeliveryDriver());
        }
        // 27-30 收款账户 1-4
        if (StringUtils.isNotBlank(q.getPaymentAccount1())) {
            wrapper.like(SaleOutbound::getPaymentAccount1, q.getPaymentAccount1());
        }
        if (StringUtils.isNotBlank(q.getPaymentAccount2())) {
            wrapper.like(SaleOutbound::getPaymentAccount2, q.getPaymentAccount2());
        }
        if (StringUtils.isNotBlank(q.getPaymentAccount3())) {
            wrapper.like(SaleOutbound::getPaymentAccount3, q.getPaymentAccount3());
        }
        if (StringUtils.isNotBlank(q.getPaymentAccount4())) {
            wrapper.like(SaleOutbound::getPaymentAccount4, q.getPaymentAccount4());
        }
        // 31 区域 / 32 产生方式 / 33 销售类型 / 35 配送方式
        if (StringUtils.isNotBlank(q.getRegion())) {
            wrapper.like(SaleOutbound::getRegion, q.getRegion());
        }
        if (StringUtils.isNotBlank(q.getGenerationMethod())) {
            wrapper.like(SaleOutbound::getGenerationMethod, q.getGenerationMethod());
        }
        if (q.getOutboundType() != null) {
            wrapper.eq(SaleOutbound::getOutboundType, q.getOutboundType());
        }
        if (StringUtils.isNotBlank(q.getDeliveryMethod())) {
            wrapper.eq(SaleOutbound::getDeliveryMethod, q.getDeliveryMethod());
        }
        // 34 商品行属性（明细维度 → 先解析命中单据集合）
        if (StringUtils.isNotBlank(q.getProductAttribute())) {
            List<Long> matched = outboundItemMapper.selectList(new LambdaQueryWrapper<SaleOutboundItem>()
                            .eq(SaleOutboundItem::getDeleted, 0)
                            .eq(SaleOutboundItem::getProductAttribute, q.getProductAttribute())
                            .select(SaleOutboundItem::getOutboundId))
                    .stream().map(SaleOutboundItem::getOutboundId).distinct().toList();
            wrapper.in(SaleOutbound::getId, matched.isEmpty() ? List.of(-1L) : matched);
        }
        // 36 配送司机 / 37 打印次数 / 38 本单金额
        if (q.getPrintCount() != null) {
            wrapper.eq(SaleOutbound::getPrintCount, q.getPrintCount());
        }
        if (q.getTotalAmount() != null) {
            wrapper.eq(SaleOutbound::getTotalAmount, q.getTotalAmount());
        }
        // 39 显示红冲：默认隐藏红字（负数金额）单据
        if (!Boolean.TRUE.equals(q.getShowRed())) {
            wrapper.and(w -> w.isNull(SaleOutbound::getTotalAmount)
                    .or().ge(SaleOutbound::getTotalAmount, BigDecimal.ZERO));
        }
        // 40 仅显示异常记账单据：已完成但未生成凭证（记账时间为空）
        if (Boolean.TRUE.equals(q.getShowAbnormal())) {
            wrapper.eq(SaleOutbound::getStatus, OutboundStatus.COMPLETED.getCode())
                    .isNull(SaleOutbound::getBookkeepingTime);
        }
        // 发货查询固定项：配送状态 / 配送线路（由 DMS 配送任务反查到的出库单号集合做精确过滤）
        if (q.getOutboundNos() != null && !q.getOutboundNos().isEmpty()) {
            wrapper.in(SaleOutbound::getOutboundNo, q.getOutboundNos());
        }
        // 通用关键词（单据编号/来源订单/客户名）
        if (StringUtils.isNotBlank(q.getKeyword())) {
            String kw = q.getKeyword();
            wrapper.and(w -> w.like(SaleOutbound::getOutboundNo, kw)
                    .or().like(SaleOutbound::getOrderNo, kw)
                    .or().like(SaleOutbound::getCustomerName, kw));
        }
        if (q.getProductId() != null || StringUtils.isNotBlank(q.getCategoryId())) {
            // 按明细 Tab 的商品/分类筛选：命中的单据集合由明细侧决定
            // 此处不追加单据条件（由 pageDetail 在明细查询中处理）
            log.debug("按明细商品维度筛选由 pageDetail 处理: productId={}, categoryId={}",
                    q.getProductId(), q.getCategoryId());
        }
        return wrapper;
    }

    /** 商品分类树筛选：解析分类（含子孙）对应的商品 ID 集合；无匹配时返回空集合 */
    private List<Long> resolveProductIdsByCategory(String categoryId) {
        if (StringUtils.isBlank(categoryId) || "0".equals(categoryId)) {
            return null;
        }
        Long rootId;
        try {
            rootId = Long.valueOf(categoryId);
        } catch (NumberFormatException e) {
            return null;
        }
        List<ProductCategory> all = productCategoryService.list();
        java.util.Set<Long> categoryIds = new java.util.HashSet<>();
        categoryIds.add(rootId);
        boolean expanded = true;
        while (expanded) {
            expanded = false;
            for (ProductCategory c : all) {
                if (c.getParentId() != null && categoryIds.contains(c.getParentId()) && categoryIds.add(c.getId())) {
                    expanded = true;
                }
            }
        }
        List<Product> products = productMapper.selectList(
                new LambdaQueryWrapper<Product>()
                        .in(Product::getCategoryId, categoryIds)
                        .select(Product::getId));
        return products.stream().map(Product::getId).toList();
    }

    @Override
    public Page<Map<String, Object>> pageDetail(SaleOutboundQueryDTO query) {
        int pageNum = query.getPageNum();
        int pageSize = query.getPageSize();

        // ── 1. 单据维度筛选（40 项查询条件的单据侧）→ 命中单据 ID 集合 ──
        List<Long> docIds = list(buildDocWrapper(query).select(SaleOutbound::getId))
                .stream().map(SaleOutbound::getId).toList();
        if (docIds.isEmpty()) {
            return new Page<>(pageNum, pageSize, 0);
        }
        // 命中单据过多直接拒绝：下方按 docIds 一次性 IN 再交给数据库分页，分页语义决定无法拆批；
        // PostgreSQL 的 PreparedStatement 参数上限是 65535，超限会抛 PSQLException
        cn.aiedge.common.utils.BatchIds.requireInLimit(docIds.size());

        // ── 2. 明细维度筛选（按明细 Tab 专属条件） ──
        LambdaQueryWrapper<SaleOutboundItem> itemWrapper = new LambdaQueryWrapper<>();
        itemWrapper.eq(SaleOutboundItem::getDeleted, 0);
        itemWrapper.in(SaleOutboundItem::getOutboundId, docIds);
        if (StringUtils.isNotBlank(query.getKeyword())) {
            String kw = query.getKeyword();
            itemWrapper.and(w -> w.like(SaleOutboundItem::getProductName, kw)
                    .or().like(SaleOutboundItem::getProductCode, kw));
        }
        if (StringUtils.isNotBlank(query.getProductName())) {
            itemWrapper.and(w -> w.like(SaleOutboundItem::getProductName, query.getProductName())
                    .or().like(SaleOutboundItem::getProductCode, query.getProductName()));
        }
        if (query.getProductId() != null) {
            itemWrapper.eq(SaleOutboundItem::getProductId, query.getProductId());
        }
        if (StringUtils.isNotBlank(query.getProductAttribute())) {
            itemWrapper.eq(SaleOutboundItem::getProductAttribute, query.getProductAttribute());
        }
        if (StringUtils.isNotBlank(query.getItemRemark())) {
            itemWrapper.like(SaleOutboundItem::getRemark, query.getItemRemark());
        }
        if (Boolean.TRUE.equals(query.getGift())) {
            itemWrapper.eq(SaleOutboundItem::getGift, true);
        }
        // 促销商品：命中优惠折扣的商品行
        if (Boolean.TRUE.equals(query.getPromoProduct())) {
            itemWrapper.gt(SaleOutboundItem::getFavorableDiscountRate, BigDecimal.ZERO);
        }
        // 商品分类树：解析分类（含子孙）对应的商品
        List<Long> categoryProductIds = resolveProductIdsByCategory(query.getCategoryId());
        if (categoryProductIds != null) {
            itemWrapper.in(SaleOutboundItem::getProductId,
                    categoryProductIds.isEmpty() ? List.of(-1L) : categoryProductIds);
        }

        // ── 3. 分页（口径 = 明细行数，与对标一致） ──
        itemWrapper.orderByDesc(SaleOutboundItem::getOutboundId).orderByAsc(SaleOutboundItem::getLineNo);
        Page<SaleOutboundItem> itemPage = outboundItemMapper.selectPage(new Page<>(pageNum, pageSize), itemWrapper);

        List<SaleOutboundItem> filteredItems = itemPage.getRecords();
        List<Long> pageDocIds = filteredItems.stream().map(SaleOutboundItem::getOutboundId).distinct().toList();
        Map<Long, SaleOutbound> outboundMap = pageDocIds.isEmpty() ? Map.of()
                : listByIds(pageDocIds).stream().collect(Collectors.toMap(SaleOutbound::getId, o -> o));

        Page<Map<String, Object>> result = new Page<>(pageNum, pageSize, itemPage.getTotal());
        List<Map<String, Object>> records = filteredItems.stream().map(item -> {
            Map<String, Object> map = new HashMap<>();
            SaleOutbound outbound = outboundMap.get(item.getOutboundId());
            if (outbound != null) {
                // 单据信息
                // 主表 id：列表页「单据编号」链接点击后要跳 /sales/outbound/form/{id} 打开主单详情。
                // 缺它时前端会拼出 /form/undefined 并请求 /api/erp/sale/outbound/undefined 报 400
                //（2026-10-05 实测：任何记录在「按明细」Tab 点单据编号都会中，与数据来源无关）。
                map.put("id", outbound.getId());
                map.put("outboundDate", outbound.getOutboundDate());
                map.put("outboundNo", outbound.getOutboundNo());
                map.put("orderNo", outbound.getOrderNo());
                map.put("status", outbound.getStatus());
                map.put("settlementStatus", outbound.getSettlementStatus());
                map.put("warehouseName", outbound.getWarehouseName());
                map.put("customerName", outbound.getCustomerName());
                map.put("customerCode", outbound.getCustomerCode());
                map.put("customerLevel", outbound.getCustomerLevel());
                map.put("receiverName", outbound.getReceiverName());
                map.put("receiverPhone", outbound.getReceiverPhone());
                map.put("shippingAddress", outbound.getShippingAddress());
                map.put("customerRemark", outbound.getCustomerRemark());
                map.put("salesPersonName", outbound.getSalesPersonName());
                map.put("departmentName", outbound.getDepartmentName());
                map.put("region", outbound.getRegion());
                map.put("location", outbound.getLocation());
                // 金额/计数
                map.put("totalAmount", outbound.getTotalAmount());
                map.put("settledAmount", outbound.getSettledAmount());
                map.put("totalQuantity", outbound.getTotalQuantity());
                // 表头自定义字段
                // 表头自定义字段前缀 header*，避免与表体自定义字段(extNum1..)键冲突
                map.put("headerExtNum1", outbound.getExtNum1());
                map.put("headerExtNum2", outbound.getExtNum2());
                map.put("headerExtNum3", outbound.getExtNum3());
                map.put("headerExtNum4", outbound.getExtNum4());
                map.put("headerExtNum5", outbound.getExtNum5());
                map.put("headerExtText1", outbound.getExtText1());
                map.put("headerExtText2", outbound.getExtText2());
                map.put("headerExtText3", outbound.getExtText3());
                map.put("headerExtText4", outbound.getExtText4());
                map.put("headerExtText5", outbound.getExtText5());
                // 表尾自定义字段
                map.put("footerExtText1", outbound.getFooterExtText1());
                map.put("footerExtText2", outbound.getFooterExtText2());
                // 系统字段
                map.put("creatorName", outbound.getCreatorName());
                map.put("bookkeeperName", outbound.getBookkeeperName());
                map.put("auditorName", outbound.getAuditorName());
                map.put("printCount", outbound.getPrintCount());
                // 单据备注用 docRemark，避免与明细备注(remark)键冲突
                map.put("docRemark", outbound.getRemark());
                map.put("buyerRemark", outbound.getBuyerRemark());
                map.put("logisticsRemark", outbound.getLogisticsRemark());
                map.put("summary", outbound.getSummary());
                map.put("generationMethod", outbound.getGenerationMethod());
                // 物流
                map.put("logisticsCompany", outbound.getLogisticsCompany());
                map.put("trackingNumber", outbound.getTrackingNumber());
                map.put("waybillNo", outbound.getWaybillNo());
                map.put("deliveryMethod", outbound.getDeliveryMethod());
                map.put("freightPayer", outbound.getFreightPayer());
                map.put("freight", outbound.getFreight());
                // 收款账户
                map.put("paymentAccount1", outbound.getPaymentAccount1());
                map.put("paymentAccount2", outbound.getPaymentAccount2());
                map.put("paymentAccount3", outbound.getPaymentAccount3());
                map.put("paymentAccount4", outbound.getPaymentAccount4());
                // 流程
                map.put("bookkeepingTime", outbound.getBookkeepingTime());
                map.put("printTime", outbound.getPrintTime());
                map.put("createTime", outbound.getCreateTime());
                // 附件：本系统销售出库单暂未提供单据附件存储，列对标保留、无附件时为空
                map.put("attachment", null);
            }
            // 明细字段（71列完整覆盖）
            map.put("productName", item.getProductName());
            map.put("productCode", item.getProductCode());
            map.put("specification", item.getProductSpec() != null ? item.getProductSpec() : item.getSpecification());
            map.put("model", item.getModel());
            map.put("origin", item.getOrigin());
            map.put("brand", item.getBrand());
            map.put("barcode", item.getBarcode());
            map.put("smallUnitBarcode", item.getSmallUnitBarcode());
            map.put("productUnit", item.getProductUnit());
            map.put("productAttribute", item.getProductAttribute());
            map.put("imageUrl", item.getImageUrl());
            map.put("quantity", item.getOutboundQuantity());
            map.put("unitPrice", item.getUnitPrice());
            map.put("lineAmount", item.getLineAmount());
            map.put("smallUnit", item.getSmallUnit());
            map.put("smallUnitPrice", item.getSmallUnitPrice());
            map.put("smallUnitQuantity", item.getSmallUnitQuantity());
            map.put("pieceQuantity", item.getPieceQuantity());
            map.put("bigPack", item.getBigPack());
            map.put("midPack", item.getMidPack());
            map.put("smallPack", item.getSmallPack());
            map.put("conversionRelation", item.getConversionRelation());
            map.put("conversionResult", item.getConversionResult());
            map.put("discountRate", item.getDiscountRate());
            map.put("discountedAmount", item.getDiscountedAmount());
            map.put("discountedPrice", item.getDiscountedPrice());
            map.put("favorableDiscountRate", item.getFavorableDiscountRate());
            map.put("favorableUnitPrice", item.getFavorableUnitPrice());
            map.put("favorableAmount", item.getFavorableAmount());
            map.put("costPrice", item.getCostPrice());
            map.put("costAmount", item.getCostAmount());
            map.put("grossProfit", item.getGrossProfit());
            map.put("retailPrice", item.getRetailPrice());
            map.put("wholesalePrice", item.getWholesalePrice());
            map.put("minSalePrice", item.getMinSalePrice());
            map.put("lastSalePrice", item.getLastSalePrice());
            map.put("lastSaleDate", item.getLastSaleDate());
            map.put("priceLevel1", item.getPriceLevel1());
            map.put("priceLevel2", item.getPriceLevel2());
            map.put("priceLevel3", item.getPriceLevel3());
            map.put("priceLevel4", item.getPriceLevel4());
            map.put("priceLevel5", item.getPriceLevel5());
            map.put("priceLevel6", item.getPriceLevel6());
            map.put("priceLevel7", item.getPriceLevel7());
            map.put("priceLevel8", item.getPriceLevel8());
            map.put("availableStock", item.getAvailableStock());
            map.put("bookStock", item.getBookStock());
            map.put("batchNo", item.getBatchNo());
            map.put("productionDate", item.getProductionDate());
            map.put("expiryDate", item.getExpiryDate());
            map.put("shelfLife", item.getShelfLife());
            map.put("volume", item.getVolume());
            map.put("weight", item.getWeight());
            map.put("gift", item.getGift() != null ? item.getGift() : false);
            map.put("giftItem", item.getGiftItem());
            map.put("exchangePoints", item.getExchangePoints());
            map.put("usedPoints", item.getUsedPoints());
            map.put("generatedPoints", item.getGeneratedPoints());
            map.put("boxNo", item.getBoxNo());
            map.put("customerTicket", item.getCustomerTicket());
            map.put("remark", item.getRemark());
            // 表体自定义字段（10个）
            map.put("extNum1", item.getExtNum1());
            map.put("extNum2", item.getExtNum2());
            map.put("extNum3", item.getExtNum3());
            map.put("extNum4", item.getExtNum4());
            map.put("extNum5", item.getExtNum5());
            map.put("extNum6", item.getExtNum6());
            map.put("extNum7", item.getExtNum7());
            map.put("extText1", item.getExtText1());
            map.put("extText2", item.getExtText2());
            map.put("extPartner", item.getExtPartner());
            map.put("extStaff", item.getExtStaff());
            map.put("extDept", item.getExtDept());
            return map;
        }).toList();
        result.setRecords(records);
        return result;
    }

    @Override
    public List<SaleOutbound> exportList(SaleOutboundQueryDTO query) {
        // 基础导出权是前提：没有 doc:export 时，连自己的单据也不允许导出
        if (!docOwnershipGuard.canExportBasic()) {
            throw BusinessException.forbidden("无权导出单据");
        }
        LambdaQueryWrapper<SaleOutbound> wrapper = buildDocWrapper(query);
        // 导出范围：无 doc:export-others 时只导出本人/无归属单据（查看权限不放宽导出）
        if (!docOwnershipGuard.canExportOthers()) {
            applyDocExportScope(wrapper);
        }
        // 不传日期等范围条件时是全表导出（dev 库 11.3 万单）：实测 30 秒不返回，
        // 且会把整表实体读进内存再拼 Excel。先 count 再取数，超限在取数前就拒绝。
        long total = count(wrapper);
        cn.aiedge.common.utils.BatchIds.requireInLimit(total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total);
        wrapper.orderByDesc(SaleOutbound::getCreateTime).orderByDesc(SaleOutbound::getId);
        return list(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int batchUpdateLogisticsRemark(List<Long> ids, String logisticsRemark) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        LambdaUpdateWrapper<SaleOutbound> wrapper = new LambdaUpdateWrapper<>();
        wrapper.in(SaleOutbound::getId, ids)
                .eq(SaleOutbound::getDeleted, 0)
                .set(SaleOutbound::getLogisticsRemark, logisticsRemark)
                .set(SaleOutbound::getUpdateTime, LocalDateTime.now());
        return baseMapper.update(null, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound copyOutbound(Long sourceId) {
        SaleOutbound source = getById(sourceId);
        if (source == null) {
            throw BusinessException.notFound("出库单不存在: " + sourceId);
        }
        // 复制表头（清空ID和状态）
        SaleOutbound copy = new SaleOutbound();
        org.springframework.beans.BeanUtils.copyProperties(source, copy);
        copy.setId(null);
        copy.setOutboundNo(generateOutboundNo());
        copy.setStatus(OutboundStatus.DRAFT.getCode());
        copy.setCreateTime(null);
        copy.setUpdateTime(null);
        copy.setCreateBy(StpUtil.getLoginIdAsLong());
        copy.setUpdateBy(null);
        copy.setVersionNo(0);
        copy.setPrintCount(0);
        copy.setPrintTime(null);
        copy.setApprovedBy(null);
        copy.setApprovedTime(null);
        copy.setApprovedNote(null);
        copy.setCompletedBy(null);
        copy.setCompletedTime(null);
        copy.setBookkeepingTime(null);
        save(copy);

        // 复制明细
        List<SaleOutboundItem> sourceItems = getItems(sourceId);
        if (sourceItems != null && !sourceItems.isEmpty()) {
            for (int i = 0; i < sourceItems.size(); i++) {
                SaleOutboundItem srcItem = sourceItems.get(i);
                SaleOutboundItem copyItem = new SaleOutboundItem();
                org.springframework.beans.BeanUtils.copyProperties(srcItem, copyItem);
                copyItem.setId(null);
                copyItem.setOutboundId(copy.getId());
                copyItem.setLineNo(i + 1);
                copyItem.setCreateTime(null);
                copyItem.setUpdateTime(null);
                copyItem.setPickingStatus(0);
                copyItem.setPackingStatus(0);
                copyItem.setPickingBy(null);
                copyItem.setPickingTime(null);
                copyItem.setPackingBy(null);
                copyItem.setPackingTime(null);
                outboundItemMapper.insert(copyItem);
            }
        }
        calculateTotals(copy.getId());
        return getById(copy.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int importOutbound(org.springframework.web.multipart.MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest("导入文件不能为空");
        }
        String filename = file.getOriginalFilename();
        log.info("批量导入出库单，文件名={}, 大小={}", filename, file.getSize());

        if (filename == null || (!filename.endsWith(".xlsx") && !filename.endsWith(".xls"))) {
            throw BusinessException.badRequest("仅支持 .xlsx / .xls 格式的Excel文件");
        }

        int importedCount = 0;
        try (InputStream is = file.getInputStream();
             Workbook workbook = filename.endsWith(".xlsx")
                     ? new XSSFWorkbook(is) : new HSSFWorkbook(is)) {

            Sheet sheet = workbook.getSheetAt(0);
            if (sheet == null) {
                throw BusinessException.badRequest("Excel文件中没有找到工作表");
            }

            int rowCount = sheet.getPhysicalNumberOfRows();
            log.info("待解析行数={}", rowCount);

            // 从第2行开始读取（第1行为标题行）
            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) continue;

                try {
                    SaleOutbound outbound = new SaleOutbound();

                    // A列: 客户名称（必填）
                    String customerName = getCellStringValue(row.getCell(0));
                    if (StringUtils.isBlank(customerName)) continue;
                    outbound.setCustomerName(customerName);

                    // B列: 仓库名称
                    String warehouseName = getCellStringValue(row.getCell(1));
                    outbound.setWarehouseName(warehouseName);

                    // C列: 经手人
                    String salesPerson = getCellStringValue(row.getCell(2));
                    outbound.setSalesPersonName(salesPerson);

                    // D列: 单据日期
                    String dateStr = getCellStringValue(row.getCell(3));
                    if (StringUtils.isNotBlank(dateStr)) {
                        try {
                            outbound.setOutboundDate(LocalDate.parse(dateStr, DateTimeFormatter.ofPattern("yyyy-MM-dd")));
                        } catch (Exception e) {
                            outbound.setOutboundDate(LocalDate.now());
                        }
                    } else {
                        outbound.setOutboundDate(LocalDate.now());
                    }

                    // E列: 商品数量合计
                    String qtyStr = getCellStringValue(row.getCell(4));
                    if (StringUtils.isNotBlank(qtyStr)) {
                        outbound.setTotalQuantity(new BigDecimal(qtyStr));
                    }

                    // F列: 商品金额合计
                    String amtStr = getCellStringValue(row.getCell(5));
                    if (StringUtils.isNotBlank(amtStr)) {
                        outbound.setTotalAmount(new BigDecimal(amtStr));
                    }

                    // G列: 收货人
                    outbound.setReceiverName(getCellStringValue(row.getCell(6)));

                    // H列: 联系电话
                    outbound.setReceiverPhone(getCellStringValue(row.getCell(7)));

                    // I列: 收货地址
                    outbound.setShippingAddress(getCellStringValue(row.getCell(8)));

                    // J列: 单据备注
                    outbound.setRemark(getCellStringValue(row.getCell(9)));

                    // 设置系统默认值
                    outbound.setOutboundNo(generateOutboundNo());
                    outbound.setStatus(OutboundStatus.DRAFT.getCode());
                    outbound.setCreateBy(StpUtil.getLoginIdAsLong());
                    outbound.setCreateTime(LocalDateTime.now());
                    outbound.setDeleted(0);
                    outbound.setVersionNo(0);

                    save(outbound);
                    importedCount++;
                } catch (Exception e) {
                    log.error("第{}行导入失败", i + 1, e);
                    // 继续执行后续行
                }
            }
        } catch (Exception e) {
            log.error("Excel解析失败", e);
            throw BusinessException.badRequest("导入文件解析失败: " + e.getMessage());
        }

        log.info("批量导入完成，共导入{}条", importedCount);
        return importedCount;
    }

    /**
     * 读取单元格字符串值（支持文本、数字、日期等多种类型）
     */
    private String getCellStringValue(Cell cell) {
        if (cell == null) return "";
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue().trim();
            case NUMERIC -> {
                if (DateUtil.isCellDateFormatted(cell)) {
                    yield cell.getLocalDateTimeCellValue().toLocalDate().toString();
                }
                double val = cell.getNumericCellValue();
                if (val == Math.floor(val) && !Double.isInfinite(val)) {
                    yield String.valueOf((long) val);
                }
                yield String.valueOf(val);
            }
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case FORMULA -> {
                try {
                    yield String.valueOf((long) cell.getNumericCellValue());
                } catch (Exception e) {
                    yield cell.getStringCellValue();
                }
            }
            default -> "";
        };
    }

    @Override
    public List<SaleOutbound> listByCustomerId(Long customerId) {
        LambdaQueryWrapper<SaleOutbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SaleOutbound::getCustomerId, customerId)
                .eq(SaleOutbound::getDeleted, 0);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(SaleOutbound::getCreateTime);
        return list(wrapper);
    }

    @Override
    public List<SaleOutbound> listByOrderId(Long orderId) {
        LambdaQueryWrapper<SaleOutbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SaleOutbound::getOrderId, orderId)
                .eq(SaleOutbound::getDeleted, 0);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(SaleOutbound::getCreateTime);
        return list(wrapper);
    }

    @Override
    public String generateOutboundNo() {
        // 走库内号段（selectForUpdate 行锁 + 按日重置），不再「查当天最大号 +1」。
        //
        // 原实现在并发/多实例下会让两个单据拿到同一个号：2026-10-02 实测
        // XSCK202609300001 同时落在两条不同客户、不同金额的单据上，而表上当时
        // 连唯一索引都没有（V11.604.0 已补部分唯一索引作为兜底）。
        //
        // 格式保持不带连字符（XSCK + yyyyMMdd + 4 位），与库中既有单号一致 ——
        // 所以用 nextCompactNumber 而不是带连字符的 nextNumber。
        Long tenantId = SecurityUtils.getCurrentTenantId();
        return bizNumberGeneratorService.nextCompactNumber("XSCK", tenantId != null ? tenantId : 1L);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound createOutbound(SaleOutbound outbound, List<SaleOutboundItem> items) {
        // 单号权威在后端号段：沿用前端从 /next-no 取到的号码；同号已存在或为空则重新分配
        if (StringUtils.isBlank(outbound.getOutboundNo())
                || lambdaQuery().eq(SaleOutbound::getOutboundNo, outbound.getOutboundNo()).count() > 0) {
            outbound.setOutboundNo(generateOutboundNo());
        }
        if (outbound.getStatus() == null) {
            outbound.setStatus(OutboundStatus.DRAFT.getCode());
        }
        if (outbound.getOutboundDate() == null) {
            outbound.setOutboundDate(LocalDate.now());
        }
        if (outbound.getOutboundType() == null) {
            outbound.setOutboundType(0);
        }
        // 来源：调用方未指定时视为电脑端录入（PC）
        if (StringUtils.isBlank(outbound.getSource())) {
            outbound.setSource("PC");
        }
        if (outbound.getTotalQuantity() == null) {
            outbound.setTotalQuantity(BigDecimal.ZERO);
        }
        if (outbound.getTotalAmount() == null) {
            outbound.setTotalAmount(BigDecimal.ZERO);
        }
        // 归属戳：控制器已显式写入时保留；服务内生成的单据（如订单转出库）在此兜底当前用户
        if (outbound.getCreateBy() == null) {
            outbound.setCreateBy(SecurityUtils.getCurrentUserId());
        }
        save(outbound);
        if (items != null && !items.isEmpty()) {
            for (int i = 0; i < items.size(); i++) {
                SaleOutboundItem item = items.get(i);
                item.setOutboundId(outbound.getId());
                item.setLineNo(i + 1);
                item.setTenantId(outbound.getTenantId());
                if (item.getOutboundQuantity() == null) {
                    item.setOutboundQuantity(item.getOrderQuantity() != null ? item.getOrderQuantity() : BigDecimal.ZERO);
                }
                item.setPendingQuantity(item.getOutboundQuantity());
                item.setPickingStatus(0);
                item.setPackingStatus(0);
                calculateItemAmounts(item);
                outboundItemMapper.insert(item);
            }
        }
        calculateTotals(outbound.getId());
        return getById(outbound.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound createFromOrder(Long orderId) {
        // 1. 查询销售订单
        SaleOrder order = saleOrderService.getById(orderId);
        if (order == null) {
            throw BusinessException.notFound("销售订单不存在: " + orderId);
        }
        // 状态门禁（对标 SAP：只有已审批的销售订单能建交货单；草稿/待审批/已取消不行）
        Integer orderStatus = order.getStatus();
        if (orderStatus == null || orderStatus < 2 || orderStatus == 6) {
            throw BusinessException.badRequest("只有已审批且未取消的销售订单可以生成出库单，当前状态: " + orderStatus);
        }

        // 2. 查询订单明细
        List<SaleOrderItem> orderItems = saleOrderItemMapper.selectByOrderId(orderId);
        if (orderItems == null || orderItems.isEmpty()) {
            throw BusinessException.badRequest("销售订单没有明细，无法生成出库单: " + order.getOrderNo());
        }

        // 3. 复制表头数据
        SaleOutbound outbound = new SaleOutbound();
        outbound.setOrderId(orderId);
        outbound.setOrderNo(order.getOrderNo());
        outbound.setOutboundDate(order.getOrderDate() != null ? order.getOrderDate() : LocalDate.now());
        outbound.setOutboundType(1); // 1=正常销售
        outbound.setGenerationMethod("订单生成");
        outbound.setSource("PC");    // 订单生成出库由电脑端触发
        outbound.setSummary(order.getSummary());
        // B7-3：出库单继承来源销售订单的组织归属（账随业务走；订单未选组织时为 null，行为与改造前一致）
        outbound.setOrgId(order.getOrgId());

        // 客户快照
        outbound.setCustomerId(order.getCustomerId());
        outbound.setCustomerName(order.getCustomerName());
        outbound.setCustomerCode(order.getCustomerCode());
        outbound.setCustomerLevel(order.getCustomerLevel());
        outbound.setCustomerRemark(order.getCustomerRemark());

        // 银行/税务
        outbound.setBankName(order.getBankName());
        outbound.setBankAccount(order.getBankAccount());
        outbound.setTaxNo(order.getTaxNo());

        // 仓库/经手人
        outbound.setWarehouseId(order.getWarehouseId());
        outbound.setWarehouseName(order.getWarehouseName());
        outbound.setSalesPersonId(order.getSalesmanId());
        outbound.setSalesPersonName(order.getSalesmanName());
        outbound.setDepartmentId(order.getDeptId());
        outbound.setDepartmentName(order.getDeptName());
        outbound.setRegion(order.getRegion());

        // 收货信息
        outbound.setReceiverName(order.getReceiverName());
        outbound.setReceiverPhone(order.getReceiverPhone());
        outbound.setShippingAddress(order.getShippingAddress());

        // 金额/费用
        outbound.setPromoDiscount(order.getPromoDiscount());
        outbound.setCouponAmount(order.getCouponAmount());
        outbound.setDirectDiscount(order.getDirectDiscount());
        outbound.setOtherFee(order.getOtherFee());
        outbound.setTotalWeight(order.getTotalWeight());
        outbound.setTotalVolume(order.getTotalVolume());

        // 结算/收款
        outbound.setSettlementMethod(order.getSettlementMethod());
        outbound.setDeliveryMethod(order.getDeliveryMethod());

        // 物流
        outbound.setLogisticsCompany(order.getLogisticsCompany());
        outbound.setFreightPayer(order.getFreightPayer());
        outbound.setFreight(order.getShippingFee());
        outbound.setWaybillNo(order.getWaybillNo());
        outbound.setCodAmount(order.getCodAmount());

        // 会员
        outbound.setMemberCardNo(order.getMemberCardNo());
        outbound.setPrevPoints(order.getPrevPoints());
        outbound.setPaymentDate(order.getPaymentDate());
        outbound.setReconciliationDate(order.getReconciliationDate());

        // 备注
        outbound.setRemark(order.getRemark());
        outbound.setBuyerRemark(order.getBuyerRemark());

        // 自定义字段
        outbound.setExtNum1(order.getExtNum1());
        outbound.setExtNum2(order.getExtNum2());
        outbound.setExtText1(order.getExtText1());
        outbound.setExtText2(order.getExtText2());
        outbound.setExtText3(order.getExtText3());
        outbound.setFooterExtText1(order.getFooterExtText1());
        outbound.setFooterExtText2(order.getFooterExtText2());

        // 4. 保存表头
        outbound.setOutboundNo(generateOutboundNo());
        outbound.setStatus(OutboundStatus.DRAFT.getCode());
        if (outbound.getTotalQuantity() == null) outbound.setTotalQuantity(BigDecimal.ZERO);
        if (outbound.getTotalAmount() == null) outbound.setTotalAmount(BigDecimal.ZERO);
        // 归属戳：订单转出库的记录当前操作人（否则 create_by 为空，归属权限会 fail-open）
        outbound.setCreateBy(SecurityUtils.getCurrentUserId());
        save(outbound);

        // 5. 复制明细：只带“未清数量 = 订货量 − 全部未取消出库单已占用”，
        //    防止同一订单重复点击生成两张全量出库单（对标 SAP 交货单的 open quantity）。
        List<SaleOutboundItem> items = new ArrayList<>();
        {
            for (SaleOrderItem oi : orderItems) {
                BigDecimal ordered = oi.getQuantity() != null ? oi.getQuantity() : BigDecimal.ZERO;
                BigDecimal allocated = outboundItemMapper.sumAllocatedByOrderItemId(oi.getId());
                BigDecimal pending = ordered.subtract(allocated != null ? allocated : BigDecimal.ZERO);
                if (pending.signum() <= 0) {
                    continue; // 已全部出库/已被其他出库单占用
                }
                SaleOutboundItem item = new SaleOutboundItem();
                item.setOutboundId(outbound.getId());
                item.setLineNo(items.size() + 1);
                item.setTenantId(outbound.getTenantId());

                // 产品快照
                item.setOrderItemId(oi.getId());
                item.setProductId(oi.getProductId());
                item.setProductCode(oi.getProductCode());
                item.setProductName(oi.getProductName());
                item.setBarcode(oi.getBarcode());
                item.setSmallUnitBarcode(oi.getSmallUnitBarcode());
                item.setSpecification(oi.getSpecification());
                item.setProductSpec(oi.getSpecification());
                item.setModel(oi.getModel());
                item.setOrigin(oi.getOrigin());
                item.setBrand(oi.getBrand());
                item.setProductUnit(oi.getUnit());
                item.setProductAttribute(oi.getLineAttribute());

                // 数量：订单量保留全量快照，本次出库量取未清数量
                item.setOrderQuantity(ordered);
                item.setQuantity(pending);
                item.setOutboundQuantity(pending);
                item.setPendingQuantity(pending);
                item.setPieceQuantity(pending);
                item.setBigPack(oi.getBigPack());
                item.setMidPack(oi.getMidPack());
                item.setSmallPack(oi.getSmallPack());

                // 单位换算 —— 换算率快照必须**原样带出订单行**（审计 A7），
                // 否则出库行回退成「按当前档案率重算」，档案改率后历史单据随之漂移。
                item.setConversionRelation(oi.getConversionRelation());
                item.setConversionRate(oi.getConversionRate());
                item.setSmallUnit(oi.getSmallUnit());
                item.setSmallUnitQuantity(oi.getSmallUnitQuantity());

                // 价格
                item.setUnitPrice(oi.getUnitPrice());
                item.setSmallUnitPrice(oi.getSmallUnitPrice());
                item.setTaxRate(oi.getTaxRate());

                // 折扣
                item.setDiscountRate(oi.getDiscountRate());
                item.setDiscountedPrice(oi.getDiscountedUnitPrice());
                item.setFavorableUnitPrice(oi.getFavorableUnitPrice());

                // 成本/参考
                item.setCostPrice(oi.getCostPrice());
                item.setRetailPrice(oi.getRetailPrice());
                item.setWholesalePrice(oi.getWholesalePrice());
                item.setMinSalePrice(oi.getLowestPrice());
                item.setLastSalePrice(oi.getLatestSalePrice());
                item.setLastSaleDate(oi.getLatestSaleDate());

                // 库存快照
                item.setAvailableStock(oi.getAvailableStock());
                item.setBookStock(oi.getBookStock());

                // 批次/有效期（batchNo 历史口径 = 批次条码；batchNumber = 批号）
                item.setBatchNo(oi.getBatchCode());
                item.setBatchNumber(oi.getBatchNumber());
                item.setProductionDate(oi.getProductionDate() != null ? oi.getProductionDate().atStartOfDay() : null);
                item.setExpiryDate(oi.getExpiryDate());
                item.setShelfLife(oi.getShelfLife());

                // 体积/重量
                item.setVolume(oi.getVolume());
                item.setWeight(oi.getWeight());

                // 赠品/浮动单位/费用商品
                item.setGift(oi.getGift());
                item.setFloatUnit(oi.getFloatUnit());
                item.setFloatQuantity(oi.getFloatQuantity());
                item.setIsContractGoods(oi.getIsContractGoods());
                item.setContractGoodsAmount(oi.getContractGoodsAmount());

                // 调用完整金额计算链（含折扣、成本、毛利）
                calculateItemAmounts(item);

                // 拣货/打包初始状态
                item.setPickingStatus(0);
                item.setPackingStatus(0);

                outboundItemMapper.insert(item);
                items.add(item);
            }
        }
        if (items.isEmpty()) {
            throw BusinessException.badRequest("该销售订单没有待出库明细（已发完或已被其他出库单占用）: "
                    + order.getOrderNo());
        }

        // 6. 更新合计
        calculateTotals(outbound.getId());
        return getById(outbound.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound updateOutbound(Long outboundId, SaleOutbound outbound, List<SaleOutboundItem> items) {
        SaleOutbound existing = getById(outboundId);
        if (existing == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        if (existing.getStatus() != OutboundStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的出库单可以修改");
        }
        // 他人草稿：默认不可改，需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(existing.getCreateBy())) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }
        // 乐观锁并发控制（对标SAP/金蝶版本号机制）
        if (outbound.getVersionNo() != null && existing.getVersionNo() != null
                && !outbound.getVersionNo().equals(existing.getVersionNo())) {
            throw BusinessException.badRequest("数据已被其他操作员修改，请刷新后重试");
        }
        outbound.setId(outboundId);
        outbound.setVersionNo(existing.getVersionNo() != null ? existing.getVersionNo() + 1 : 1);
        // 归属字段不接受前端改写，避免把单据「过户」给他人绕过归属校验
        outbound.setCreateBy(existing.getCreateBy());
        updateById(outbound);
        if (items != null) {
            // 旧明细一次性软删，避免逐行 deleteById
            outboundItemMapper.delete(new LambdaQueryWrapper<SaleOutboundItem>()
                    .eq(SaleOutboundItem::getOutboundId, outboundId));

            // 批量预取订单明细与「其他出库单占用量」，消除逐行 selectById / sum 的 N+1
            List<Long> orderItemIds = items.stream()
                    .map(SaleOutboundItem::getOrderItemId)
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .collect(Collectors.toList());
            Map<Long, SaleOrderItem> orderItemMap = orderItemIds.isEmpty() ? Map.of()
                    : saleOrderItemMapper.selectBatchIds(orderItemIds).stream()
                            .collect(Collectors.toMap(SaleOrderItem::getId, x -> x, (a, b) -> a));
            Map<Long, BigDecimal> allocatedByItem = new HashMap<>();
            if (!orderItemIds.isEmpty()) {
                for (Map<String, Object> row : outboundItemMapper
                        .sumAllocatedByOrderItemIdsExcluding(orderItemIds, outboundId)) {
                    Object idObj = row.get("item_id");
                    Object amount = row.get("allocated");
                    if (idObj instanceof Number) {
                        allocatedByItem.put(((Number) idObj).longValue(),
                                amount == null ? BigDecimal.ZERO : new BigDecimal(amount.toString()));
                    }
                }
            }

            for (int i = 0; i < items.size(); i++) {
                SaleOutboundItem item = items.get(i);
                // 超量门禁：本行数量 + 其他未取消出库单已占用量 不得超过订单行订货量
                if (item.getOrderItemId() != null) {
                    SaleOrderItem oi = orderItemMap.get(item.getOrderItemId());
                    BigDecimal thisQty = item.getQuantity() != null ? item.getQuantity() : item.getOrderQuantity();
                    if (oi != null && thisQty != null) {
                        BigDecimal ordered = oi.getQuantity() != null ? oi.getQuantity() : BigDecimal.ZERO;
                        BigDecimal allocatedOthers = allocatedByItem
                                .getOrDefault(item.getOrderItemId(), BigDecimal.ZERO);
                        if (allocatedOthers.add(thisQty).compareTo(ordered) > 0) {
                            throw BusinessException.badRequest(String.format(
                                    "商品「%s」出库数量 %.2f 超过订单余量（订货 %.2f，其他出库单已占用 %.2f）",
                                    item.getProductName(), thisQty, ordered,
                                    allocatedOthers != null ? allocatedOthers : BigDecimal.ZERO));
                        }
                    }
                }
                item.setOutboundId(outboundId);
                item.setLineNo(i + 1);
                item.setTenantId(existing.getTenantId());
                item.setPendingQuantity(item.getOrderQuantity());
                item.setOutboundQuantity(BigDecimal.ZERO);
                item.setPickingStatus(0);
                item.setPackingStatus(0);
                calculateItemAmounts(item);
                outboundItemMapper.insert(item);
            }
        }
        calculateTotals(outboundId);
        return getById(outboundId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound submitForApproval(Long outboundId) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        // 外链同步来的是**只读镜像**：审批在源平台完成，本系统不得再走一遍
        assertNotFromSync(outbound);
        if (outbound.getStatus() != OutboundStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的出库单可以提交审批");
        }
        // 提交他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(outbound.getCreateBy())) {
            throw BusinessException.forbidden("无权提交他人的草稿");
        }

        // 信用额度检查（对标Odoo credit control / SAP credit management）
        if (outbound.getCustomerId() != null) {
            try {
                BigDecimal totalAmount = outbound.getTotalAmount() != null ? outbound.getTotalAmount() : BigDecimal.ZERO;
                boolean creditOk = partyCreditService.checkCreditAvailable(outbound.getCustomerId(), totalAmount);
                if (!creditOk) {
                    // 获取信用状态详情用于日志
                    Map<String, Object> creditStatus = partyCreditService.getCreditStatus(outbound.getCustomerId());
                    log.warn("客户信用额度不足，客户ID={}, 本单金额={}, 信用状态={}", outbound.getCustomerId(), totalAmount, creditStatus);
                    // 更新表头信用字段
                    BigDecimal creditLimit = partyCreditService.getCreditLimit(outbound.getCustomerId());
                    BigDecimal availableCredit = partyCreditService.getAvailableCredit(outbound.getCustomerId());
                    BigDecimal currentDebt = partyCreditService.getCurrentDebt(outbound.getCustomerId());
                    outbound.setCreditLimit(creditLimit);
                    outbound.setAvailableCredit(availableCredit);
                    outbound.setPrevArrears(currentDebt);
                    outbound.setCurrentArrears(currentDebt.add(totalAmount));
                    outbound.setArrearsBalance(creditLimit.subtract(currentDebt).subtract(totalAmount));
                    // 超信用时设置警告但不阻断（生产级系统通常允许配置是否阻断）
                    outbound.setRemark((outbound.getRemark() != null ? outbound.getRemark() + "；" : "") + "【信用警告】超出信用额度");
                    updateById(outbound);
                } else {
                    // 信用充足，更新信用字段
                    BigDecimal creditLimit = partyCreditService.getCreditLimit(outbound.getCustomerId());
                    BigDecimal availableCredit = partyCreditService.getAvailableCredit(outbound.getCustomerId());
                    BigDecimal currentDebt = partyCreditService.getCurrentDebt(outbound.getCustomerId());
                    outbound.setCreditLimit(creditLimit);
                    outbound.setAvailableCredit(availableCredit);
                    outbound.setPrevArrears(currentDebt);
                    outbound.setCurrentArrears(currentDebt);
                    outbound.setArrearsBalance(creditLimit.subtract(currentDebt));
                    updateById(outbound);
                }
            } catch (Exception e) {
                log.warn("信用检查异常，客户ID={}，继续提交: {}", outbound.getCustomerId(), e.getMessage());
            }
        }

        // 预收款扣减计算
        if (outbound.getAvailableAdvancePayment() != null && outbound.getAvailableAdvancePayment().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal totalAmount = outbound.getTotalAmount() != null ? outbound.getTotalAmount() : BigDecimal.ZERO;
            BigDecimal usedAdvance = totalAmount.min(outbound.getAvailableAdvancePayment());
            outbound.setUsedAdvancePayment(usedAdvance);
            outbound.setAdvancePaymentBalance(outbound.getAvailableAdvancePayment().subtract(usedAdvance));
            updateById(outbound);
        }

        outbound.setStatus(OutboundStatus.PENDING_APPROVAL.getCode());
        updateById(outbound);
        return outbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound approve(Long outboundId, Long approverId, String note) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        // ⚠️ 审批动作也必须堵：源端「审核中」的出库单同步进来**正是 status=1（待审批）**，
        // 只在「提交审批」处拦截的话，它照样能从待审批列表被点掉。
        assertNotFromSync(outbound);
        if (outbound.getStatus() != OutboundStatus.PENDING_APPROVAL.getCode()) {
            throw BusinessException.badRequest("只有待审批状态的出库单可以审批");
        }
        outbound.setStatus(OutboundStatus.APPROVED.getCode());
        outbound.setApprovedBy(approverId);
        outbound.setApprovedTime(LocalDateTime.now());
        outbound.setApprovedNote(note);
        updateById(outbound);
        // 「下达」= 审批通过（PENDING_APPROVAL → APPROVED，此后才允许 startPicking/ship）。
        // 在此把出库单下推给 WMS 生成发货任务，覆盖「不拣货直接发货」。走进程内事件（见事件类注释）。
        publishReleasedToWms(outbound);
        return outbound;
    }

    /**
     * 销售出库单「下达」→ 发布 WMS 下推事件（待办 #23）。
     *
     * <p>只在有来源销售订单、且至少有一行可下推商品时发布：WMS 发货单必须挂真实销售订单
     * （出库过账唯一去向），硬推无来源出库单只会在 WMS 侧被来源校验拒绝。</p>
     *
     * <p>本方法在 {@code approve} 的同一事务内被调用；WMS 监听器以**独立事务**消费
     * （{@code REQUIRES_NEW}），失败只记 ERROR，不会把 ERP 下达回滚。</p>
     */
    private void publishReleasedToWms(SaleOutbound outbound) {
        if (outbound.getOrderId() == null) {
            log.debug("出库单[{}]无来源销售订单，跳过往 WMS 下推发货任务", outbound.getOutboundNo());
            return;
        }
        List<SaleOutboundItem> items = getItems(outbound.getId());
        if (items.isEmpty()) {
            log.warn("出库单[{}]无明细，跳过往 WMS 下推发货任务", outbound.getOutboundNo());
            return;
        }
        List<SaleOutboundReleasedEvent.Line> lines = new ArrayList<>();
        for (SaleOutboundItem item : items) {
            if (item.getProductId() == null) {
                continue;
            }
            // 下推数量口径：优先实际出库量，缺省回退订单量
            BigDecimal qty = item.getOutboundQuantity() != null ? item.getOutboundQuantity() : item.getOrderQuantity();
            lines.add(new SaleOutboundReleasedEvent.Line(
                    item.getProductId(), item.getProductCode(), item.getProductName(),
                    item.getProductSpec() != null ? item.getProductSpec() : item.getSpecification(),
                    item.getProductUnit(), qty, item.getBatchNo(),
                    item.getWarehouseLocationId() == null ? null : item.getWarehouseLocationId().longValue(),
                    item.getWarehouseLocationCode()));
        }
        if (lines.isEmpty()) {
            log.warn("出库单[{}]没有可下推的商品行，跳过往 WMS 下推发货任务", outbound.getOutboundNo());
            return;
        }
        applicationEventPublisher.publishEvent(new SaleOutboundReleasedEvent(
                outbound.getId(), outbound.getOutboundNo(),
                outbound.getOrderId(), outbound.getOrderNo(),
                outbound.getCustomerId(), outbound.getCustomerName(),
                outbound.getWarehouseId(), outbound.getWarehouseName(), lines));
        log.info("销售出库单已下达（审批通过），发布 WMS 下推事件: outboundNo={}, orderId={}, lines={}",
                outbound.getOutboundNo(), outbound.getOrderId(), lines.size());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound reject(Long outboundId, String reason) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        // 同 approve：拒绝也是审批动作，同步单不得在本系统被判（会盖掉源平台的结论）
        assertNotFromSync(outbound);
        if (outbound.getStatus() != OutboundStatus.PENDING_APPROVAL.getCode()) {
            throw BusinessException.badRequest("只有待审批状态的出库单可以拒绝");
        }
        outbound.setStatus(OutboundStatus.DRAFT.getCode());
        outbound.setRemark(reason);
        updateById(outbound);
        return outbound;
    }

    /**
     * 外链同步来的单据是**只读镜像**：审批在源平台完成，本系统不得再走一遍。
     *
     * <p>用户口径（2026-10-15）：「**谁录的单谁审**」—— 源平台的单据由源平台审，本系统只做镜像；
     * 本系统自己录的单才在本系统审。该规则与切换阶段无关。</p>
     *
     * <p><b>为什么销售出库必须堵在这里</b>：同步引擎把 ql361 的「草稿(10) / 审核中(11)」翻成我们的
     * {@code 0 草稿 / 1 待审批}（见 {@code ql361_mapping.STATUS_SEMANTIC_BY_TABLE}），这类单据是真实
     * 存在的（t4db 实测：外链来源的出库单有 status=0 的 14 行、status=1 的 2 行）。放行它一路走到
     * {@code complete} 就会调 {@code SalesAccountingService} 再记一笔「应收 + 收入 + 成本」凭证，
     * 而 ql361 那张凭证也已随同步进来 ⇒ **同一笔业务两条凭证、收入与应收翻倍**。</p>
     *
     * <p>判定看 {@code ext_info._source}（同步引擎写入；本系统录的单为 NULL），
     * 见 {@link cn.aiedge.base.utils.SyncOriginMarker}。取不到该标记时一律放行 ——
     * 宁可漏拦，不可误拦本系统自己录的单。</p>
     */
    private void assertNotFromSync(SaleOutbound outbound) {
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(outbound.getExtInfo())) {
            throw BusinessException.badRequest(
                    "该出库单来自外链同步（" + cn.aiedge.base.utils.SyncOriginMarker.sourceLabel(outbound.getExtInfo())
                            + "），审批在源平台完成，本系统不支持重复审批");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound startPicking(Long outboundId, Long pickerId) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        if (outbound.getStatus() != OutboundStatus.APPROVED.getCode()) {
            throw BusinessException.badRequest("只有已审批状态的出库单可以开始拣货");
        }
        outbound.setStatus(OutboundStatus.PICKING.getCode());
        outbound.setPickingBy(pickerId);
        outbound.setPickingTime(LocalDateTime.now());
        updateById(outbound);
        return outbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutboundItem pickItem(Long itemId, BigDecimal outboundQuantity, String batchNo) {
        SaleOutboundItem item = outboundItemMapper.selectById(itemId);
        if (item == null) {
            throw BusinessException.notFound("出库明细不存在");
        }
        SaleOutbound outbound = getById(item.getOutboundId());
        if (outbound.getStatus() != OutboundStatus.PICKING.getCode()) {
            throw BusinessException.badRequest("只有拣货中状态的出库单可以处理明细");
        }
        item.setOutboundQuantity(outboundQuantity);
        item.setPendingQuantity(item.getOrderQuantity().subtract(outboundQuantity));
        item.setBatchNo(batchNo);
        item.setPickingStatus(1);
        item.setPickingBy(outbound.getPickingBy());
        item.setPickingTime(LocalDateTime.now());
        calculateItemAmounts(item);
        outboundItemMapper.updateById(item);
        calculateTotals(item.getOutboundId());
        return outboundItemMapper.selectById(itemId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound completePicking(Long outboundId) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        if (outbound.getStatus() != OutboundStatus.PICKING.getCode()) {
            throw BusinessException.badRequest("只有拣货中状态的出库单可以完成拣货");
        }
        outbound.setStatus(OutboundStatus.PICKED.getCode());
        updateById(outbound);
        return outbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound startPacking(Long outboundId, Long packerId) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        if (outbound.getStatus() != OutboundStatus.PICKED.getCode()) {
            throw BusinessException.badRequest("只有已拣货状态的出库单可以开始打包");
        }
        outbound.setStatus(OutboundStatus.PACKING.getCode());
        outbound.setPackingBy(packerId);
        outbound.setPackingTime(LocalDateTime.now());
        updateById(outbound);
        return outbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutboundItem packItem(Long itemId) {
        SaleOutboundItem item = outboundItemMapper.selectById(itemId);
        if (item == null) {
            throw BusinessException.notFound("出库明细不存在");
        }
        SaleOutbound outbound = getById(item.getOutboundId());
        if (outbound.getStatus() != OutboundStatus.PACKING.getCode()) {
            throw BusinessException.badRequest("只有打包中状态的出库单可以处理明细");
        }
        item.setPackingStatus(1);
        item.setPackingBy(outbound.getPackingBy());
        item.setPackingTime(LocalDateTime.now());
        outboundItemMapper.updateById(item);
        return outboundItemMapper.selectById(itemId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound completePacking(Long outboundId) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        if (outbound.getStatus() != OutboundStatus.PACKING.getCode()) {
            throw BusinessException.badRequest("只有打包中状态的出库单可以完成打包");
        }
        outbound.setStatus(OutboundStatus.PACKED.getCode());
        updateById(outbound);
        return outbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound confirmFromWms(Long saleOrderId) {
        // 幂等：该订单已有**未取消**出库单则复用，避免 WMS 重复回调建出第二张。
        // 已取消(12)必须排除 —— 否则会把取消单重新置为已发货并再次过账（2026-10-19 修正）。
        SaleOutbound outbound = getOne(new LambdaQueryWrapper<SaleOutbound>()
                .eq(SaleOutbound::getOrderId, saleOrderId)
                .ne(SaleOutbound::getStatus, OutboundStatus.CANCELLED.getCode())
                .orderByDesc(SaleOutbound::getId)
                .last("limit 1"), false);
        if (outbound == null) {
            outbound = createFromOrder(saleOrderId);
        }
        if (outbound == null) {
            throw BusinessException.badRequest("由销售订单[" + saleOrderId + "]创建出库单失败");
        }
        // WMS 已用 InventoryService 完成**库位级物理减**；erp_stock 的记账在 postOutbound（幂等）里做，
        // 此处只推进单据状态。两个触发源（ERP ship / WMS 回写）共用 postOutbound，靠 stock_posted 去重。
        outbound.setStatus(OutboundStatus.SHIPPED.getCode());
        outbound.setShippedTime(LocalDateTime.now());
        outbound.setActualShipTime(LocalDateTime.now());
        updateById(outbound);
        postOutbound(outbound.getId());
        // 源单履约回写（待办 #27）：WMS 回写这条路径此前完全不写订单履约量，导致订单头/明细的
        // shipped_quantity 只被 ERP 订单级路径维护 ⇒ 按它取数的「发货数量守护」偏低。
        // 这里按「Σ 未取消出库明细」绝对回写（与 complete / cancel 同一口径、同一写者）。
        updateSourceOrderFulfillment(saleOrderId);
        return getById(outbound.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound ship(Long outboundId, Long shipperId, String trackingNumber, String logisticsCompany) {
        return ship(outboundId, shipperId, trackingNumber, logisticsCompany, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound ship(Long outboundId, Long shipperId, String trackingNumber,
                             String logisticsCompany, List<SaleOutboundItem> serialPayload) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        if (outbound.getStatus() != OutboundStatus.PACKED.getCode()) {
            throw BusinessException.badRequest("只有已打包状态的出库单可以发货");
        }
        outbound.setStatus(OutboundStatus.SHIPPED.getCode());
        outbound.setShippedBy(shipperId);
        outbound.setShippedTime(LocalDateTime.now());
        outbound.setActualShipTime(LocalDateTime.now());
        outbound.setTrackingNumber(trackingNumber);
        outbound.setLogisticsCompany(logisticsCompany);
        updateById(outbound);
        // 序列号核销与库存扣减同一事务：校验失败会连同发货状态一起回滚。
        updateStock(outboundId, serialPayload);
        return outbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound complete(Long outboundId) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        if (outbound.getStatus() != OutboundStatus.SHIPPED.getCode()) {
            throw BusinessException.badRequest("只有已发货状态的出库单可以完成");
        }
        outbound.setStatus(OutboundStatus.COMPLETED.getCode());
        outbound.setCompletedBy(outbound.getCreateBy());
        outbound.setCompletedTime(LocalDateTime.now());

        // 结算状态自动更新（对标Odoo/SAP：出库完成 → 默认"未结清"，全额收款则"已结清"）
        BigDecimal totalAmount = outbound.getTotalAmount() != null ? outbound.getTotalAmount() : BigDecimal.ZERO;
        BigDecimal settledAmount = outbound.getSettledAmount() != null ? outbound.getSettledAmount() : BigDecimal.ZERO;
        if (settledAmount.compareTo(totalAmount) >= 0 && totalAmount.compareTo(BigDecimal.ZERO) > 0) {
            outbound.setSettlementStatus("settled");
        } else if (settledAmount.compareTo(BigDecimal.ZERO) > 0) {
            outbound.setSettlementStatus("partial");
        } else {
            outbound.setSettlementStatus("unsettled");
        }

        // ⚠️ 结算口径预检：协议约定「账期结算」却缺天数/方向 ⇒ **拒单**（DOMAIN-MODEL §13.3 铁律②）。
        // 必须放在这里、并且是记账的 try/catch **之外** —— 下面那一段的语义是
        // "记账失败不阻断单据"，会把拒单理由一并吞掉，等于没拒。
        // 位置刻意选在 updateById 之前：此时出库单状态、库存都还没动，拒单不留任何痕迹。
        if (outbound.getCustomerId() != null && totalAmount.compareTo(BigDecimal.ZERO) > 0) {
            salesAccountingService.assertSettlementResolvable(
                    String.valueOf(outbound.getCustomerId()), outbound.getOutboundDate());
        }

        updateById(outbound);

        // 源单履约跟踪：按 Σ 未取消出库明细绝对回写销售订单已出库数量（对标Odoo stock.picking → sale.order 回写）
        if (outbound.getOrderId() != null) {
            updateSourceOrderFulfillment(outbound.getOrderId());
        }

        // 业财直调：发货完成**一次**生成「应收 + 收入 + 成本」凭证（对标 Odoo invoice on delivery）。
        //
        // ⚠️ 2026-09-22 收口：这里原先**同时**跑两条记账路径 —— 本地 generateAccountingVoucher()
        //    写一张永远停在 draft 的凭证（借应收/贷收入 + 借成本/贷库存），业财直调再写一张
        //    posted 的（借应收/贷收入）。实测（finance_voucher，每张单 3 张凭证）后果有两条：
        //      ① 收入被记两遍 —— 草稿那份一旦被人过账就是双倍收入；
        //      ② **成本段只存在于草稿里** ⇒ 总账中销售成本从未结转。
        //    现收敛为一次调用：收入与成本同写一张凭证、由财务侧自动 create→audit→post。
        // businessDate 必须传单据的业务日期（出库日期）：协议账期按「下单那一刻生效的版本」算，
        // 到期日 = 业务日期 + 约定天数，不许用 LocalDate.now() 顶替（补录单据会随日历漂移）
        boolean accounted = false;
        boolean needAccounting = outbound.getCustomerId() != null && totalAmount.compareTo(BigDecimal.ZERO) > 0;
        if (needAccounting) {
            try {
                salesAccountingService.createReceivableOnShipment(
                        outbound.getId(), outbound.getOutboundNo(),
                        String.valueOf(outbound.getCustomerId()), outbound.getCustomerName(),
                        totalAmount, sumCostAmount(outboundId), outbound.getOutboundDate(),
                        outbound.getOrgId());
                accounted = true;
            } catch (Exception e) {
                log.error("销售发货自动记账失败，出库单ID={}, 原因={}", outboundId, e.getMessage(), e);
                // 记账失败不影响出库单完成状态
            }
        }

        // 记账人/记账时间仅在记账成功时写入；失败则留空，列表页「仅显示异常记账单据」据此可查
        if (accounted) {
            outbound.setBookkeeperName(outbound.getCreatorName());
            outbound.setBookkeepingTime(LocalDateTime.now());
            updateById(outbound);
        } else if (needAccounting) {
            log.warn("出库单 {} 记账异常（凭证未生成），可通过「仅显示异常记账单据」筛选", outbound.getOutboundNo());
        }

        // 更新客户信用欠款（对标Odoo/SAP信用管理）
        if (outbound.getCustomerId() != null) {
            try {
                partyCreditService.recalcPartyDebt(outbound.getCustomerId());
            } catch (Exception e) {
                log.warn("更新客户信用欠款失败，客户ID={}: {}", outbound.getCustomerId(), e.getMessage());
            }
        }

        return outbound;
    }

    /**
     * 回写源单（销售订单）履约数量（对标 Odoo sale.order.line.qty_delivered）。
     *
     * <p><b>口径：绝对值</b> —— 每条订单明细的 {@code shipped_quantity} = 该明细在**已过账出库单**
     * （status=11）上的 {@code outbound_quantity} 合计（{@link SaleOutboundItemMapper#sumDeliveredByOrderItemId}）。
     * 草稿/审核中不计入已发；取消出库后重算自然回退。</p>
     *
     * <p><b>订单头与状态同步回写</b>（2026-10-19，对标 SAP 交货状态 / Odoo qty_delivered）：
     * 订单头 {@code shipped_quantity}/{@code unshipped_quantity} 按明细绝对值汇总；
     * 状态按「已发 0 → 2 待发货，部分 → 3 部分发货，全部 → 4 发货完成」落库。
     * 草稿/待审批/交易完成/已取消订单的状态保持不变（由 SQL 的 CASE 保证）。</p>
     *
     * <p><b>为什么不做增量（待办 #26）</b>：原先这里是「按本次出库量 +/−」，而订单级
     * {@code SaleOrderServiceImpl.confirmShipment} 对同一字段做的是绝对值写 ⇒ 同一字段两个语义不同的
     * 写者，任何一次「出库单 complete」都会在既有值上再加一遍（实测：确认出库后 shipped_quantity 翻倍）。
     * 收敛成「单一字段、单一含义、单一写者」后，无论 {@code complete} / {@code cancel} /
     * {@code confirmFromWms} 谁先谁后、被调几次，结果都收敛到同一值（幂等）。</p>
     */
    private void updateSourceOrderFulfillment(Long orderId) {
        try {
            // 外链同步的订单以源端履约数量为准：本地按“已关联出库单”重算会覆盖源端更完整的
            // 已发数量（实测源端订单 55,073 行有发货量，而能按单号关联上的出库明细只有 52,581 行）。
            SaleOrder sourceOrder = saleOrderService.getById(orderId);
            if (sourceOrder == null
                    || cn.aiedge.base.utils.SyncOriginMarker.isFromSync(sourceOrder.getExtInfo())) {
                return;
            }
            BigDecimal orderedTotal = BigDecimal.ZERO;
            BigDecimal shippedTotal = BigDecimal.ZERO;
            for (SaleOrderItem orderItem : saleOrderItemMapper.selectByOrderId(orderId)) {
                BigDecimal delivered = outboundItemMapper.sumDeliveredByOrderItemId(orderItem.getId());
                BigDecimal deliveredSafe = delivered != null ? delivered : BigDecimal.ZERO;
                saleOrderItemMapper.updateShippedQuantity(orderItem.getId(), deliveredSafe);
                orderedTotal = orderedTotal.add(orderItem.getQuantity() != null
                        ? orderItem.getQuantity() : BigDecimal.ZERO);
                shippedTotal = shippedTotal.add(deliveredSafe);
            }
            BigDecimal unshipped = orderedTotal.subtract(shippedTotal).max(BigDecimal.ZERO);
            int status;
            if (shippedTotal.signum() <= 0) {
                status = 2; // 待发货
            } else if (shippedTotal.compareTo(orderedTotal) < 0) {
                status = 3; // 部分发货
            } else {
                status = 4; // 发货完成
            }
            saleOrderMapper.updateFulfillment(orderId, shippedTotal, unshipped, status);
        } catch (Exception e) {
            log.warn("更新源单履约状态失败，订单ID={}: {}", orderId, e.getMessage());
        }
    }

    /**
     * 本单成本合计（明细 {@code costAmount} 求和），供记账的成本段使用。
     *
     * <p>原先这个取数逻辑在 {@code generateAccountingVoucher} 内部，那段代码会把成本写进
     * 一张**永远停在 draft** 的本地凭证；2026-09-22 收口后成本段并入业财直调的那一张凭证
     * （见 {@code complete()} 处的说明），此处只负责取数。</p>
     */
    private BigDecimal sumCostAmount(Long outboundId) {
        return getItems(outboundId).stream()
                .map(i -> i.getCostAmount() != null ? i.getCostAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutbound cancel(Long outboundId, String reason) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        // 同步来的出库单是源平台的只读镜像：本地取消会生成源端不知道的红字凭证/库存回滚，
        // 下次同步也无法还原，必须回源平台操作。
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(outbound.getExtInfo())) {
            throw BusinessException.badRequest("该出库单来自外链同步，只读；取消请在源平台操作");
        }
        // 已完成(11) = 已发货并记账。取消它等于红冲收入/成本，风险极高；
        // 统一走销售退货/红字出库流程，不在列表上提供「取消」。
        if (OutboundStatus.COMPLETED.getCode().equals(outbound.getStatus())) {
            throw BusinessException.badRequest("已完成的出库单不能取消，请走销售退货/红冲流程");
        }
        // 已取消的单据不可重复取消：否则会再次回退源单履约数量、再次回滚库存/生成红冲凭证。
        if (OutboundStatus.CANCELLED.getCode().equals(outbound.getStatus())) {
            throw BusinessException.badRequest("出库单已是取消状态，不能重复取消");
        }

        // 已完成的出库单：需要红冲处理（反向库存 + 红字凭证）
        if (outbound.getStatus() == OutboundStatus.COMPLETED.getCode()) {
            // 反向库存操作（对标Odoo: 退货入库增加库存）
            try {
                reverseStock(outboundId);
            } catch (Exception e) {
                log.error("取消完成状态出库单时回滚库存失败，出库单ID={}: {}", outboundId, e.getMessage());
                throw new RuntimeException("库存回滚异常，取消操作无法完成", e);
            }
            // 作废该单产生的应收（对标Odoo：取消交货单应冲销其应收）
            // ⚠️ 2026-09-22 补：此前 cancel() 完全没有碰 finance_receivable ——
            //    实测 6 张已取消出库单的应收全部仍是 status='normal'，永久挂账。
            //    作废应收是「取消」这个业务动作的组成部分，失败只记 error 不阻断取消（财务可人工处理）。
            if (outbound.getCustomerId() != null) {
                try {
                    salesAccountingService.cancelReceivableOnShipment(
                            outboundId, "取消出库单：" + (reason != null ? reason : "未填原因"));
                } catch (Exception e) {
                    log.error("取消出库单时作废应收失败，出库单ID={}（该单应收可能仍挂账，需人工核销）: {}",
                            outboundId, e.getMessage(), e);
                }
            }
            // 生成红字冲销凭证（对标SAP/金蝶：取消完成出库单需红冲凭证）
            // ⚠️ 2026-09-22 收口：原实现走本地 generateReverseVoucher()，写出的凭证 status 恒为 draft、
            //    从不 audit/post，且只有收入段、漏了成本段 ⇒ 总账上被取消单据的收入仍然成立。
            //    现改走业财直调（自动 create→audit→post），收入段 + 成本段一张凭证，
            //    与退货侧的 createSaleReturnDocReverseVoucher 完全对称。
            if (outbound.getCustomerId() != null) {
                try {
                    String reverseVoucherNo = salesAccountingService.createSaleOutboundReverseVoucher(
                            outbound.getId(), outbound.getOutboundNo(),
                            String.valueOf(outbound.getCustomerId()), outbound.getCustomerName(),
                            outbound.getTotalAmount() != null ? outbound.getTotalAmount() : BigDecimal.ZERO,
                            sumCostAmount(outboundId), outbound.getOrgId());
                    log.info("红字冲销凭证生成成功，凭证号={}", reverseVoucherNo);
                } catch (Exception e) {
                    log.warn("取消完成状态出库单时生成红冲凭证失败，出库单ID={}: {}", outboundId, e.getMessage());
                    // 凭证生成失败不影响取消操作
                }
            }
            // 更新客户信用欠款
            if (outbound.getCustomerId() != null) {
                try {
                    partyCreditService.recalcPartyDebt(outbound.getCustomerId());
                } catch (Exception e) {
                    log.warn("更新客户信用欠款失败，客户ID={}: {}", outbound.getCustomerId(), e.getMessage());
                }
            }
        } else if (outbound.getStatus() == OutboundStatus.SHIPPED.getCode()) {
            // 已发货但未完成：回滚库存
            try {
                reverseStock(outboundId);
            } catch (Exception e) {
                log.error("取消发货状态出库单时回滚库存失败，出库单ID={}: {}", outboundId, e.getMessage());
                throw new RuntimeException("库存回滚异常，取消操作无法完成", e);
            }
        }

        outbound.setStatus(OutboundStatus.CANCELLED.getCode());
        // 取消 = 这笔库存过账已撤销 ⇒ 重置过账标记，允许"取消后重新发货"再过账一次
        // （否则会被 postOutbound 的幂等闸挡掉）。必须与 status 同一笔 updateById 写入 —— 见 reverseStock 的注释。
        outbound.setStockPosted(0);
        outbound.setRemark(reason);
        updateById(outbound);

        // 源单履约回退必须**在状态落库之后**：口径是「Σ 未取消出库明细」，本单此刻才真正不计入合计。
        // （原先放在置状态之前，对"绝对值重算"的写法会算上自己 ⇒ 回退不生效。）
        if (outbound.getOrderId() != null) {
            try {
                reverseSourceOrderFulfillment(outbound.getOrderId());
            } catch (Exception e) {
                log.warn("回退源单履约数量失败，订单ID={}: {}", outbound.getOrderId(), e.getMessage());
            }
        }
        return outbound;
    }

    /**
     * 反向库存操作（取消出库时回滚，对标Odoo stock return / 金蝶红字出库单）
     */
    private void reverseStock(Long outboundId) {
        // 刻意不处理序列号（保持现状）：取消出库只回冲数量，不把 serial_number 从
        // IN_USE 改回 AVAILABLE，也不写反向流水。序列号退回/可用性恢复应走后续
        // 独立的退货或序列号调整流程，避免与库存回冲口径互相耦合。
        List<SaleOutboundItem> items = getItems(outboundId);
        SaleOutbound outbound = getById(outboundId);
        Long warehouseId = outbound.getWarehouseId();
        if (warehouseId == null) {
            log.warn("出库单 {} 未指定仓库，取消未产生库存回滚", outbound.getOutboundNo());
            return;
        }
        for (SaleOutboundItem item : items) {
            BigDecimal qty = item.getOutboundQuantity();
            if (item.getProductId() == null || qty == null || qty.signum() <= 0) {
                continue;
            }
            // 与出库扣减对称：同样只发布变动请求，由 WMS InventoryService 统一过账
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    InventoryChangeEvent.ChangeType.INCREASE, item.getProductId(), warehouseId,
                    item.getWarehouseLocationId() == null ? null : item.getWarehouseLocationId().longValue(),
                    item.getBatchNo(), qty,
                    "SALE_OUTBOUND_CANCEL", outbound.getId(), item.getId(), outbound.getOutboundNo(),
                    outbound.getShippedBy() != null ? outbound.getShippedBy() : outbound.getCreateBy(),
                    outbound.getCreatorName(),
                    // 回冲数量、不动移动平均单价（减/加对称，都是 null，成本口径保持不变）
                    null,
                    item.getProductionDate() == null ? null : item.getProductionDate().toLocalDate(),
                    item.getValidityDate() != null ? item.getValidityDate().toLocalDate() : item.getExpiryDate()));
            log.info("取消出库触发库存回冲: outboundNo={}, productId={}, qty={}",
                    outbound.getOutboundNo(), item.getProductId(), qty);
        }
        // ⚠️ 过账标记的重置**刻意不在这里做**。reverseStock 之后，调用方 {@link #cancel} 会用
        // 同一个 outbound 对象做一次 updateById（写 status/remark）。若在这里另起一个对象改：
        //   ① 用 updateById ⇒ 自增 version_no（本实体带 @Version），让那次 updateById 静默失败
        //      ——实测症状「库存已回冲、单据状态却没落库」；
        //   ② 用版本无关的定向 UPDATE ⇒ 又被那次「整行写回」用内存里的旧值覆盖
        //      ——实测症状「status 对、stock_posted 却仍是 1」。
        // 故重置统一放在 cancel() 里，与 status 同一笔写入。见 {@link #cancel}。
    }

    /**
     * 回退源单履约数量（取消出库时）。
     *
     * <p>与 {@link #updateSourceOrderFulfillment} 是同一件事：口径是绝对值（Σ 未取消出库明细），
     * 本单被置为 CANCELLED 后自然不计入合计，重算即回退 —— 不需要另写一套「按出库量相减」的逻辑
     * （那正是 #26 的双写来源）。**调用点必须在状态落库之后**，见 {@link #cancel}。</p>
     */
    private void reverseSourceOrderFulfillment(Long orderId) {
        updateSourceOrderFulfillment(orderId);
    }

    /**
     * 生成红字冲销凭证（对标SAP/金蝶：取消已完成出库单的会计冲销）
     * 标准红字分录（与原凭证相反方向）：
     *   借：主营业务收入（红字）
     *   贷：应收账款（红字）
     */
    /**
     * 红字冲销凭证已收口到业财直调
     * {@link cn.aiedge.erp.sale.service.integration.SalesAccountingService#createSaleOutboundReverseVoucher}：
     * 原本地实现（本方法）写出的凭证 status 恒为 {@code draft}、从不 audit/post，且只有收入段、
     * 漏了成本段，导致「已取消单据在总账上收入仍然成立」。2026-09-22 删除。
     */

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void calculateTotals(Long outboundId) {
        BigDecimal totalQuantity = outboundItemMapper.sumOutboundQuantityByOutboundId(outboundId);
        BigDecimal totalAmount = outboundItemMapper.sumLineAmountByOutboundId(outboundId);
        SaleOutbound outbound = getById(outboundId);
        outbound.setTotalQuantity(totalQuantity != null ? totalQuantity : BigDecimal.ZERO);
        outbound.setTotalAmount(totalAmount != null ? totalAmount : BigDecimal.ZERO);
        updateById(outbound);
    }

    @Override
    public List<SaleOutboundItem> getItems(Long outboundId) {
        return outboundItemMapper.selectByOutboundId(outboundId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutboundItem addItem(Long outboundId, SaleOutboundItem item) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        if (outbound.getStatus() != OutboundStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的出库单可以添加明细");
        }
        List<SaleOutboundItem> existingItems = getItems(outboundId);
        item.setOutboundId(outboundId);
        item.setLineNo(existingItems.size() + 1);
        item.setTenantId(outbound.getTenantId());
        item.setPendingQuantity(item.getOrderQuantity());
        item.setOutboundQuantity(BigDecimal.ZERO);
        item.setPickingStatus(0);
        item.setPackingStatus(0);
        calculateItemAmounts(item);
        outboundItemMapper.insert(item);
        calculateTotals(outboundId);
        return item;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleOutboundItem updateItem(Long itemId, SaleOutboundItem item) {
        SaleOutboundItem existing = outboundItemMapper.selectById(itemId);
        if (existing == null) {
            throw BusinessException.notFound("出库明细不存在");
        }
        SaleOutbound outbound = getById(existing.getOutboundId());
        if (outbound.getStatus() != OutboundStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的出库单可以修改明细");
        }
        item.setId(itemId);
        item.setPendingQuantity(item.getOrderQuantity());
        calculateItemAmounts(item);
        outboundItemMapper.updateById(item);
        calculateTotals(existing.getOutboundId());
        return outboundItemMapper.selectById(itemId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeItem(Long itemId) {
        SaleOutboundItem item = outboundItemMapper.selectById(itemId);
        if (item == null) {
            throw BusinessException.notFound("出库明细不存在");
        }
        SaleOutbound outbound = getById(item.getOutboundId());
        if (outbound.getStatus() != OutboundStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的出库单可以删除明细");
        }
        outboundItemMapper.deleteById(itemId);
        calculateTotals(item.getOutboundId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteOutbound(Long outboundId) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在");
        }
        // 只有草稿可删：已进入审批及以后流程的单据已经产生库存/应收等副作用，删除即数据错乱
        // （写法对标 VoucherServiceImpl.deleteBatch：业务异常 400 + 可读文案，而不是 500「系统异常」）
        if (!OutboundStatus.DRAFT.getCode().equals(outbound.getStatus())) {
            throw BusinessException.badRequest(
                    "只有草稿状态的出库单才能删除，当前状态: " + outboundStatusDesc(outbound.getStatus()));
        }
        // 删除他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(outbound.getCreateBy())) {
            throw BusinessException.forbidden("无权删除他人的草稿");
        }
        // 级联软删明细：原先只删主表，明细全部变成孤儿（主表已软删、明细仍在，审计已实测 5 条）
        LambdaQueryWrapper<SaleOutboundItem> itemWrapper = new LambdaQueryWrapper<>();
        itemWrapper.eq(SaleOutboundItem::getOutboundId, outboundId);
        outboundItemMapper.delete(itemWrapper);
        removeById(outboundId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteOutbounds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        for (Long id : ids) {
            deleteOutbound(id);
        }
        return true;
    }

    /** 状态码 → 中文描述（删除失败文案里给用户看） */
    private String outboundStatusDesc(Integer status) {
        if (status == null) {
            return "未知";
        }
        for (OutboundStatus s : OutboundStatus.values()) {
            if (s.getCode().equals(status)) {
                return s.getDesc();
            }
        }
        return "未知";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> calculateItemPrice(Long customerId, Long productId, BigDecimal quantity, BigDecimal unitPrice) {
        Map<String, Object> result = new HashMap<>();
        try {
            if (customerId == null || productId == null) {
                result.put("success", false);
                result.put("message", "客户和商品不能为空");
                return result;
            }
            // 审计 D1：统一走服务端取价入口（原 PriceEngineService 规则引擎从未装载，
            // 只会把前端 unitPrice 原样返回，等于「取价」形同虚设）
            PricingResult pricing = pricingService.resolve(productId, customerId, "SALE", quantity, null);
            if (pricing.resolved()) {
                result.put("success", true);
                result.put("unitPrice", pricing.price());
                result.put("finalPrice", pricing.price());
                result.put("basePrice", pricing.price());
                result.put("discountedPrice", null);
                result.put("totalDiscountRate", null);
                result.put("totalDiscountAmount", BigDecimal.ZERO);
                result.put("costPrice", null);
                result.put("grossProfitMargin", null);
                result.put("strategyName", null);
                result.put("priceSource", pricing.source());
                result.put("priceSourceText", pricing.sourceText());
                result.put("message", "价格计算完成");
            } else {
                // 无权威价：原样回显前端传值（不猜价），由业务侧核对商品价格档案
                result.put("success", true);
                result.put("unitPrice", unitPrice);
                result.put("finalPrice", unitPrice);
                result.put("message", "未解析到服务端价格，使用原价");
            }
        } catch (Exception e) {
            log.warn("价格计算异常: customerId={}, productId={}: {}", customerId, productId, e.getMessage());
            result.put("success", true);
            result.put("unitPrice", unitPrice);
            result.put("finalPrice", unitPrice);
            result.put("message", "价格计算异常，使用原价");
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStock(Long outboundId) {
        postOutbound(outboundId, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStock(Long outboundId, List<SaleOutboundItem> serialPayload) {
        postOutbound(outboundId, serialPayload);
    }

    /**
     * 出库库存过账（**幂等**，erp_stock 的唯一扣减入口）。
     *
     * <p><b>为什么要独立成方法并加幂等闸（2026-10-04 裁决）</b>：出库过账有两个触发源 ——
     * ERP 端手工发货 {@link #ship} 与 WMS 回写 {@link #confirmFromWms}。客户可能两处都操作
     * （先 ERP 打包发货、再 WMS 确认，或反过来）。原逻辑只有一个 {@code boolean anyPosted}
     * 判断"有没有可过账明细"，**不判是否已过账** ⇒ 两个触发源会各扣一次 erp_stock。
     * 现在以 {@code erp_sale_outbound.stock_posted} 为幂等判据（迁移 V11.610.0）。</p>
     *
     * <p>扣减本身仍走进程内事件（{@code InventoryChangeEvent} DECREASE）→
     * {@code InventoryChangeEventListener} 第一步写 {@code erp_stock}（唯一裁决点）；
     * 开通 wms 时第二步按派生值跟随仓库级库位账。见 {@code docs/库存扣减点裁决书-20261004.md}。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void postOutbound(Long outboundId) {
        postOutbound(outboundId, null);
    }

    /**
     * 出库过账（携带序列号列表）。
     *
     * <p>序列号列表不落明细表，由发货请求传入；这里按明细行 ID（回退 lineNo）
     * 合并到数据库明细后，在库存事件之后、同一事务内完成核销。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void postOutbound(Long outboundId, List<SaleOutboundItem> serialPayload) {
        SaleOutbound outbound = getById(outboundId);
        if (outbound == null) {
            throw BusinessException.notFound("出库单不存在: " + outboundId);
        }
        // 幂等闸：已过账直接返回，不再发事件、不再扣 erp_stock
        if (outbound.getStockPosted() != null && outbound.getStockPosted() == 1) {
            log.info("出库单[{}]库存已过账（stockPosted=1），跳过重复过账", outbound.getOutboundNo());
            return;
        }
        Long warehouseId = outbound.getWarehouseId();
        if (warehouseId == null) {
            throw BusinessException.badRequest("出库单未指定发货仓库，无法过账库存");
        }
        List<SaleOutboundItem> items = getItems(outboundId);
        // 明细表没有 serial_no 列：把发货请求携带的序列号按明细行合并回来。
        mergeSerialNos(items, serialPayload);
        if (items.isEmpty()) {
            // 没有明细就不该走到发货：宁可拦住，也不要把"零成本出库"写进库存账
            throw BusinessException.badRequest("出库单 " + outbound.getOutboundNo() + " 没有明细行，无法过账库存，已阻止发货");
        }
        boolean anyPosted = false;
        int skipped = 0;
        // 单据内一次预取商品档案，避免逐行 N+1；校验在明细循环内、发事件前完成。
        java.util.Map<Long, cn.aiedge.erp.stock.entity.Product> products =
                productFeatureValidator.prefetch(items.stream().map(SaleOutboundItem::getProductId).toList());
        for (SaleOutboundItem item : items) {
            BigDecimal qty = item.getOutboundQuantity();
            if (item.getProductId() == null || qty == null || qty.signum() <= 0) {
                skipped++;
                continue;
            }
            productFeatureValidator.validateStockMovement(
                    products.get(item.getProductId()), item.getBatchNo(),
                    item.getProductionDate() == null ? null : item.getProductionDate().toLocalDate(),
                    item.getValidityDate() != null ? item.getValidityDate().toLocalDate() : item.getExpiryDate(),
                    "销售出库");
            // 库存唯一写入口是 WMS：ERP 侧只发布变动请求，由 InventoryChangeEventListener →
            // InventoryService.decrease 统一过账（双写 wms_inventory + 镜像 erp_stock），严禁 ERP 直写 erp_stock。
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    InventoryChangeEvent.ChangeType.DECREASE, item.getProductId(), warehouseId,
                    item.getWarehouseLocationId() == null ? null : item.getWarehouseLocationId().longValue(),
                    item.getBatchNo(), qty,
                    "SALE_OUTBOUND", outbound.getId(), item.getId(), outbound.getOutboundNo(),
                    outbound.getShippedBy() != null ? outbound.getShippedBy() : outbound.getCreateBy(),
                    outbound.getCreatorName(),
                    // 销售出库：只减数量，不参与移动平均重算
                    null,
                    item.getProductionDate() == null ? null : item.getProductionDate().toLocalDate(),
                    item.getValidityDate() != null ? item.getValidityDate().toLocalDate() : item.getExpiryDate()));
            log.info("销售出库触发库存出账: outboundNo={}, productId={}, qty={}",
                    outbound.getOutboundNo(), item.getProductId(), qty);

            // 序列号核销：必须在库存事件之后、同一事务内。仅序列号商品会真正处理；
            // serialNos 为空时由 SerialCaptureService 抛出「序列号必填」，整单回滚。
            serialCaptureService.captureOutbound(new SerialCaptureCommand()
                    .setProduct(products.get(item.getProductId()))
                    .setQuantity(qty)
                    .setSerialNos(item.getSerialNos())
                    .setScene("销售出库")
                    .setSourceType("SALE_OUTBOUND")
                    .setSourceId(outbound.getId())
                    .setSourceItemId(item.getId())
                    .setSourceNo(outbound.getOutboundNo())
                    .setWarehouseId(warehouseId)
                    .setWarehouseName(outbound.getWarehouseName())
                    .setLocationId(item.getWarehouseLocationId() == null
                            ? null : item.getWarehouseLocationId().longValue())
                    .setLocationName(item.getWarehouseLocationCode())
                    .setBatchNo(item.getBatchNo())
                    .setSaleOrderId(outbound.getOrderId())
                    .setSaleOrderNo(outbound.getOrderNo())
                    .setOperatorId(outbound.getShippedBy() != null
                            ? String.valueOf(outbound.getShippedBy())
                            : (outbound.getCreateBy() == null
                                    ? null : String.valueOf(outbound.getCreateBy())))
                    .setOperatorName(outbound.getCreatorName()));
            anyPosted = true;
        }
        if (!anyPosted) {
            // ⚠️ 2026-09-22：原先这里只打一行 log.warn 就放行 —— 单据照常发货、库存一点没动，
            // 而调用方（ship）无从知晓。实测 `erp_sale_outbound` 里已发货/已完成的单据中，
            // 明细 product_id 为空的那几张就是这么"静默漏扣"掉的。
            // 一条明细都过不了账 = 数据缺陷（缺商品或数量为空），必须拦住：
            // ship() 是 @Transactional，抛异常会连同上面的状态变更一起回滚，不留痕迹。
            throw BusinessException.badRequest(String.format(
                    "出库单 %s 没有任何可过账的明细（共 %d 行，其中 %d 行的商品或数量为空），"
                            + "已阻止发货以避免库存漏扣；请先补全明细的商品与出库数量",
                    outbound.getOutboundNo(), items.size(), skipped));
        }
        // 落幂等标记（与事件发布同事务）：此后任何触发源再来都会被跳过
        outbound.setStockPosted(1);
        outbound.setStockPostedTime(LocalDateTime.now());
        updateById(outbound);
        refreshStockSnapshotAndCost(warehouseId, items);
    }

    /**
     * 把请求体携带的序列号合并到数据库明细上。
     *
     * <p>匹配顺序：明细行 ID → lineNo。两者都没带的行不会被覆盖，从而保留
     * 「未传 serialNos」的语义（序列号商品会在采集服务里被拦截）。</p>
     */
    private void mergeSerialNos(List<SaleOutboundItem> items,
                                List<SaleOutboundItem> serialPayload) {
        if (items == null || items.isEmpty() || serialPayload == null || serialPayload.isEmpty()) {
            return;
        }
        Map<Long, List<String>> byId = new HashMap<>();
        Map<Integer, List<String>> byLineNo = new HashMap<>();
        for (SaleOutboundItem payload : serialPayload) {
            if (payload == null) {
                continue;
            }
            if (payload.getId() != null) {
                byId.put(payload.getId(), payload.getSerialNos());
            } else if (payload.getLineNo() != null) {
                byLineNo.put(payload.getLineNo(), payload.getSerialNos());
            }
        }
        for (SaleOutboundItem item : items) {
            List<String> serialNos = item.getId() == null ? null : byId.get(item.getId());
            if (serialNos == null && item.getLineNo() != null) {
                serialNos = byLineNo.get(item.getLineNo());
            }
            if (serialNos != null) {
                item.setSerialNos(serialNos);
            }
        }
    }

    /**
     * 过账后回填明细行的**库存快照**（可用/账面数量）与**实际出库成本**，并重算毛利。
     *
     * <p><b>为什么成本要在这里回写（审计 A3，2026-10-01）</b>：此前 `cost_price` 来自销售订单
     * 建单时从**商品档案**取的参考成本价（{@code SaleOrderServiceImpl#setCostPrice(product.getCostPrice())}），
     * 与这批货**实际是从哪个仓库、按什么移动加权单价出去的**毫无关系 ⇒ cost_amount / gross_profit
     * 全链路失真，毛利不能用于经营决策。</p>
     *
     * <p>正确口径（对标 Odoo 的 stock move valuation / SAP 的物料分类账）：
     * 出库成本 = **出库时点该商品在该仓库的库存移动加权单价**（{@code erp_stock.unit_price}）。
     * 时点也正好：本方法在库存事件过账**之后**调用，而出库扣减只改数量、不改单价，
     * 因此这里读到的是「本次出库前的加权平均价」，正是本批货应结转的成本。</p>
     *
     * <p>取不到库存单价时**保留原参考成本价**（不置 0）—— 0 成本会让毛利虚高，
     * 比"用档案参考价"更有害；这一点在结果里是保守的。</p>
     */
    private void refreshStockSnapshotAndCost(Long warehouseId, List<SaleOutboundItem> items) {
        // 一次查出本仓库所有相关商品的库存行，替代原先逐行 getStockDetail（N+1）
        List<Long> productIds = items.stream()
                .map(SaleOutboundItem::getProductId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        Map<Long, Stock> stockByProduct = new HashMap<>();
        if (warehouseId != null && !productIds.isEmpty()) {
            stockMapper.selectList(new LambdaQueryWrapper<Stock>()
                            .eq(Stock::getWarehouseId, warehouseId)
                            .in(Stock::getProductId, productIds))
                    .forEach(stock -> stockByProduct.putIfAbsent(stock.getProductId(), stock));
        }

        for (SaleOutboundItem item : items) {
            if (item.getProductId() == null) {
                continue;
            }
            try {
                Stock stock = stockByProduct.get(item.getProductId());
                if (stock != null) {
                    item.setAvailableStock(stock.getAvailableQuantity() != null ? stock.getAvailableQuantity() : BigDecimal.ZERO);
                    item.setBookStock(stock.getQuantity() != null ? stock.getQuantity() : BigDecimal.ZERO);
                    if (stock.getUnitPrice() != null && stock.getUnitPrice().signum() > 0) {
                        item.setCostPrice(stock.getUnitPrice());
                    }
                }
                // 用（可能已被实际成本覆盖的）costPrice 重算 costAmount / grossProfit
                calculateItemAmounts(item);
                outboundItemMapper.updateById(item);
            } catch (Exception e) {
                log.warn("回填库存快照/实际成本失败: 产品ID={}, 仓库ID={}, 原因={}",
                        item.getProductId(), warehouseId, e.getMessage());
            }
        }
    }

    /**
     * 计算明细行金额（完整价格计算链，对标Odoo/SAP/金蝶/用友）
     * 链1: lineAmount = quantity × unitPrice（原价金额）
     * 链2: discountedAmount = lineAmount × (1 - discountRate/100)（折扣后金额）
     * 链3: discountedPrice = discountedAmount / quantity（折扣后单价）
     * 链4: favorableAmount = discountedAmount × (1 - favorableDiscountRate/100)（优惠后金额）
     * 链5: favorableUnitPrice = favorableAmount / quantity（优惠后单价）
     * 链6: costAmount = quantity × costPrice（成本金额）
     * 链7: grossProfit = favorableAmount - costAmount（参考毛利）
     * 链8: smallUnitPrice / smallUnitQuantity / conversionResult（单位换算）
     */
    private void calculateItemAmounts(SaleOutboundItem item) {
        // 换算率快照（审计 A7）：建单/改单时把「当时的」档案换算率写死进行。
        // 该方法是出库明细创建/修改的统一入口（create / updateItems / addItem / updateItem）。
        if (item.getConversionRate() == null) {
            item.setConversionRate(unitConversionRateResolver.resolveRate(item.getProductId(), item.getProductUnit()));
        }

        BigDecimal quantity = item.getOutboundQuantity() != null ? item.getOutboundQuantity() : BigDecimal.ZERO;
        BigDecimal unitPrice = item.getUnitPrice() != null ? item.getUnitPrice() : BigDecimal.ZERO;

        // 链1: 原价金额 = 数量 × 单价
        BigDecimal lineAmount = quantity.multiply(unitPrice).setScale(2, RoundingMode.HALF_UP);
        item.setLineAmount(lineAmount);

        // 链2: 折扣计算
        BigDecimal discountRate = item.getDiscountRate() != null ? item.getDiscountRate() : BigDecimal.ZERO;
        BigDecimal discountedAmount;
        BigDecimal discountedPrice;
        if (discountRate.compareTo(BigDecimal.ZERO) > 0 && discountRate.compareTo(BigDecimal.valueOf(100)) < 0) {
            BigDecimal discountFactor = BigDecimal.ONE.subtract(discountRate.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
            discountedAmount = lineAmount.multiply(discountFactor).setScale(2, RoundingMode.HALF_UP);
            discountedPrice = quantity.compareTo(BigDecimal.ZERO) > 0
                    ? discountedAmount.divide(quantity, 4, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
        } else {
            discountedAmount = lineAmount;
            discountedPrice = unitPrice;
        }
        item.setDiscountedAmount(discountedAmount);
        item.setDiscountedPrice(discountedPrice);

        // 链3: 优惠折扣计算（二级折扣）
        BigDecimal favorableDiscountRate = item.getFavorableDiscountRate() != null ? item.getFavorableDiscountRate() : BigDecimal.ZERO;
        BigDecimal favorableAmount;
        BigDecimal favorableUnitPrice;
        if (favorableDiscountRate.compareTo(BigDecimal.ZERO) > 0 && favorableDiscountRate.compareTo(BigDecimal.valueOf(100)) < 0) {
            BigDecimal favFactor = BigDecimal.ONE.subtract(favorableDiscountRate.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
            favorableAmount = discountedAmount.multiply(favFactor).setScale(2, RoundingMode.HALF_UP);
            favorableUnitPrice = quantity.compareTo(BigDecimal.ZERO) > 0
                    ? favorableAmount.divide(quantity, 4, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
        } else {
            favorableAmount = discountedAmount;
            favorableUnitPrice = discountedPrice;
        }
        item.setFavorableAmount(favorableAmount);
        item.setFavorableUnitPrice(favorableUnitPrice);

        // 链4: 成本与毛利计算
        BigDecimal costPrice = item.getCostPrice() != null ? item.getCostPrice() : BigDecimal.ZERO;
        BigDecimal costAmount = quantity.multiply(costPrice).setScale(2, RoundingMode.HALF_UP);
        BigDecimal grossProfit = favorableAmount.subtract(costAmount).setScale(2, RoundingMode.HALF_UP);
        item.setCostAmount(costAmount);
        item.setGrossProfit(grossProfit);

        // 链5: 小单位换算（对标金蝶/用友的辅助单位换算）
        BigDecimal smallUnitQuantity = item.getSmallUnitQuantity();
        if (smallUnitQuantity != null && smallUnitQuantity.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal smallUnitPrice = favorableAmount.divide(smallUnitQuantity, 4, RoundingMode.HALF_UP);
            item.setSmallUnitPrice(smallUnitPrice);
        }

        // 链6: 换算结果 —— 一律优先读**换算率快照**（审计 A7），历史单据不按当前档案率重算；
        // 快照为 NULL（历史行）时才退回解析 conversion_relation 文本的旧口径。
        String conversionRelation = item.getConversionRelation();
        BigDecimal conversionRate = item.getConversionRate();
        if (quantity.compareTo(BigDecimal.ZERO) > 0) {
            if (conversionRate != null && conversionRate.compareTo(BigDecimal.ZERO) > 0) {
                item.setConversionResult(quantity.multiply(conversionRate).setScale(2, RoundingMode.HALF_UP));
            } else if (conversionRelation != null && !conversionRelation.isEmpty()) {
                try {
                    // 换算关系格式如 "1箱=12盒" 或 "1:12"
                    BigDecimal conversionResult = calculateConversion(quantity, conversionRelation);
                    item.setConversionResult(conversionResult);
                } catch (Exception e) {
                    log.debug("换算计算失败: {}", conversionRelation);
                }
            }
        }
    }

    /**
     * 计算单位换算结果（旧口径回退路径，仅在无换算率快照时使用）
     * 支持格式: "1箱=12盒" / "1:12" / "12"
     *
     * <p>取值口径：优先取等号/冒号**右侧**的数值（如 "1箱=12盒" 取 12），
     * 无分隔符时取整串数字。历史实现在 "1箱=12盒" 上会先剥离非数字得到 "112"
     * （1 与 12 拼接），换算结果放大 100 倍，此处一并纠正。</p>
     */
    private BigDecimal calculateConversion(BigDecimal quantity, String conversionRelation) {
        if (conversionRelation == null || conversionRelation.isEmpty()) return quantity;
        try {
            String text = conversionRelation.trim();
            String ratio = null;
            int sep = Math.max(text.lastIndexOf('='), text.lastIndexOf(':'));
            if (sep >= 0 && sep < text.length() - 1) {
                ratio = text.substring(sep + 1).replaceAll("[^0-9.]", "");
            }
            if (ratio == null || ratio.isEmpty()) {
                ratio = text.replaceAll("[^0-9.]", "");
            }
            if (!ratio.isEmpty()) {
                BigDecimal factor = new BigDecimal(ratio);
                if (factor.compareTo(BigDecimal.ZERO) > 0) {
                    return quantity.multiply(factor).setScale(2, RoundingMode.HALF_UP);
                }
            }
        } catch (NumberFormatException ignored) {
        }
        return quantity;
    }
}