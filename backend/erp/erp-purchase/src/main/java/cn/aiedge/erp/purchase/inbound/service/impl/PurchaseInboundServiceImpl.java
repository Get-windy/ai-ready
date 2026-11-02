package cn.aiedge.erp.purchase.inbound.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.batchsn.service.SerialCaptureCommand;
import cn.aiedge.erp.batchsn.service.SerialCaptureService;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.purchase.entity.PurchaseOrder;
import cn.aiedge.erp.purchase.entity.PurchaseOrderItem;
import cn.aiedge.erp.purchase.inbound.dto.PurchaseInboundQuery;
import org.springframework.context.ApplicationEventPublisher;
import cn.aiedge.erp.purchase.inbound.entity.PurchaseInbound;
import cn.aiedge.erp.purchase.inbound.entity.PurchaseInboundItem;
import cn.aiedge.erp.purchase.inbound.enums.InboundStatus;
import cn.aiedge.erp.purchase.inbound.mapper.InboundNameLookupMapper;
import cn.aiedge.erp.purchase.inbound.mapper.PurchaseInboundItemMapper;
import cn.aiedge.erp.purchase.inbound.mapper.PurchaseInboundMapper;
import cn.aiedge.erp.purchase.inbound.service.PurchaseInboundService;
import cn.aiedge.erp.purchase.mapper.PurchaseOrderItemMapper;
import cn.aiedge.erp.purchase.mapper.PurchaseOrderMapper;
import cn.aiedge.erp.purchase.service.integration.PurchaseAccountingService;
import cn.aiedge.erp.stock.service.StockService;
import cn.aiedge.quality.service.QualityInspectionService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseInboundServiceImpl extends ServiceImpl<PurchaseInboundMapper, PurchaseInbound> implements PurchaseInboundService {

    private final PurchaseInboundItemMapper inboundItemMapper;
    private final StockService stockService;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final PurchaseAccountingService purchaseAccountingService;
    private final QualityInspectionService qualityInspectionService;
    private final PurchaseOrderMapper purchaseOrderMapper;
    private final PurchaseOrderItemMapper purchaseOrderItemMapper;
    private final InboundNameLookupMapper nameLookupMapper;
    /** 单据归属权限判定（查看/修改他人草稿等）。 */
    private final DocOwnershipGuard docOwnershipGuard;
    /** 商品批次/效期特性校验（正向入库；取消回冲不校验）。 */
    private final ProductFeatureValidator productFeatureValidator;

    /**
     * 序列号采集（采购入库登记）。
     *
     * <p>只在正向确认入库时调用；取消/回冲路径 {@code reverseStock} 刻意不处理序列号
     * （保持现状），否则历史单据会因序列号状态已变化而取消失败。</p>
     */
    private final SerialCaptureService serialCaptureService;

    /** Excel 导入：名称 → 主数据主键 的回查 */
    private final cn.aiedge.erp.purchase.mapper.PurchaseImportLookupMapper importLookupMapper;

    @Override
    public PurchaseInbound getByInboundNo(String inboundNo) {
        return lambdaQuery()
                .eq(PurchaseInbound::getInboundNo, inboundNo)
                .eq(PurchaseInbound::getDeleted, 0)
                .one();
    }

    @Override
    public Page<PurchaseInbound> pageList(String keyword, Long supplierId, Long orderId, Long warehouseId, Integer status, int pageNum, int pageSize) {
        LambdaQueryWrapper<PurchaseInbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseInbound::getDeleted, 0);
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(PurchaseInbound::getInboundNo, keyword)
                    .or().like(PurchaseInbound::getOrderNo, keyword)
                    .or().like(PurchaseInbound::getSupplierName, keyword));
        }
        if (supplierId != null) {
            wrapper.eq(PurchaseInbound::getSupplierId, supplierId);
        }
        if (orderId != null) {
            wrapper.eq(PurchaseInbound::getOrderId, orderId);
        }
        if (warehouseId != null) {
            wrapper.eq(PurchaseInbound::getWarehouseId, warehouseId);
        }
        if (status != null) {
            wrapper.eq(PurchaseInbound::getStatus, status);
        }
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseInbound::getCreateTime).orderByDesc(PurchaseInbound::getId);
        return page(new Page<>(pageNum, pageSize), wrapper);
    }

    @Override
    public Page<PurchaseInbound> pageList(PurchaseInboundQuery q) {
        LambdaQueryWrapper<PurchaseInbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseInbound::getDeleted, 0);
        if (q.getKeyword() != null && !q.getKeyword().isEmpty()) {
            wrapper.and(w -> w.like(PurchaseInbound::getInboundNo, q.getKeyword())
                    .or().like(PurchaseInbound::getOrderNo, q.getKeyword())
                    .or().like(PurchaseInbound::getSupplierName, q.getKeyword()));
        }
        // 按到货商品名筛选：入库明细是独立表，用 EXISTS 子查询，避免主表与明细的 1:N 重复行
        wrapper.exists(hasText(q.getProductKeyword()),
                "SELECT 1 FROM erp_purchase_inbound_item i "
                        + "WHERE i.inbound_id = erp_purchase_inbound.id "
                        + "AND i.product_name LIKE CONCAT('%', {0}, '%')",
                q.getProductKeyword());
        wrapper.like(hasText(q.getInboundNo()), PurchaseInbound::getInboundNo, q.getInboundNo());
        wrapper.like(hasText(q.getSupplierName()), PurchaseInbound::getSupplierName, q.getSupplierName());
        wrapper.like(hasText(q.getOrderNo()), PurchaseInbound::getOrderNo, q.getOrderNo());
        wrapper.like(hasText(q.getPurchaserName()), PurchaseInbound::getPurchaserName, q.getPurchaserName());
        wrapper.like(hasText(q.getDepartmentName()), PurchaseInbound::getDepartmentName, q.getDepartmentName());
        wrapper.like(hasText(q.getCreateByName()), PurchaseInbound::getCreateByName, q.getCreateByName());
        wrapper.like(hasText(q.getPosterName()), PurchaseInbound::getPosterName, q.getPosterName());
        wrapper.like(hasText(q.getApprovedByName()), PurchaseInbound::getApprovedByName, q.getApprovedByName());
        wrapper.like(hasText(q.getWarehouseName()), PurchaseInbound::getWarehouseName, q.getWarehouseName());
        wrapper.like(hasText(q.getRemark()), PurchaseInbound::getRemark, q.getRemark());
        wrapper.like(hasText(q.getExtText1()), PurchaseInbound::getExtText1, q.getExtText1());
        wrapper.like(hasText(q.getExtText2()), PurchaseInbound::getExtText2, q.getExtText2());
        wrapper.like(hasText(q.getExtText3()), PurchaseInbound::getExtText3, q.getExtText3());
        wrapper.eq(q.getStatus() != null, PurchaseInbound::getStatus, q.getStatus());
        wrapper.eq(q.getSettleStatus() != null, PurchaseInbound::getSettleStatus, q.getSettleStatus());
        wrapper.eq(q.getExtNum1() != null, PurchaseInbound::getExtNum1, q.getExtNum1());
        wrapper.eq(q.getExtNum2() != null, PurchaseInbound::getExtNum2, q.getExtNum2());
        wrapper.eq(q.getPrintCount() != null, PurchaseInbound::getPrintCount, q.getPrintCount());
        wrapper.eq(q.getSupplierId() != null, PurchaseInbound::getSupplierId, q.getSupplierId());
        wrapper.eq(q.getOrderId() != null, PurchaseInbound::getOrderId, q.getOrderId());
        wrapper.eq(q.getWarehouseId() != null, PurchaseInbound::getWarehouseId, q.getWarehouseId());
        wrapper.ge(q.getStartDate() != null, PurchaseInbound::getInboundDate, q.getStartDate());
        wrapper.le(q.getEndDate() != null, PurchaseInbound::getInboundDate, q.getEndDate());
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseInbound::getCreateTime).orderByDesc(PurchaseInbound::getId);
        return page(new Page<>(q.getPageNum(), q.getPageSize()), wrapper);
    }

    /**
     * 单据归属范围（采购入库单）。
     *
     * <p>默认只看自己经手/无归属（历史数据）的单据：他人草稿需要
     * {@code doc:draft:view-others}，他人非草稿需要 {@code doc:view-others}。
     * 两种权限都具备时不追加任何条件。</p>
     */
    private void applyDocOwnershipScope(LambdaQueryWrapper<PurchaseInbound> wrapper) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            return;
        }
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            // create_by 为空的历史单据按「无归属」放行，避免权限上线后存量单据全部消失
            w.isNull(PurchaseInbound::getCreateBy);
            if (me != null) {
                w.or().eq(PurchaseInbound::getCreateBy, me);
            }
            if (viewOthersDraft) {
                w.or().eq(PurchaseInbound::getStatus, InboundStatus.DRAFT.getCode());
            }
            if (viewOthers) {
                w.or().ne(PurchaseInbound::getStatus, InboundStatus.DRAFT.getCode());
            }
        });
    }

    /**
     * 导出归属范围（采购入库单）。
     *
     * <p>导出比查看更敏感：没有 {@code doc:export-others} 时，导出结果只保留
     * 「无归属（create_by 为空）或本人」的单据 —— 即使具备
     * {@code doc:view-others} / {@code doc:draft:view-others} 也不放宽。
     * 具备导出他人权限时沿用查看范围，不额外放宽到「看都看不到」的单据。</p>
     */
    private void applyDocExportScope(LambdaQueryWrapper<PurchaseInbound> wrapper) {
        if (!docOwnershipGuard.canExportOthers()) {
            Long me = SecurityUtils.getCurrentUserId();
            wrapper.and(w -> {
                // create_by 为空的历史单据按「无归属」放行
                w.isNull(PurchaseInbound::getCreateBy);
                if (me != null) {
                    w.or().eq(PurchaseInbound::getCreateBy, me);
                }
            });
            return;
        }
        applyDocOwnershipScope(wrapper);
    }

    private boolean hasText(String value) {
        return value != null && !value.isEmpty();
    }

    @Override
    public List<PurchaseInbound> exportList(String keyword, Long supplierId, Long orderId, Long warehouseId, Integer status) {
        // 基础导出权：没有 doc:export 连自己的单据也不能导出
        if (!docOwnershipGuard.canExportBasic()) {
            throw BusinessException.forbidden("无权导出单据");
        }
        LambdaQueryWrapper<PurchaseInbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseInbound::getDeleted, 0);
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(PurchaseInbound::getInboundNo, keyword)
                    .or().like(PurchaseInbound::getOrderNo, keyword)
                    .or().like(PurchaseInbound::getSupplierName, keyword));
        }
        if (supplierId != null) {
            wrapper.eq(PurchaseInbound::getSupplierId, supplierId);
        }
        if (orderId != null) {
            wrapper.eq(PurchaseInbound::getOrderId, orderId);
        }
        if (warehouseId != null) {
            wrapper.eq(PurchaseInbound::getWarehouseId, warehouseId);
        }
        if (status != null) {
            wrapper.eq(PurchaseInbound::getStatus, status);
        }
        // 导出单独授权：无 doc:export-others 时只导出本人/无归属单据
        applyDocExportScope(wrapper);
        // 无范围条件时全表导出：先 count 拦住超限，避免整表读进内存（阈值 50000，与全站 export 口径一致）
        long exportCount = count(wrapper);
        cn.aiedge.common.utils.BatchIds.requireInLimit(exportCount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) exportCount);
        wrapper.orderByDesc(PurchaseInbound::getCreateTime).orderByDesc(PurchaseInbound::getId);
        return baseMapper.selectList(wrapper);
    }

    @Override
    public List<PurchaseInbound> listBySupplierId(Long supplierId) {
        // 关联单据列表同样受单据归属范围约束（原为注解 SQL 全量返回）
        LambdaQueryWrapper<PurchaseInbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseInbound::getSupplierId, supplierId)
                .eq(PurchaseInbound::getDeleted, 0);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseInbound::getCreateTime);
        return list(wrapper);
    }

    @Override
    public List<PurchaseInbound> listByOrderId(Long orderId) {
        LambdaQueryWrapper<PurchaseInbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PurchaseInbound::getOrderId, orderId)
                .eq(PurchaseInbound::getDeleted, 0);
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(PurchaseInbound::getCreateTime);
        return list(wrapper);
    }

    @Override
    public String generateInboundNo() {
        String prefix = "PI";
        String dateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        LambdaQueryWrapper<PurchaseInbound> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(PurchaseInbound::getInboundNo, prefix + dateStr)
                .eq(PurchaseInbound::getDeleted, 0)
                .orderByDesc(PurchaseInbound::getInboundNo)
                .last("LIMIT 1");
        PurchaseInbound lastInbound = getOne(wrapper);
        int seq = 1;
        if (lastInbound != null) {
            String lastNo = lastInbound.getInboundNo();
            seq = Integer.parseInt(lastNo.substring(lastNo.length() - 4)) + 1;
        }
        return prefix + dateStr + String.format("%04d", seq);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound createInbound(PurchaseInbound inbound, List<PurchaseInboundItem> items) {
        inbound.setInboundNo(generateInboundNo());
        inbound.setStatus(InboundStatus.DRAFT.getCode());
        inbound.setInboundDate(LocalDate.now());
        inbound.setInboundType(1);
        inbound.setTotalQuantity(BigDecimal.ZERO);
        inbound.setTotalAmount(BigDecimal.ZERO);
        inbound.setTaxAmount(BigDecimal.ZERO);
        inbound.setTotalAmountWithTax(BigDecimal.ZERO);
        save(inbound);
        if (items != null && !items.isEmpty()) {
            for (int i = 0; i < items.size(); i++) {
                PurchaseInboundItem item = items.get(i);
                item.setInboundId(inbound.getId());
                item.setLineNo(i + 1);
                item.setTenantId(inbound.getTenantId());
                item.setPendingQuantity(item.getOrderQuantity());
                item.setInboundQuantity(BigDecimal.ZERO);
                calculateItemAmounts(item);
                inboundItemMapper.insert(item);
            }
        }
        calculateTotals(inbound.getId());
        return getById(inbound.getId());
    }

    /**
     * 由采购订单生成采购入库单（收货动作）
     *
     * <p>原实现只建了「空头」入库单（无明细、无待收数量），收货工作台点完收货得到的是一张
     * 没有商品行的草稿单，必须人工再录一遍——本次补齐为**真实收货**：</p>
     * <ol>
     *   <li>带出单据头快照（订单号/供应商/仓库/经手人/部门，取值口径与《采购单据查询》一致）；</li>
     *   <li>带出**待收**明细：仅取「订货数量 − 已收数量 &gt; 0」的行，入库数量口径 = 本次待收数量；</li>
     *   <li>入库单落 `DRAFT`，后续在《采购入库单》确认收货/质检/记账（库存写入仍走既有链路，不重复实现）。</li>
     * </ol>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound createFromOrder(Long orderId) {
        PurchaseOrder order = purchaseOrderMapper.selectById(orderId);
        if (order == null) {
            throw BusinessException.notFound("采购订单不存在: " + orderId);
        }
        // 状态前置：只有「已开始履行」的订单能收货。
        // 原实现只查订单存在 ⇒ 对已取消(4)/已完成(6)的订单也能点「收货」，生成一张 0 明细草稿入库单
        // 污染单据流（配送工作台行级「收货」原先对任何状态都渲染）。
        // 口径按 PurchaseOrderServiceImpl / 前端 ORDER_STATUS_MAP 的既有编码（**不是** enums/OrderStatus，
        // 那份枚举 4=执行中、7=已取消，与本模块实际写入的 4=已取消相矛盾且全仓无引用）。
        Integer orderStatus = order.getStatus();
        if (orderStatus != null && (orderStatus == 4 || orderStatus == 6)) {
            throw BusinessException.badRequest("采购订单已" + (orderStatus == 4 ? "取消" : "完成")
                    + "，不能再收货: " + order.getOrderNo());
        }
        PurchaseInbound inbound = new PurchaseInbound();
        inbound.setOrderId(orderId);
        inbound.setOrderNo(order.getOrderNo());
        inbound.setSupplierId(order.getSupplierId());
        inbound.setSupplierName(nameLookupMapper.findSupplierNameByOrder(orderId));
        inbound.setWarehouseId(order.getWarehouseId() != null ? order.getWarehouseId() : 1L);
        inbound.setWarehouseName(nameLookupMapper.findWarehouseName(inbound.getWarehouseId()));
        inbound.setPurchaserId(order.getPurchaserId());
        if (order.getPurchaserId() != null) {
            inbound.setPurchaserName(nameLookupMapper.findUserName(order.getPurchaserId()));
        }
        inbound.setDepartmentId(order.getDeptId());
        if (order.getDeptId() != null) {
            inbound.setDepartmentName(nameLookupMapper.findDeptName(order.getDeptId()));
        }
        inbound.setInboundDate(LocalDate.now());
        inbound.setInboundType(1);

        // 待收明细：订货数量 - 已收数量 > 0 才带出（已全部收完的行不再生成）
        List<PurchaseOrderItem> orderItems = purchaseOrderItemMapper.selectList(
                new LambdaQueryWrapper<PurchaseOrderItem>().eq(PurchaseOrderItem::getOrderId, orderId));
        List<PurchaseInboundItem> items = new ArrayList<>();
        for (PurchaseOrderItem oi : orderItems) {
            BigDecimal ordered = oi.getQuantity() == null ? BigDecimal.ZERO : oi.getQuantity();
            // 未清口径 = 订货量 − **全部未取消入库单已占用**（含草稿/待审批）。
            // 不能只看 received_quantity：草稿入库单尚未回写已收量，连续点两次会生成两张全量入库单。
            BigDecimal allocated = inboundItemMapper.sumAllocatedByOrderItemId(oi.getId());
            BigDecimal pending = ordered.subtract(allocated != null ? allocated : BigDecimal.ZERO);
            if (pending.signum() <= 0) {
                continue;
            }
            PurchaseInboundItem item = new PurchaseInboundItem();
            item.setProductId(oi.getProductId());
            item.setProductCode(oi.getProductCode());
            item.setProductName(oi.getProductName());
            item.setProductSpec(oi.getSpecification());
            item.setProductUnit(oi.getUnit());
            item.setOrderItemId(oi.getId());
            item.setOrderQuantity(pending);
            item.setUnitPrice(oi.getUnitPrice());
            item.setTaxRate(oi.getTaxRate() == null ? BigDecimal.ZERO : oi.getTaxRate());
            item.setRemark(oi.getRemark());
            items.add(item);
        }
        // 空明细拦截：订单已收满（或全部明细都已收完）时不再生成「0 明细草稿入库单」。
        // 这类单据没有任何商品行，既不能入库也不能记账，只能人工删除，是纯粹的脏数据来源。
        if (items.isEmpty()) {
            throw BusinessException.badRequest("该采购订单没有待收货明细（已收满），无需生成入库单: " + order.getOrderNo());
        }
        log.info("由采购订单生成入库单: orderId={}, orderNo={}, 待收明细 {} 行", orderId, order.getOrderNo(), items.size());
        return createInbound(inbound, items);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> importOrders(org.springframework.web.multipart.MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new cn.aiedge.common.exception.BusinessException("导入文件不能为空");
        }
        // 列序：0=供应商名 1=仓库名 2=商品名 3=数量 4=单价
        // 原实现只写「名称」：明细没有商品主键、仓库为空 ⇒ 单据建得出来但既不能入库也不能记账
        // （updateStock 直接抛「入库单未指定仓库」）。这里按名称回查主数据拿真实主键。
        int count = 0;
        List<String> errors = new ArrayList<>();
        try (var inputStream = file.getInputStream()) {
            var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(inputStream);
            var sheet = workbook.getSheetAt(0);
            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                var row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                String supplierName = cellText(row.getCell(0));
                String warehouseName = cellText(row.getCell(1));
                String productName = cellText(row.getCell(2));
                if (productName == null || productName.isBlank()) {
                    continue; // 空行跳过（不算失败）
                }
                try {
                    ImportRowLine parsed = buildImportInbound(row, supplierName, warehouseName, productName);
                    createInbound(parsed.inbound(), List.of(parsed.item()));
                    count++;
                } catch (Exception e) {
                    String msg = "第" + (i + 1) + "行: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                    errors.add(msg);
                    log.warn("导入采购入库单失败 {}", msg);
                }
            }
            workbook.close();
        } catch (cn.aiedge.common.exception.BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new cn.aiedge.common.exception.BusinessException("导入文件解析失败: " + e.getMessage());
        }
        Map<String, Object> result = new HashMap<>();
        result.put("count", count);
        result.put("failed", errors.size());
        result.put("errors", errors);
        return result;
    }

    /** 导入时单行解析结果：单据头 + 唯一明细行。 */
    private record ImportRowLine(PurchaseInbound inbound, PurchaseInboundItem item) {
    }

    /** Excel 一行 → 可落库的入库单（含真实主键的供应商 / 仓库 / 商品）。 */
    private ImportRowLine buildImportInbound(org.apache.poi.ss.usermodel.Row row,
                                             String supplierName, String warehouseName, String productName) {
        Long productId = importLookupMapper.selectProductIdByName(productName.trim());
        if (productId == null) {
            throw new cn.aiedge.common.exception.BusinessException("商品[" + productName + "]在商品档案中不存在");
        }
        if (warehouseName == null || warehouseName.isBlank()) {
            throw new cn.aiedge.common.exception.BusinessException("缺少仓库列，无法入库");
        }
        Long warehouseId = importLookupMapper.selectWarehouseIdByName(warehouseName.trim());
        if (warehouseId == null) {
            throw new cn.aiedge.common.exception.BusinessException("仓库[" + warehouseName + "]不存在");
        }
        Long supplierId = null;
        if (supplierName != null && !supplierName.isBlank()) {
            supplierId = importLookupMapper.selectPartyIdByName(supplierName.trim());
            if (supplierId == null) {
                throw new cn.aiedge.common.exception.BusinessException("供应商[" + supplierName + "]在往来单位中不存在");
            }
        }

        PurchaseInbound inbound = new PurchaseInbound();
        inbound.setSupplierId(supplierId);
        inbound.setSupplierName(supplierName);
        inbound.setWarehouseId(warehouseId);
        inbound.setWarehouseName(warehouseName.trim());
        // 租户取会话，不能写死 1（否则导入的单据会落到租户 1 名下）
        inbound.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());

        PurchaseInboundItem item = new PurchaseInboundItem();
        item.setProductId(productId);
        item.setProductName(productName.trim());
        item.setProductCode(importLookupMapper.selectProductCode(productId));
        item.setProductSpec(importLookupMapper.selectProductSpec(productId));
        item.setProductUnit(importLookupMapper.selectProductUnit(productId));
        BigDecimal qty = numeric(row.getCell(3));
        BigDecimal price = numeric(row.getCell(4));
        item.setOrderQuantity(qty == null ? BigDecimal.ZERO : qty);
        item.setUnitPrice(price == null ? BigDecimal.ZERO : price);
        item.setTaxRate(BigDecimal.ZERO);
        return new ImportRowLine(inbound, item);
    }

    /** 单元格取文本；空返回 null。 */
    private static String cellText(org.apache.poi.ss.usermodel.Cell cell) {
        if (cell == null) {
            return null;
        }
        try {
            return switch (cell.getCellType()) {
                case STRING -> cell.getStringCellValue();
                case NUMERIC -> new BigDecimal(String.valueOf(cell.getNumericCellValue())).stripTrailingZeros().toPlainString();
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    /** 单元格取数值；空/非数字返回 null。 */
    private static BigDecimal numeric(org.apache.poi.ss.usermodel.Cell cell) {
        if (cell == null) {
            return null;
        }
        try {
            return switch (cell.getCellType()) {
                case NUMERIC -> BigDecimal.valueOf(cell.getNumericCellValue());
                case STRING -> new BigDecimal(cell.getStringCellValue().trim());
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public void batchPrint(List<Long> ids, String template) {
        if (ids == null || ids.isEmpty()) {
            throw new cn.aiedge.common.exception.BusinessException("请选择要打印的入库单");
        }
        for (Long id : ids) {
            PurchaseInbound inbound = baseMapper.selectById(id);
            if (inbound == null) continue;
            int pc = (inbound.getPrintCount() != null ? inbound.getPrintCount() : 0) + 1;
            PurchaseInbound upd = new PurchaseInbound();
            upd.setId(id);
            upd.setPrintCount(pc);
            baseMapper.updateById(upd);
        }
        log.info("批量打印 {} 条入库单，模板: {}", ids.size(), template);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound updateInbound(Long inboundId, PurchaseInbound inbound, List<PurchaseInboundItem> items) {
        PurchaseInbound existing = getById(inboundId);
        if (existing == null) {
            throw new RuntimeException("入库单不存在");
        }
        if (existing.getStatus() != InboundStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的入库单可以修改");
        }
        // 他人草稿：默认不可改，需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(existing.getCreateBy())) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }
        inbound.setId(inboundId);
        updateById(inbound);
        if (items != null) {
            List<PurchaseInboundItem> existingItems = getItems(inboundId);
            for (PurchaseInboundItem oldItem : existingItems) {
                inboundItemMapper.deleteById(oldItem.getId());
            }
            for (int i = 0; i < items.size(); i++) {
                PurchaseInboundItem item = items.get(i);
                item.setInboundId(inboundId);
                item.setLineNo(i + 1);
                item.setTenantId(existing.getTenantId());
                item.setPendingQuantity(item.getOrderQuantity());
                item.setInboundQuantity(BigDecimal.ZERO);
                calculateItemAmounts(item);
                inboundItemMapper.insert(item);
            }
        }
        calculateTotals(inboundId);
        return getById(inboundId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound submitForApproval(Long inboundId) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        // 外链同步来的是**只读镜像**：审批在源平台完成，本系统不得再走一遍
        assertNotFromSync(inbound);
        if (inbound.getStatus() != InboundStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的入库单可以提交审批");
        }
        // 提交他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(inbound.getCreateBy())) {
            throw BusinessException.forbidden("无权提交他人的草稿");
        }
        inbound.setStatus(InboundStatus.PENDING_APPROVAL.getCode());
        updateById(inbound);
        return inbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound approve(Long inboundId, Long approverId, String note) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        // ⚠️ 审批动作也必须堵：源端「审核中」的入库单同步进来**正是 status=1（待审批）**，
        // 只在「提交审批」处拦截的话，它照样能从待审批列表被点掉。
        assertNotFromSync(inbound);
        if (inbound.getStatus() != InboundStatus.PENDING_APPROVAL.getCode()) {
            throw new RuntimeException("只有待审批状态的入库单可以审批");
        }
        inbound.setStatus(InboundStatus.APPROVED.getCode());
        inbound.setApprovedBy(approverId);
        inbound.setApprovedTime(LocalDateTime.now());
        inbound.setApprovedNote(note);
        updateById(inbound);
        return inbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound reject(Long inboundId, String reason) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        // 同 approve：拒绝也是审批动作，同步单不得在本系统被判（会盖掉源平台的结论）
        assertNotFromSync(inbound);
        if (inbound.getStatus() != InboundStatus.PENDING_APPROVAL.getCode()) {
            throw new RuntimeException("只有待审批状态的入库单可以拒绝");
        }
        inbound.setStatus(InboundStatus.DRAFT.getCode());
        inbound.setRemark(reason);
        updateById(inbound);
        return inbound;
    }

    /**
     * 外链同步来的单据是**只读镜像**：审批在源平台完成，本系统不得再走一遍。
     *
     * <p>用户口径（2026-10-15）：「**谁录的单谁审**」—— 源平台的单据由源平台审，本系统只做镜像；
     * 本系统自己录的单才在本系统审。该规则与切换阶段无关。</p>
     *
     * <p><b>为什么采购入库必须堵在这里</b>：同步引擎把 ql361 的「草稿(10) / 审核中(11)」翻成我们的
     * {@code 0 草稿 / 1 待审批}（见 {@code ql361_mapping.STATUS_SEMANTIC_BY_TABLE}），这类单据是真实
     * 存在的（t4db 实测有外链来源、status=0 的入库单）。放行它一路走到 {@code confirmWarehouse}
     * 就会调 {@code PurchaseAccountingService} 再记一笔「应付 + 凭证」，而 ql361 那张凭证也已随同步
     * 进来 ⇒ **同一笔业务两条凭证、应付翻倍**。</p>
     *
     * <p>判定看 {@code ext_info._source}（同步引擎写入；本系统录的单为 NULL），
     * 见 {@link cn.aiedge.base.utils.SyncOriginMarker}。取不到该标记时一律放行 ——
     * 宁可漏拦，不可误拦本系统自己录的单。</p>
     */
    private void assertNotFromSync(PurchaseInbound inbound) {
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(inbound.getExtInfo())) {
            throw BusinessException.badRequest(
                    "该入库单来自外链同步（" + cn.aiedge.base.utils.SyncOriginMarker.sourceLabel(inbound.getExtInfo())
                            + "），审批在源平台完成，本系统不支持重复审批");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound receive(Long inboundId, Long receiverId) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        if (inbound.getStatus() != InboundStatus.APPROVED.getCode()) {
            throw new RuntimeException("只有已审批状态的入库单可以收货");
        }
        inbound.setStatus(InboundStatus.RECEIVED.getCode());
        inbound.setReceivedBy(receiverId);
        inbound.setReceivedTime(LocalDateTime.now());
        inbound.setActualArrivalTime(LocalDateTime.now());
        updateById(inbound);
        return inbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInboundItem receiveItem(Long itemId, BigDecimal inboundQuantity, String qualityNote) {
        PurchaseInboundItem item = inboundItemMapper.selectById(itemId);
        if (item == null) {
            throw new RuntimeException("入库明细不存在");
        }
        PurchaseInbound inbound = getById(item.getInboundId());
        if (inbound.getStatus() != InboundStatus.RECEIVED.getCode()) {
            throw new RuntimeException("只有已收货状态的入库单可以处理明细");
        }
        item.setInboundQuantity(inboundQuantity);
        item.setPendingQuantity(item.getOrderQuantity().subtract(inboundQuantity));
        item.setQualityNote(qualityNote);
        calculateItemAmounts(item);
        inboundItemMapper.updateById(item);
        calculateTotals(item.getInboundId());
        return inboundItemMapper.selectById(itemId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound qualityCheck(Long inboundId, Long checkerId, String result) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        if (inbound.getStatus() != InboundStatus.RECEIVED.getCode()) {
            throw new RuntimeException("只有已收货状态的入库单可以质检");
        }
        inbound.setStatus(InboundStatus.QUALITY_CHECKED.getCode());
        inbound.setQualityCheckedBy(checkerId);
        inbound.setQualityCheckedTime(LocalDateTime.now());
        inbound.setQualityCheckResult(result);
        updateById(inbound);
        return inbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound confirmWarehouse(Long inboundId, Long confirmerId) {
        return confirmWarehouse(inboundId, confirmerId, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound confirmWarehouse(Long inboundId, Long confirmerId,
                                            List<PurchaseInboundItem> serialPayload) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        if (inbound.getStatus() != InboundStatus.QUALITY_CHECKED.getCode()) {
            throw new RuntimeException("只有已质检状态的入库单可以确认入库");
        }
        // 未检不入库门禁(强制开启)：来源采购订单质检未通过(PASS/CONCESSION)则拦截
        if (StringUtils.hasText(inbound.getOrderNo())
                && !qualityInspectionService.hasPassed("PURCHASE_ORDER", inbound.getOrderNo(), null)) {
            throw new RuntimeException("该采购订单未质检通过，禁止入库，请先完成质检");
        }
        // 业财直调：收货入库完成产生应付及库存凭证（对标Odoo bill on receipt）
        BigDecimal payableAmount = inbound.getTotalAmountWithTax() != null
                ? inbound.getTotalAmountWithTax()
                : (inbound.getTotalAmount() != null ? inbound.getTotalAmount() : BigDecimal.ZERO);

        // ⚠️ 结算口径预检：协议约定「账期结算」却缺天数/方向 ⇒ **拒单**（DOMAIN-MODEL §13.3 铁律②）。
        // 必须放在这里、并且是记账的 try/catch **之外** —— 下面那一段的语义是
        // "记账失败不阻断单据"，会把拒单理由一并吞掉，等于没拒。
        // 位置刻意选在状态变更之前：此时入库单状态、库存都还没动，拒单不留任何痕迹。
        if (inbound.getSupplierId() != null && payableAmount.compareTo(BigDecimal.ZERO) > 0) {
            purchaseAccountingService.assertSettlementResolvable(
                    String.valueOf(inbound.getSupplierId()), inbound.getInboundDate());
        }

        // 超收门禁：本单收货后累计收货量不得超过订单行订货量（对标 SAP 的 over-delivery tolerance，
        // 本项目先按 0 容差处理；需要容差时再加配置）。
        assertNotOverReceived(inboundId);
        inbound.setStatus(InboundStatus.WAREHOUSE_CONFIRMED.getCode());
        inbound.setWarehouseConfirmedBy(confirmerId);
        inbound.setWarehouseConfirmedTime(LocalDateTime.now());
        updateById(inbound);
        // 库存事件与序列号登记在同一事务：序列号校验失败会连同上面的状态变更、库存事件一起回滚。
        updateStock(inboundId, serialPayload);
        // 与 updateStock 同源：确认入库即回写源采购订单的已收数量（取消时 reverseStock 对称回冲）
        writeBackOrderReceivedQuantity(inboundId, false);

        // businessDate 必须传单据的业务日期（入库/收货日期）：协议账期按「下单那一刻生效的版本」算，
        // 到期日 = 业务日期 + 约定天数，不许用 LocalDate.now() 顶替（补录单据会随日历漂移）
        if (inbound.getSupplierId() != null && payableAmount.compareTo(BigDecimal.ZERO) > 0) {
            try {
                purchaseAccountingService.createPayableOnReceipt(
                        inbound.getId(), inbound.getInboundNo(),
                        String.valueOf(inbound.getSupplierId()), inbound.getSupplierName(),
                        payableAmount, inbound.getInboundDate());
            } catch (Exception e) {
                log.error("采购收货自动记账失败，入库单ID={}, 原因={}", inboundId, e.getMessage(), e);
                // 记账失败不影响入库确认
            }
        }
        return inbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound complete(Long inboundId) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        if (inbound.getStatus() != InboundStatus.WAREHOUSE_CONFIRMED.getCode()) {
            throw new RuntimeException("只有已入库状态的入库单可以完成");
        }
        inbound.setStatus(InboundStatus.COMPLETED.getCode());
        inbound.setCompletedBy(inbound.getCreateBy());
        inbound.setCompletedTime(LocalDateTime.now());
        updateById(inbound);
        return inbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInbound cancel(Long inboundId, String reason) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        // 同步镜像单只读；已取消不可重复取消（否则会重复回冲库存/已收数量）。
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(inbound.getExtInfo())) {
            throw cn.aiedge.common.exception.BusinessException.badRequest(
                    "该入库单来自外链同步，只读；取消请在源平台操作");
        }
        if (inbound.getStatus() == InboundStatus.CANCELLED.getCode()) {
            throw cn.aiedge.common.exception.BusinessException.badRequest("入库单已取消，不能重复取消");
        }
        if (inbound.getStatus() == InboundStatus.COMPLETED.getCode()) {
            throw new RuntimeException("已完成的入库单不能取消");
        }
        // 已确认入库的单据库存已回写，取消前必须先回冲，避免库存虚增
        if (inbound.getStatus() >= InboundStatus.WAREHOUSE_CONFIRMED.getCode()) {
            reverseStock(inboundId);
            // 与 confirmWarehouse 对称：订单已收数量一并回冲
            writeBackOrderReceivedQuantity(inboundId, true);
        }
        inbound.setStatus(InboundStatus.CANCELLED.getCode());
        inbound.setRemark(reason);
        updateById(inbound);
        return inbound;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void calculateTotals(Long inboundId) {
        BigDecimal totalQuantity = inboundItemMapper.sumInboundQuantityByInboundId(inboundId);
        BigDecimal totalAmount = inboundItemMapper.sumLineAmountByInboundId(inboundId);
        BigDecimal taxAmount = inboundItemMapper.sumTaxAmountByInboundId(inboundId);
        BigDecimal totalAmountWithTax = inboundItemMapper.sumLineTotalByInboundId(inboundId);
        PurchaseInbound inbound = getById(inboundId);
        inbound.setTotalQuantity(totalQuantity != null ? totalQuantity : BigDecimal.ZERO);
        inbound.setTotalAmount(totalAmount != null ? totalAmount : BigDecimal.ZERO);
        inbound.setTaxAmount(taxAmount != null ? taxAmount : BigDecimal.ZERO);
        inbound.setTotalAmountWithTax(totalAmountWithTax != null ? totalAmountWithTax : BigDecimal.ZERO);
        updateById(inbound);
    }

    @Override
    public List<PurchaseInboundItem> getItems(Long inboundId) {
        return inboundItemMapper.selectByInboundId(inboundId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInboundItem addItem(Long inboundId, PurchaseInboundItem item) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        if (inbound.getStatus() != InboundStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的入库单可以添加明细");
        }
        List<PurchaseInboundItem> existingItems = getItems(inboundId);
        item.setInboundId(inboundId);
        item.setLineNo(existingItems.size() + 1);
        item.setTenantId(inbound.getTenantId());
        item.setPendingQuantity(item.getOrderQuantity());
        item.setInboundQuantity(BigDecimal.ZERO);
        calculateItemAmounts(item);
        inboundItemMapper.insert(item);
        calculateTotals(inboundId);
        return item;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInboundItem updateItem(Long itemId, PurchaseInboundItem item) {
        PurchaseInboundItem existing = inboundItemMapper.selectById(itemId);
        if (existing == null) {
            throw new RuntimeException("入库明细不存在");
        }
        PurchaseInbound inbound = getById(existing.getInboundId());
        if (inbound.getStatus() != InboundStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的入库单可以修改明细");
        }
        item.setId(itemId);
        item.setPendingQuantity(item.getOrderQuantity());
        calculateItemAmounts(item);
        inboundItemMapper.updateById(item);
        calculateTotals(existing.getInboundId());
        return inboundItemMapper.selectById(itemId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeItem(Long itemId) {
        PurchaseInboundItem item = inboundItemMapper.selectById(itemId);
        if (item == null) {
            throw new RuntimeException("入库明细不存在");
        }
        PurchaseInbound inbound = getById(item.getInboundId());
        if (inbound.getStatus() != InboundStatus.DRAFT.getCode()) {
            throw new RuntimeException("只有草稿状态的入库单可以删除明细");
        }
        inboundItemMapper.deleteById(itemId);
        calculateTotals(item.getInboundId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteInbounds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        for (Long id : ids) {
            PurchaseInbound inbound = getById(id);
            if (inbound == null) {
                throw BusinessException.notFound("入库单不存在: " + id);
            }
            // 只有草稿可删：已审批/已收货/已入库的单据已经参与库存与应付，删除即账实不符
            if (!InboundStatus.DRAFT.getCode().equals(inbound.getStatus())) {
                throw BusinessException.badRequest("只有草稿状态的入库单才能删除，当前状态: "
                        + statusDesc(inbound.getStatus()));
            }
            // 删除他人草稿等同于修改他人草稿
            if (!docOwnershipGuard.canEditDraft(inbound.getCreateBy())) {
                throw BusinessException.forbidden("无权删除他人的草稿");
            }
            // 级联软删明细，避免孤儿明细
            LambdaQueryWrapper<PurchaseInboundItem> wrapper = new LambdaQueryWrapper<>();
            wrapper.eq(PurchaseInboundItem::getInboundId, id);
            inboundItemMapper.delete(wrapper);
            removeById(id);
        }
        return true;
    }

    /** 状态码 → 中文描述（删除失败文案用） */
    private String statusDesc(Integer status) {
        if (status == null) {
            return "未知";
        }
        for (InboundStatus s : InboundStatus.values()) {
            if (s.getCode().equals(status)) {
                return s.getDesc();
            }
        }
        return "未知(" + status + ")";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStock(Long inboundId) {
        updateStock(inboundId, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStock(Long inboundId, List<PurchaseInboundItem> serialPayload) {
        List<PurchaseInboundItem> items = getItems(inboundId);
        // 明细表没有 serial_no 列：把确认入库请求携带的序列号按明细行合并回来。
        mergeSerialNos(items, serialPayload);
        PurchaseInbound inbound = getById(inboundId);
        Long warehouseId = inbound.getWarehouseId();
        if (warehouseId == null) {
            throw new RuntimeException("入库单未指定仓库，无法回写库存");
        }
        // 单据内一次预取商品档案，避免逐行 N+1；校验在明细循环内、发事件前完成。
        Map<Long, Product> products = productFeatureValidator.prefetch(
                items.stream().map(PurchaseInboundItem::getProductId).toList());
        for (PurchaseInboundItem item : items) {
            BigDecimal qty = item.getInboundQuantity();
            if (qty != null && qty.compareTo(BigDecimal.ZERO) > 0 && item.getProductId() != null) {
                productFeatureValidator.validateStockMovement(
                        products.get(item.getProductId()), item.getBatchNo(),
                        toLocalDate(item.getProductionDate()), toLocalDate(item.getValidityDate()),
                        "采购入库");
                // 成本随事件一起入账（审计 A2）：优先取费用分摊后的 unit_cost，未分摊时退回采购单价 unit_price。
                // 不带成本的话，erp_stock.unit_price 永远进不了采购价 —— 移动加权平均拿不到输入，
                // 出库成本与毛利整条链跟着错（这是 A 组「钱与货」的第一个缺口）。
                BigDecimal cost = resolveInboundCost(item);
                // 库存收敛：仓库入库改由 WMS InventoryService 统一过账（唯一写入口），不再直写 erp_stock
                applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                        InventoryChangeEvent.ChangeType.INCREASE, item.getProductId(), warehouseId, null,
                        item.getBatchNo(), qty, "PURCHASE_INBOUND", inboundId, item.getId(),
                        inbound.getInboundNo(), null, null, cost,
                        // 批次/效期随事件进入批次台账；明细没有时传 null，由台账按保质期推导
                        toLocalDate(item.getProductionDate()), toLocalDate(item.getValidityDate())));
                log.info("采购入库触发库存入账事件: 入库单ID={}, 产品ID={}, 数量={}, 成本单价={}",
                        inboundId, item.getProductId(), qty, cost);

                // 序列号登记：必须在库存事件之后、同一事务内。仅序列号商品会真正处理；
                // serialNos 为空时由 SerialCaptureService 抛出「序列号必填」，让整单回滚。
                serialCaptureService.captureInbound(new SerialCaptureCommand()
                        .setProduct(products.get(item.getProductId()))
                        .setQuantity(qty)
                        .setSerialNos(item.getSerialNos())
                        .setScene("采购入库")
                        .setSourceType("PURCHASE_INBOUND")
                        .setSourceId(inboundId)
                        .setSourceItemId(item.getId())
                        .setSourceNo(inbound.getInboundNo())
                        .setWarehouseId(warehouseId)
                        .setWarehouseName(inbound.getWarehouseName())
                        .setLocationId(item.getWarehouseLocationId() == null
                                ? null : item.getWarehouseLocationId().longValue())
                        .setLocationName(item.getWarehouseLocationCode())
                        .setBatchNo(item.getBatchNo())
                        .setPurchaseOrderId(inbound.getOrderId())
                        .setPurchaseOrderNo(inbound.getOrderNo())
                        .setOperatorId(inbound.getWarehouseConfirmedBy() != null
                                ? String.valueOf(inbound.getWarehouseConfirmedBy())
                                : (inbound.getCreateBy() == null
                                        ? null : String.valueOf(inbound.getCreateBy())))
                        .setOperatorName(inbound.getPurchaserName()));
            }
        }
    }

    /**
     * 把请求体携带的序列号合并到数据库明细上。
     *
     * <p>匹配顺序：明细行 ID → lineNo。两者都没带的行不会被覆盖，从而保留
     * 「未传 serialNos」的语义（序列号商品会在采集服务里被拦截）。</p>
     */
    private void mergeSerialNos(List<PurchaseInboundItem> items,
                                List<PurchaseInboundItem> serialPayload) {
        if (items == null || items.isEmpty() || serialPayload == null || serialPayload.isEmpty()) {
            return;
        }
        Map<Long, List<String>> byId = new HashMap<>();
        Map<Integer, List<String>> byLineNo = new HashMap<>();
        for (PurchaseInboundItem payload : serialPayload) {
            if (payload == null) {
                continue;
            }
            if (payload.getId() != null) {
                byId.put(payload.getId(), payload.getSerialNos());
            } else if (payload.getLineNo() != null) {
                byLineNo.put(payload.getLineNo(), payload.getSerialNos());
            }
        }
        for (PurchaseInboundItem item : items) {
            List<String> serialNos = item.getId() == null ? null : byId.get(item.getId());
            if (serialNos == null && item.getLineNo() != null) {
                serialNos = byLineNo.get(item.getLineNo());
            }
            if (serialNos != null) {
                item.setSerialNos(serialNos);
            }
        }
    }

    /** {@link java.time.LocalDateTime} → {@link java.time.LocalDate}（明细日期字段兼容两种类型）。 */
    private java.time.LocalDate toLocalDate(java.time.LocalDateTime value) {
        return value == null ? null : value.toLocalDate();
    }

    /**
     * 入库明细的**核定成本单价**（库存入账用，审计 A2）。
     *
     * <p>口径：优先 `unit_cost`（费用分摊后成本，当前普遍为 0 = 未分摊），
     * 未分摊时退回 `unit_price`（采购单价，即 Odoo 的「收货即按 PO 价入层」口径）。
     * 两者都取不到时返回 null —— 让库存侧保留原单价，而不是按 0 参与移动加权
     * （按 0 加权会把已算对的平均成本稀释成错数）。</p>
     */
    private BigDecimal resolveInboundCost(PurchaseInboundItem item) {
        if (item.getUnitCost() != null && item.getUnitCost().compareTo(BigDecimal.ZERO) > 0) {
            return item.getUnitCost();
        }
        if (item.getUnitPrice() != null && item.getUnitPrice().compareTo(BigDecimal.ZERO) > 0) {
            return item.getUnitPrice();
        }
        return null;
    }

    /**
     * 取消已入库单据时的库存回冲（按已入库数量扣减）
     */
    private void reverseStock(Long inboundId) {
        // 刻意不处理序列号（保持现状）：回冲只减数量，不回滚 serial_number / 流水。
        // 否则历史单据可能因序列号已被出库核销而无法取消；序列号作废/退回应走后续
        // 独立的退货或序列号调整流程。
        List<PurchaseInboundItem> items = getItems(inboundId);
        PurchaseInbound inbound = getById(inboundId);
        Long warehouseId = inbound.getWarehouseId();
        for (PurchaseInboundItem item : items) {
            BigDecimal qty = item.getInboundQuantity();
            if (qty != null && qty.compareTo(BigDecimal.ZERO) > 0 && item.getProductId() != null && warehouseId != null) {
                // 与 updateStock 对称：反向回冲同样走 WMS 唯一写入口（发事件），不再直写 erp_stock。
                // 此前正向走 WMS 双写、反向只写 ERP 单轨，每次「取消入库」都会制造一次单向漂移（2026-09-20 修复）
                // 回冲只减数量，不参与成本重算（unitPrice 传 null —— 出库不会改变移动平均单价）
                applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                        InventoryChangeEvent.ChangeType.DECREASE, item.getProductId(), warehouseId, null,
                        item.getBatchNo(), qty, "PURCHASE_INBOUND_CANCEL", inboundId, item.getId(),
                        inbound.getInboundNo(), null, null, null,
                        toLocalDate(item.getProductionDate()), toLocalDate(item.getValidityDate())));
                log.info("采购入库取消回冲库存(WMS 过账): 入库单ID={}, 产品ID={}, 仓库ID={}, 数量={}",
                        inboundId, item.getProductId(), warehouseId, qty);
            }
        }
    }

    /**
     * 回写/回冲源采购订单明细的「已收数量」。
     *
     * <p><b>为什么必须有</b>：此前「已收数量」唯一写方是 WMS 的 HTTP 收货回调
     * （{@code POST /api/erp/purchase/order/received}）。从「来源订单」下推生成的入库单，
     * 在 ERP 侧走完确认入库后订单已收数量纹丝不动 ⇒ 同一张订单可以被反复下推成多张入库单，
     * 造成**库存与应付双计**（2026-09-22 审计 P0）。这里补上 ERP 侧的对称写入口。</p>
     *
     * <p>定位优先级：明细上的 {@code orderItemId}（由 createFromOrder 写入）→ 退化为
     * 「订单 + 商品」匹配（历史数据没有 orderItemId）。</p>
     *
     * @param reverse true=取消入库时回冲（减），false=确认入库时累加
     */
    private void writeBackOrderReceivedQuantity(Long inboundId, boolean reverse) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null || inbound.getOrderId() == null) {
            return; // 无源订单（直接录入的入库单）无需回写
        }
        // 外链同步的采购订单以源端已收数量为准，本地重算会覆盖源端更完整的数据。
        PurchaseOrder sourceOrder = purchaseOrderMapper.selectById(inbound.getOrderId());
        if (sourceOrder == null
                || cn.aiedge.base.utils.SyncOriginMarker.isFromSync(sourceOrder.getExtInfo())) {
            return;
        }
        BigDecimal orderedTotal = BigDecimal.ZERO;
        BigDecimal receivedTotal = BigDecimal.ZERO;
        for (PurchaseOrderItem oi : purchaseOrderItemMapper.selectByOrderId(inbound.getOrderId())) {
            BigDecimal received = inboundItemMapper.sumReceivedByOrderItemId(oi.getId());
            BigDecimal receivedSafe = received != null ? received : BigDecimal.ZERO;
            purchaseOrderItemMapper.setReceivedQuantity(oi.getId(), receivedSafe);
            orderedTotal = orderedTotal.add(oi.getQuantity() != null ? oi.getQuantity() : BigDecimal.ZERO);
            receivedTotal = receivedTotal.add(receivedSafe);
        }
        int status;
        if (receivedTotal.signum() <= 0) {
            status = 2; // 已审批/待收货
        } else if (receivedTotal.compareTo(orderedTotal) < 0) {
            status = 5; // 履行中（部分收货）
        } else {
            status = 6; // 已完成
        }
        purchaseOrderMapper.updateReceiptFulfillment(
                inbound.getOrderId(), receivedTotal, status, LocalDateTime.now());
        log.info("采购入库{}源订单已收数量(绝对值): 入库单ID={}, 订单ID={}, 已收 {} / 订货 {}",
                reverse ? "重算" : "回写", inboundId, inbound.getOrderId(), receivedTotal, orderedTotal);
    }

    /**
     * 超收校验：本单尚未置为“已入库”，因此该单数量还没计入 {@code sumReceivedByOrderItemId}。
     * 累计收货 = 其他入库单已收 + 本单数量，超过订单行订货量即拒绝。
     */
    private void assertNotOverReceived(Long inboundId) {
        PurchaseInbound inbound = getById(inboundId);
        if (inbound == null || inbound.getOrderId() == null) {
            return;
        }
        Map<Long, BigDecimal> thisQtyByOrderItem = new java.util.HashMap<>();
        for (PurchaseInboundItem item : getItems(inboundId)) {
            if (item.getOrderItemId() == null) {
                continue;
            }
            BigDecimal qty = item.getInboundQuantity() != null ? item.getInboundQuantity() : BigDecimal.ZERO;
            thisQtyByOrderItem.merge(item.getOrderItemId(), qty, BigDecimal::add);
        }
        for (Map.Entry<Long, BigDecimal> entry : thisQtyByOrderItem.entrySet()) {
            PurchaseOrderItem oi = purchaseOrderItemMapper.selectById(entry.getKey());
            if (oi == null) {
                continue;
            }
            BigDecimal ordered = oi.getQuantity() != null ? oi.getQuantity() : BigDecimal.ZERO;
            BigDecimal already = inboundItemMapper.sumReceivedByOrderItemId(entry.getKey());
            BigDecimal total = (already != null ? already : BigDecimal.ZERO).add(entry.getValue());
            if (total.compareTo(ordered) > 0) {
                throw cn.aiedge.common.exception.BusinessException.badRequest(String.format(
                        "商品「%s」累计收货 %.2f 超过订单订货量 %.2f",
                        oi.getProductName(), total, ordered));
            }
        }
    }

    private void calculateItemAmounts(PurchaseInboundItem item) {
        BigDecimal quantity = item.getInboundQuantity() != null ? item.getInboundQuantity() : BigDecimal.ZERO;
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