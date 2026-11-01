package cn.aiedge.erp.sale.preorder.service;

import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.erp.sale.preorder.dto.SalePreOrderDetailDTO;
import cn.aiedge.erp.sale.preorder.entity.SalePreOrder;
import cn.aiedge.erp.sale.preorder.entity.SalePreOrderItem;
import cn.aiedge.erp.sale.preorder.mapper.SalePreOrderItemMapper;
import cn.aiedge.erp.sale.preorder.mapper.SalePreOrderMapper;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.entity.SaleOrderItem;
import cn.aiedge.erp.sale.mapper.SaleOrderItemMapper;
import cn.aiedge.erp.sale.mapper.SaleOrderMapper;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.ProductCategory;
import cn.aiedge.erp.stock.entity.Warehouse;
import cn.aiedge.erp.stock.mapper.ProductCategoryMapper;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.WarehouseMapper;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SalePreOrderServiceImpl extends ServiceImpl<SalePreOrderMapper, SalePreOrder>
        implements SalePreOrderService {

    private final SalePreOrderItemMapper itemMapper;
    private final ProductMapper productMapper;
    private final WarehouseMapper warehouseMapper;
    private final PartyMapper partyMapper;
    private final BizNumberGeneratorService bizNumberGeneratorService;
    private final SaleOrderMapper saleOrderMapper;
    private final SaleOrderItemMapper saleOrderItemMapper;
    private final ProductCategoryMapper productCategoryMapper;
    private final SysUserMapper sysUserMapper;
    /** 审计 D1：服务端唯一取价入口；预订货明细单价不再直接吃前端 unitPrice */
    private final cn.aiedge.erp.pricing.service.PricingService pricingService;
    /** 单据归属权限（默认只看自己经手/无归属的历史单据）。 */
    private final DocOwnershipGuard docOwnershipGuard;

    /** 草稿状态值（与预订单全表口径一致：0 草稿 / 1 待审批 / 2 已审批 / 3 部分订货 / 4 已订货）。 */
    private static final int STATUS_DRAFT = 0;

    /**
     * 单据归属范围（预订单/预订货单）。
     *
     * <p>默认只看自己经手/无归属（历史数据）的单据：他人草稿需要
     * {@code doc:draft:view-others}，他人非草稿需要 {@code doc:view-others}。</p>
     */
    private void applyDocOwnershipScope(LambdaQueryWrapper<SalePreOrder> wrapper) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            return;
        }
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            // create_by 为空的历史单据按「无归属」放行，避免权限上线后存量单据全部消失
            w.isNull(SalePreOrder::getCreateBy);
            if (me != null) {
                w.or().eq(SalePreOrder::getCreateBy, me);
            }
            if (viewOthersDraft) {
                w.or().eq(SalePreOrder::getStatus, STATUS_DRAFT);
            }
            if (viewOthers) {
                w.or().ne(SalePreOrder::getStatus, STATUS_DRAFT);
            }
        });
    }

    /**
     * 导出范围（预订单）：没有 {@code doc:export-others} 时，导出文件只包含
     * 本人经手或 {@code create_by} 为空的历史单据。
     *
     * <p>与查看范围是 AND 关系：查看他人单据的权限不能替代导出授权。</p>
     */
    private void applyDocExportScope(LambdaQueryWrapper<SalePreOrder> wrapper) {
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            w.isNull(SalePreOrder::getCreateBy);
            if (me != null) {
                w.or().eq(SalePreOrder::getCreateBy, me);
            }
        });
    }

    @Override
    public Page<SalePreOrder> pageList(String keyword, Long customerId, String customerName,
                                       String handlerName, String deptName,
                                       Integer[] status, Integer settlementStatus,
                                       String depositDeadlineStart, String depositDeadlineEnd,
                                       String startDate, String endDate,
                                       String warehouseName, String creatorName,
                                       String auditorName, Integer saleType, String remark,
                                       BigDecimal extNum1, BigDecimal extNum2,
                                       String extText1, String extText2, String extText3,
                                       String productAttribute,
                                       int pageNum, int pageSize, boolean forExport) {
        // 导出场景：基础导出权是前提，没有 doc:export 时连自己的单据也不允许导出
        if (forExport && !docOwnershipGuard.canExportBasic()) {
            throw BusinessException.forbidden("无权导出单据");
        }
        LambdaQueryWrapper<SalePreOrder> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SalePreOrder::getDeleted, 0);
        // 单据归属：列表与导出（导出复用本方法）统一查看口径
        applyDocOwnershipScope(wrapper);
        // 导出场景：无 doc:export-others 时再收紧到本人/无归属，查看权限不放宽导出
        if (forExport && !docOwnershipGuard.canExportOthers()) {
            applyDocExportScope(wrapper);
        }

        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(SalePreOrder::getOrderNo, keyword)
                    .or().like(SalePreOrder::getCustomerName, keyword));
        }
        if (customerId != null) wrapper.eq(SalePreOrder::getCustomerId, customerId);
        if (StringUtils.hasText(customerName)) wrapper.like(SalePreOrder::getCustomerName, customerName);
        if (StringUtils.hasText(handlerName)) wrapper.like(SalePreOrder::getHandlerName, handlerName);
        if (StringUtils.hasText(deptName)) wrapper.like(SalePreOrder::getDeptName, deptName);
        if (StringUtils.hasText(warehouseName)) wrapper.like(SalePreOrder::getWarehouseName, warehouseName);
        if (StringUtils.hasText(creatorName)) wrapper.like(SalePreOrder::getCreatorName, creatorName);
        if (StringUtils.hasText(auditorName)) wrapper.like(SalePreOrder::getAuditorName, auditorName);
        if (saleType != null) wrapper.eq(SalePreOrder::getSaleType, saleType);
        if (StringUtils.hasText(remark)) wrapper.like(SalePreOrder::getRemark, remark);
        if (extNum1 != null) wrapper.eq(SalePreOrder::getExtNum1, extNum1);
        if (extNum2 != null) wrapper.eq(SalePreOrder::getExtNum2, extNum2);
        if (StringUtils.hasText(extText1)) wrapper.like(SalePreOrder::getExtText1, extText1);
        if (StringUtils.hasText(extText2)) wrapper.like(SalePreOrder::getExtText2, extText2);
        if (StringUtils.hasText(extText3)) wrapper.like(SalePreOrder::getExtText3, extText3);
        if (status != null && status.length > 0) wrapper.in(SalePreOrder::getStatus, Arrays.asList(status));
        if (settlementStatus != null) wrapper.eq(SalePreOrder::getSettlementStatus, settlementStatus);
        if (StringUtils.hasText(depositDeadlineStart))
            wrapper.ge(SalePreOrder::getDepositDeadline, LocalDate.parse(depositDeadlineStart));
        if (StringUtils.hasText(depositDeadlineEnd))
            wrapper.le(SalePreOrder::getDepositDeadline, LocalDate.parse(depositDeadlineEnd));
        if (StringUtils.hasText(startDate)) wrapper.ge(SalePreOrder::getOrderDate, LocalDate.parse(startDate));
        if (StringUtils.hasText(endDate)) wrapper.le(SalePreOrder::getOrderDate, LocalDate.parse(endDate));
        // 商品行属性：按明细命中过滤（主表无该列，用 EXISTS 关联明细）
        if (StringUtils.hasText(productAttribute)) {
            wrapper.exists("SELECT 1 FROM erp_sale_pre_order_item i "
                    + "WHERE i.order_id = erp_sale_pre_order.id AND i.deleted = 0 "
                    + "AND i.product_attribute = {0}", productAttribute);
        }

        wrapper.orderByDesc(SalePreOrder::getCreateTime).orderByDesc(SalePreOrder::getId);
        return page(new Page<>(pageNum, pageSize), wrapper);
    }

    @Override
    public Page<Map<String, Object>> pageDetail(String keyword, Long customerId, String customerName,
                                                 String handlerName, String deptName,
                                                 String orderNo, Integer[] status,
                                                 Integer settlementStatus, Long categoryId,
                                                 String startDate, String endDate,
                                                 String creatorName, String auditorName,
                                                 Integer saleType, String productAttribute,
                                                 String remark, String itemRemark, Boolean gift,
                                                 int pageNum, int pageSize) {
        // 使用数据库层JOIN分页查询（符合生产级ERP标准）
        Page<Map<String, Object>> page = new Page<>(pageNum, pageSize);
        List<Integer> statusList = status != null ? Arrays.asList(status) : null;
        // 商品分类树 → 该节点及其全部子孙分类ID（左侧分类树下钻真实生效）
        List<Long> categoryIds = resolveCategoryScope(categoryId);

        // 调用自定义Mapper的JOIN查询
        // tenant_id 由 MyBatis-Plus TenantLineInnerInterceptor 自动注入
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        IPage<SalePreOrderDetailDTO> result = itemMapper.selectDetailPage(
            page,
            viewOthers && viewOthersDraft,
            SecurityUtils.getCurrentUserId(),
            viewOthers,
            viewOthersDraft,
            keyword,
            customerId,
            customerName,
            handlerName,
            deptName,
            orderNo,
            statusList,
            settlementStatus,
            startDate,
            endDate,
            productAttribute,
            gift,
            creatorName,
            auditorName,
            saleType,
            remark,
            itemRemark,
            categoryIds
        );

        // 转换为Map格式
        List<Map<String, Object>> records = result.getRecords().stream()
            .map(dto -> {
                Map<String, Object> map = new LinkedHashMap<>();
                // 使用BeanUtils或手动映射
                map.put("id", dto.getId());
                map.put("orderId", dto.getOrderId());
                map.put("lineNo", dto.getLineNo());
                map.put("orderNo", dto.getOrderNo());
                map.put("orderDate", dto.getOrderDate());
                map.put("status", dto.getStatus());
                map.put("customerId", dto.getCustomerId());
                map.put("customerName", dto.getCustomerName());
                map.put("customerCode", dto.getCustomerCode());
                map.put("customerLevel", dto.getCustomerLevel());
                map.put("warehouseName", dto.getWarehouseName());
                map.put("handlerName", dto.getHandlerName());
                map.put("deptName", dto.getDeptName());
                map.put("saleType", dto.getSaleType());
                map.put("receiverName", dto.getReceiverName());
                map.put("receiverPhone", dto.getReceiverPhone());
                map.put("shippingAddress", dto.getShippingAddress());
                map.put("productId", dto.getProductId());
                map.put("productName", dto.getProductName());
                map.put("productCode", dto.getProductCode());
                map.put("barcode", dto.getBarcode());
                map.put("specification", dto.getSpecification());
                map.put("model", dto.getModel());
                map.put("origin", dto.getOrigin());
                map.put("brand", dto.getBrand());
                map.put("unit", dto.getUnit());
                map.put("pricingUnit", dto.getPricingUnit());
                map.put("smallUnit", dto.getSmallUnit());
                map.put("quantity", dto.getQuantity());
                map.put("unitPrice", dto.getUnitPrice());
                map.put("amount", dto.getAmount());
                map.put("discountRate", dto.getDiscountRate());
                map.put("discountedPrice", dto.getDiscountedPrice());
                map.put("discountedAmount", dto.getDiscountedAmount());
                map.put("remark", dto.getRemark());
                map.put("productAttribute", dto.getProductAttribute());
                map.put("gift", dto.getGift());
                map.put("creatorName", dto.getCreatorName());
                map.put("auditorName", dto.getAuditorName());
                map.put("submitTime", dto.getSubmitTime());
                map.put("summary", dto.getSummary());
                map.put("attachment", dto.getAttachment());
                map.put("customerTicket", dto.getCustomerTicket());
                map.put("customerRemark", dto.getCustomerRemark());
                map.put("orderRemark", dto.getOrderRemark());
                // 明细数量字段
                map.put("pieceQuantity", dto.getPieceQuantity());
                map.put("bigPack", dto.getBigPack());
                map.put("midPack", dto.getMidPack());
                map.put("smallPack", dto.getSmallPack());
                map.put("orderedQuantity", dto.getOrderedQuantity());
                map.put("unOrderedQuantity", dto.getUnOrderedQuantity());
                map.put("shippedQuantity", dto.getShippedQuantity());
                map.put("unShippedQuantity", dto.getUnShippedQuantity());
                map.put("terminateQuantity", dto.getTerminateQuantity());
                map.put("terminateAmount", dto.getTerminateAmount());
                // 明细价格字段
                map.put("smallUnitPrice", dto.getSmallUnitPrice());
                map.put("smallUnitQuantity", dto.getSmallUnitQuantity());
                map.put("conversionRelation", dto.getConversionRelation());
                map.put("conversionResult", dto.getConversionResult());
                // 明细库存字段
                map.put("availableStock", dto.getAvailableStock());
                map.put("availableStockConversion", dto.getAvailableStockConversion());
                map.put("bookStock", dto.getBookStock());
                map.put("region", dto.getRegion());
                map.put("location", dto.getLocation());
                // 明细成本毛利
                map.put("costPrice", dto.getCostPrice());
                map.put("costAmount", dto.getCostAmount());
                map.put("grossProfit", dto.getGrossProfit());
                map.put("volume", dto.getVolume());
                map.put("weight", dto.getWeight());
                // 明细价格参考
                map.put("lastSaleDate", dto.getLastSaleDate());
                map.put("retailPrice", dto.getRetailPrice());
                map.put("wholesalePrice", dto.getWholesalePrice());
                map.put("minSalePrice", dto.getMinSalePrice());
                // 明细图片
                map.put("imageUrl", dto.getImageUrl());
                // 明细价格等级
                map.put("priceLevel1", dto.getPriceLevel1());
                map.put("priceLevel2", dto.getPriceLevel2());
                map.put("priceLevel3", dto.getPriceLevel3());
                map.put("priceLevel4", dto.getPriceLevel4());
                map.put("priceLevel5", dto.getPriceLevel5());
                map.put("priceLevel6", dto.getPriceLevel6());
                map.put("priceLevel7", dto.getPriceLevel7());
                map.put("priceLevel8", dto.getPriceLevel8());
                // 明细自定义字段
                map.put("extNum1", dto.getExtNum1());
                map.put("extNum2", dto.getExtNum2());
                map.put("extNum3", dto.getExtNum3());
                map.put("extNum4", dto.getExtNum4());
                map.put("extNum5", dto.getExtNum5());
                map.put("extText1", dto.getExtText1());
                map.put("extText2", dto.getExtText2());
                map.put("extPartner", dto.getExtPartner());
                map.put("extStaff", dto.getExtStaff());
                map.put("extDept", dto.getExtDept());
                // 主表状态别名(前端按明细tab用)
                map.put("orderStatus", dto.getStatus());
                return map;
            })
            .collect(Collectors.toList());

        Page<Map<String, Object>> resultPage = new Page<>(pageNum, pageSize, result.getTotal());
        resultPage.setRecords(records);
        return resultPage;
    }

    @Override
    public SalePreOrder getDetail(Long id) {
        SalePreOrder order = getById(id);
        if (order == null) return null;
        // 单据归属：他人草稿需 doc:draft:view-others，他人非草稿需 doc:view-others
        if (!docOwnershipGuard.canViewDoc(order.getCreateBy(),
                Integer.valueOf(STATUS_DRAFT).equals(order.getStatus()))) {
            throw BusinessException.forbidden("无权查看他人的单据");
        }
        return order;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void submit(Long id) {
        SalePreOrder order = getById(id);
        if (order == null) throw new RuntimeException("预订货单不存在");
        if (order.getStatus() != 0) throw new RuntimeException("只有草稿状态可以提交");
        // 提交他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(order.getCreateBy())) {
            throw BusinessException.forbidden("无权提交他人的草稿");
        }

        order.setStatus(1);
        order.setSubmitBy(StpUtil.getLoginIdAsLong());
        order.setSubmitterName(currentUserName());
        order.setSubmitTime(LocalDateTime.now());
        updateById(order);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deletePreOrder(Long id) {
        SalePreOrder order = getById(id);
        if (order == null) {
            throw BusinessException.notFound("预订货单不存在");
        }
        // 只有草稿可删：已提交/已审核/已订货的单据删除会带走下游订货链路，且状态与事实不符
        if (!Integer.valueOf(0).equals(order.getStatus())) {
            throw BusinessException.badRequest(
                    "只有草稿状态的预订货单才能删除，当前状态: " + getStatusName(order.getStatus()));
        }
        // 删除他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(order.getCreateBy())) {
            throw BusinessException.forbidden("无权删除他人的草稿");
        }
        // 级联软删明细（原 Controller 里手写 itemMapper.delete，此处保留同一行为，加上状态校验）
        LambdaQueryWrapper<SalePreOrderItem> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SalePreOrderItem::getOrderId, id);
        itemMapper.delete(wrapper);
        removeById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void approve(Long id) {
        SalePreOrder order = getById(id);
        if (order == null) throw new RuntimeException("预订货单不存在");
        if (order.getStatus() != 1) throw new RuntimeException("只有审核中状态可以审批");

        order.setStatus(2);
        order.setApprovedBy(StpUtil.getLoginIdAsLong());
        order.setAuditorName(currentUserName());
        order.setApprovedTime(LocalDateTime.now());
        updateById(order);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SalePreOrder validateAndCreate(SalePreOrder order, List<SalePreOrderItem> items) {
        // 1. 验证客户是否存在
        // 回填客户名：该列 NOT NULL 且无默认值，前端漏传名称时不能靠"撞库报错"暴露
        String customerName = validateCustomer(order.getCustomerId());
        if (order.getCustomerName() == null || order.getCustomerName().isBlank()) {
            order.setCustomerName(customerName);
        }

        // 2. 验证仓库是否存在
        if (order.getWarehouseId() != null) {
            validateWarehouse(order.getWarehouseId());
        }

        // 3. 验证明细中的商品是否存在
        if (items != null && !items.isEmpty()) {
            for (SalePreOrderItem item : items) {
                validateProduct(item.getProductId());
            }
        }

        // 3.5 服务端取价（审计 D1）：明细单价用服务端权威价覆盖前端传值，再据此重算金额/本单金额
        applyServerPrices(order, items);

        // 4. 生产级ERP: 信用额度校验
        if (order.getOrderAmount() != null && order.getOrderAmount().compareTo(BigDecimal.ZERO) > 0
                && order.getCustomerId() != null) {
            Party party = partyMapper.selectById(order.getCustomerId());
            if (party != null && party.getCreditLimit() != null && party.getCreditLimit().compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal currentDebt = party.getCurrentDebt() != null ? party.getCurrentDebt() : BigDecimal.ZERO;
                BigDecimal availableCredit = party.getCreditLimit().subtract(currentDebt).max(BigDecimal.ZERO);
                if (order.getOrderAmount().compareTo(availableCredit) > 0) {
                    throw new RuntimeException(String.format(
                            "客户「%s」信用额度不足：额度 %.2f，已欠款 %.2f，可用 %.2f，本单金额 %.2f",
                            party.getPartyName(), party.getCreditLimit(), currentDebt, availableCredit, order.getOrderAmount()));
                }
            }
        }

        // 5. 设置初始状态 + 制单人（真实登录用户姓名，列表「制单人」列不再恒空）
        if (order.getStatus() == null) {
            order.setStatus(0); // 草稿状态
        }
        order.setPrintCount(0);
        if (order.getCreatorName() == null || order.getCreatorName().isEmpty()) {
            order.setCreatorName(currentUserName());
        }
        if (order.getCreateBy() == null) {
            order.setCreateBy(currentUserId());
        }
        // 前端「提交」时直接带 status=1：一并落提交人/提交时间，避免状态与提交信息不一致
        if (order.getStatus() != null && order.getStatus() == 1) {
            order.setSubmitBy(order.getSubmitBy() != null ? order.getSubmitBy() : currentUserId());
            order.setSubmitterName(order.getSubmitterName() != null ? order.getSubmitterName() : order.getCreatorName());
            order.setSubmitTime(order.getSubmitTime() != null ? order.getSubmitTime() : LocalDateTime.now());
        }

        // 6. 数量汇总（服务端权威口径）+ 保存主表
        applyQuantitySummary(order, items);
        save(order);

        // 7. 保存明细
        if (items != null && !items.isEmpty()) {
            int lineNo = 1;
            for (SalePreOrderItem item : items) {
                item.setOrderId(order.getId());
                item.setLineNo(lineNo++);
                item.setCreateTime(LocalDateTime.now());
                item.setUpdateTime(LocalDateTime.now());
                itemMapper.insert(item);
            }
        }

        return order;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void validateAndUpdate(Long id, SalePreOrder order, List<SalePreOrderItem> items) {
        // 1. 检查订单是否存在
        SalePreOrder existingOrder = getById(id);
        if (existingOrder == null) {
            throw new RuntimeException("预订货单不存在");
        }

        // 2. 检查状态：只有草稿状态(0)可以修改
        if (existingOrder.getStatus() != 0) {
            throw new RuntimeException("只有草稿状态的订单可以修改，当前状态：" + getStatusName(existingOrder.getStatus()));
        }
        // 他人草稿：默认不可改，需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(existingOrder.getCreateBy())) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }

        // 3. 验证客户
        // 回填客户名：该列 NOT NULL 且无默认值，前端漏传名称时不能靠"撞库报错"暴露
        String customerName = validateCustomer(order.getCustomerId());
        if (order.getCustomerName() == null || order.getCustomerName().isBlank()) {
            order.setCustomerName(customerName);
        }

        // 4. 验证仓库
        if (order.getWarehouseId() != null) {
            validateWarehouse(order.getWarehouseId());
        }

        // 5. 验证明细中的商品
        if (items != null && !items.isEmpty()) {
            for (SalePreOrderItem item : items) {
                validateProduct(item.getProductId());
            }
        }

        // 5.5 服务端取价（审计 D1）：与创建一致，避免改单时前端把单价改小
        applyServerPrices(order, items);

        // 6. 生产级ERP: 信用额度校验
        if (order.getOrderAmount() != null && order.getOrderAmount().compareTo(BigDecimal.ZERO) > 0
                && order.getCustomerId() != null) {
            Party party = partyMapper.selectById(order.getCustomerId());
            if (party != null && party.getCreditLimit() != null && party.getCreditLimit().compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal currentDebt = party.getCurrentDebt() != null ? party.getCurrentDebt() : BigDecimal.ZERO;
                BigDecimal availableCredit = party.getCreditLimit().subtract(currentDebt).max(BigDecimal.ZERO);
                if (order.getOrderAmount().compareTo(availableCredit) > 0) {
                    throw new RuntimeException(String.format(
                            "客户「%s」信用额度不足：额度 %.2f，已欠款 %.2f，可用 %.2f，本单金额 %.2f",
                            party.getPartyName(), party.getCreditLimit(), currentDebt, availableCredit, order.getOrderAmount()));
                }
            }
        }

        // 7. 更新主表（保留原制单人，避免被空值覆盖）
        applyQuantitySummary(order, items);
        order.setId(id);
        order.setUpdateTime(LocalDateTime.now());
        if (order.getCreatorName() == null || order.getCreatorName().isEmpty()) {
            order.setCreatorName(existingOrder.getCreatorName());
        }
        if (order.getCreateBy() == null) {
            order.setCreateBy(existingOrder.getCreateBy());
        }
        // 草稿直接提交（前端提交按钮带 status=1）：补记提交人/提交时间，状态与提交信息保持一致
        if (order.getStatus() != null && order.getStatus() == 1 && existingOrder.getStatus() == 0) {
            order.setSubmitBy(currentUserId());
            order.setSubmitterName(currentUserName());
            order.setSubmitTime(LocalDateTime.now());
        }
        updateById(order);

        // 8. 更新明细：先删除旧的，再插入新的
        LambdaQueryWrapper<SalePreOrderItem> deleteWrapper = new LambdaQueryWrapper<>();
        deleteWrapper.eq(SalePreOrderItem::getOrderId, id);
        itemMapper.delete(deleteWrapper);

        if (items != null && !items.isEmpty()) {
            int lineNo = 1;
            for (SalePreOrderItem item : items) {
                item.setId(null); // 让数据库生成新ID
                item.setOrderId(id);
                item.setLineNo(lineNo++);
                item.setCreateTime(LocalDateTime.now());
                item.setUpdateTime(LocalDateTime.now());
                itemMapper.insert(item);
            }
        }
    }

    // ─── 私有验证方法（外键验证，确保数据引用完整性） ───

    /**
     * 校验客户存在，并返回客户档案中的名称（供调用方回填 {@code customerName}）。
     *
     * <p>为什么要回填名称：{@code erp_sale_pre_order.customer_name} 在库上是
     * {@code NOT NULL} 且无默认值。前端只传 {@code customerId} 而不传名称时，
     * 插入会直接撞 NOT NULL 违例 —— 用户看到的是「系统异常」（500），
     * 而这本可以从客户档案里取到。</p>
     */
    private String validateCustomer(Long customerId) {
        if (customerId == null) {
            throw new RuntimeException("客户不能为空");
        }
        Party party = partyMapper.selectById(customerId);
        if (party == null) {
            throw new RuntimeException("客户不存在：" + customerId);
        }
        return party.getPartyName();
    }

    private void validateWarehouse(Long warehouseId) {
        if (warehouseId == null) {
            return; // 仓库可选
        }
        Warehouse warehouse = warehouseMapper.selectById(warehouseId);
        if (warehouse == null) {
            throw new RuntimeException("仓库不存在：" + warehouseId);
        }
    }

    private void validateProduct(Long productId) {
        if (productId == null) {
            throw new RuntimeException("商品ID不能为空");
        }
        Product product = productMapper.selectById(productId);
        if (product == null) {
            throw new RuntimeException("商品不存在：" + productId);
        }
    }

    private String getStatusName(Integer status) {
        if (status == null) return "未知";
        switch (status) {
            case 0: return "草稿";
            case 1: return "审核中";
            case 2: return "待订货";
            case 3: return "部分订货";
            case 4: return "已订货";
            case 5: return "已完成";
            case -1: return "已取消";
            default: return "未知(" + status + ")";
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void batchOrder(Long id) {
        SalePreOrder order = getById(id);
        if (order == null) throw new RuntimeException("预订货单不存在");
        if (order.getStatus() != 2 && order.getStatus() != 3) {
            throw new RuntimeException("只有待订货或部分订货状态的订单可以执行订货操作，当前状态：" + getStatusName(order.getStatus()));
        }

        // 获取预订单明细
        LambdaQueryWrapper<SalePreOrderItem> itemWrapper = new LambdaQueryWrapper<>();
        itemWrapper.eq(SalePreOrderItem::getOrderId, id)
                .eq(SalePreOrderItem::getDeleted, 0)
                .orderByAsc(SalePreOrderItem::getLineNo);
        List<SalePreOrderItem> preOrderItems = itemMapper.selectList(itemWrapper);
        if (preOrderItems == null || preOrderItems.isEmpty()) {
            throw new RuntimeException("预订货单没有明细行，无法执行订货");
        }

        // 生产级ERP: 创建正式销售订单（完整字段映射，确保业务实体间数据贯通）
        SaleOrder saleOrder = new SaleOrder();
        String saleOrderNo = bizNumberGeneratorService.nextSaleOrderNo();
        saleOrder.setOrderNo(saleOrderNo);
        saleOrder.setOrderDate(order.getOrderDate() != null ? order.getOrderDate() : LocalDate.now());
        saleOrder.setStatus(0); // 草稿
        saleOrder.setSaleType(order.getSaleType());
        // 客户信息
        saleOrder.setCustomerId(order.getCustomerId());
        saleOrder.setCustomerName(order.getCustomerName());
        saleOrder.setCustomerCode(order.getCustomerCode());
        saleOrder.setCustomerLevel(order.getCustomerLevel());
        saleOrder.setCustomerRemark(order.getCustomerRemark());
        saleOrder.setCustomerTicket(order.getCustomerTicket());
        // 银行/税务信息
        saleOrder.setBankName(order.getBankName());
        saleOrder.setBankAccount(order.getBankAccount());
        saleOrder.setTaxNo(order.getTaxNo());
        // 仓库
        saleOrder.setWarehouseId(order.getWarehouseId());
        saleOrder.setWarehouseName(order.getWarehouseName());
        // 经手人/部门
        saleOrder.setSalesmanId(order.getHandlerId());
        saleOrder.setSalesmanName(order.getHandlerName());
        saleOrder.setDeptId(order.getDeptId());
        saleOrder.setDeptName(order.getDeptName());
        // 收货信息
        saleOrder.setReceiverName(order.getReceiverName());
        saleOrder.setReceiverPhone(order.getReceiverPhone());
        saleOrder.setShippingAddress(order.getShippingAddress());
        // 源单关联
        saleOrder.setSourceOrder(order.getOrderNo()); // 记录来源预订单号
        saleOrder.setRemark("由预订货单 " + order.getOrderNo() + " 转换生成");
        // 数量汇总
        saleOrder.setTotalQuantity(order.getUnOrderedQuantity());
        // 金额汇总
        saleOrder.setProductAmount(order.getTotalAmount());
        saleOrder.setBillAmount(order.getOrderAmount());
        saleOrder.setDiscountAmount(order.getDiscountedAmount());
        // 订金信息（生产级ERP：预订单订金带到销售单）
        saleOrder.setDepositAccount(order.getDepositAccount1());
        saleOrder.setDepositAmount(order.getDepositAmount());
        saleOrder.setDepositAccount1(order.getDepositAccount1());
        saleOrder.setDepositAccount2(order.getDepositAccount2());
        saleOrder.setDepositAccount3(order.getDepositAccount3());
        saleOrder.setDepositAccount4(order.getDepositAccount4());
        // 信用额度快照
        saleOrder.setCreditLimit(order.getCreditLimit());
        // 重量/体积
        saleOrder.setTotalWeight(order.getTotalWeight());
        saleOrder.setTotalVolume(order.getTotalVolume());
        // 制单人信息
        saleOrder.setCreatorName(order.getCreatorName());
        saleOrder.setPrintCount(0);
        saleOrder.setDeleted(0);
        LocalDateTime now = LocalDateTime.now();
        saleOrder.setCreateTime(now);
        saleOrder.setUpdateTime(now);
        saleOrderMapper.insert(saleOrder);

        // 创建销售订单明细
        BigDecimal totalConvertedQty = BigDecimal.ZERO;
        int lineNo = 1;
        for (SalePreOrderItem preItem : preOrderItems) {
            // 计算本次可订货数量 = 预订数量 - 已订数量
            BigDecimal qty = preItem.getQuantity() != null ? preItem.getQuantity() : BigDecimal.ZERO;
            BigDecimal orderedQty = preItem.getOrderedQuantity() != null ? preItem.getOrderedQuantity() : BigDecimal.ZERO;
            BigDecimal thisOrderQty = qty.subtract(orderedQty);
            if (thisOrderQty.compareTo(BigDecimal.ZERO) <= 0) {
                continue; // 已全部订货，跳过
            }

            // 生产级ERP: 完整字段映射，确保商品信息在实体间完全贯通
            SaleOrderItem saleItem = new SaleOrderItem();
            saleItem.setOrderId(saleOrder.getId());
            saleItem.setLineNo(lineNo++);
            // 商品信息
            saleItem.setProductId(preItem.getProductId());
            saleItem.setProductName(preItem.getProductName());
            saleItem.setProductCode(preItem.getProductCode());
            saleItem.setItemCode(preItem.getProductCode());
            saleItem.setBarcode(preItem.getBarcode());
            saleItem.setSpecification(preItem.getSpecification());
            saleItem.setModel(preItem.getModel());
            saleItem.setOrigin(preItem.getOrigin());
            saleItem.setBrand(preItem.getBrand());
            saleItem.setUnit(preItem.getUnit());
            saleItem.setPricingUnit(preItem.getPricingUnit());
            saleItem.setSmallUnit(preItem.getSmallUnit());
            saleItem.setSmallUnitQuantity(preItem.getSmallUnitQuantity());
            saleItem.setConversionRelation(preItem.getConversionRelation());
            // 数量
            saleItem.setQuantity(thisOrderQty);
            saleItem.setBigPack(preItem.getBigPack());
            saleItem.setMidPack(preItem.getMidPack());
            saleItem.setSmallPack(preItem.getSmallPack());
            // 价格（审计 D1）：批量订货是真正的下单节点，重新用服务端权威价解析一次，
            // 服务端价与预订单留存价不一致时以服务端为准并告警（预订单价亦已是服务端解析值，
            // 仅规则/档案在预订后变更或历史脏数据时才会不一致）。
            BigDecimal conversionPrice = preItem.getUnitPrice();
            cn.aiedge.erp.pricing.dto.PricingResult conversionPricing = pricingService.resolve(
                    preItem.getProductId(), order.getCustomerId(), "SALE", thisOrderQty, null);
            if (conversionPricing.resolved()) {
                conversionPrice = conversionPricing.price();
                if (preItem.getUnitPrice() != null && preItem.getUnitPrice().compareTo(conversionPrice) != 0) {
                    log.warn("预订货转销售单：服务端价与预订单价不一致，以服务端为准。orderNo={}, productId={}, 预订单价={}, 服务端价={}({})",
                            order.getOrderNo(), preItem.getProductId(), preItem.getUnitPrice(),
                            conversionPrice, conversionPricing.source());
                }
            } else {
                log.warn("预订货转销售单未解析到服务端权威价，沿用预订单价: orderNo={}, productId={}",
                        order.getOrderNo(), preItem.getProductId());
            }
            saleItem.setUnitPrice(conversionPrice);
            saleItem.setAmount(conversionPrice != null ? thisOrderQty.multiply(conversionPrice) : BigDecimal.ZERO);
            saleItem.setSmallUnitPrice(preItem.getSmallUnitPrice());
            saleItem.setDiscountRate(preItem.getDiscountRate());
            saleItem.setDiscountedUnitPrice(preItem.getDiscountedPrice());
            saleItem.setCostPrice(preItem.getCostPrice());
            // 物理属性
            saleItem.setVolume(preItem.getVolume());
            saleItem.setWeight(preItem.getWeight());
            // 赠品
            saleItem.setGift(preItem.getGift());
            // 商品行属性
            saleItem.setLineAttribute(preItem.getProductAttribute());
            saleItem.setArea(preItem.getRegion());
            saleItem.setLocation(preItem.getLocation());
            // 库存参考
            saleItem.setAvailableStock(preItem.getAvailableStock());
            saleItem.setBookStock(preItem.getBookStock());
            // 预订单关联
            saleItem.setPreOrderNo(order.getOrderNo());
            // 备注
            saleItem.setRemark(preItem.getRemark());
            // 时间
            saleItem.setCreateTime(now);
            saleItem.setUpdateTime(now);
            saleOrderItemMapper.insert(saleItem);

            totalConvertedQty = totalConvertedQty.add(thisOrderQty);

            // 更新预订单明细的已订数量
            preItem.setOrderedQuantity((orderedQty != null ? orderedQty : BigDecimal.ZERO).add(thisOrderQty));
            preItem.setUnOrderedQuantity(qty.subtract(preItem.getOrderedQuantity()).max(BigDecimal.ZERO));
            preItem.setUpdateTime(now);
            itemMapper.updateById(preItem);
        }

        // 更新预订单主表：已订数量、未订数量、状态
        BigDecimal preOrderQty = order.getPreOrderQuantity() != null ? order.getPreOrderQuantity() : BigDecimal.ZERO;
        BigDecimal totalOrdered = order.getOrderedQuantity() != null ? order.getOrderedQuantity() : BigDecimal.ZERO;
        totalOrdered = totalOrdered.add(totalConvertedQty);
        BigDecimal unOrdered = preOrderQty.subtract(totalOrdered).max(BigDecimal.ZERO);

        order.setOrderedQuantity(totalOrdered);
        order.setUnOrderedQuantity(unOrdered);
        if (unOrdered.compareTo(BigDecimal.ZERO) > 0) {
            order.setStatus(3); // 部分订货
        } else {
            order.setStatus(4); // 已订货
        }
        order.setUpdateTime(now);
        updateById(order);

        log.info("批量订货完成: 预订单号={}, 生成的销售单号={}, 本次订货数量={}, 已订总数={}, 未订={}",
                order.getOrderNo(), saleOrderNo, totalConvertedQty, totalOrdered, unOrdered);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void incrementPrintCount(Long id) {
        SalePreOrder order = getById(id);
        if (order == null) throw new RuntimeException("预订货单不存在");
        order.setPrintCount((order.getPrintCount() != null ? order.getPrintCount() : 0) + 1);
        order.setUpdateTime(LocalDateTime.now());
        updateById(order);
    }

    @Override
    public String generateOrderNo() {
        return bizNumberGeneratorService.nextPreOrderNo();
    }

    // ─── 辅助方法 ───

    /**
     * 商品分类树下钻：返回该分类节点及其全部子孙分类ID。
     * 分类为空/不存在时返回 null（不过滤），保证列表行为与「全部」一致。
     */
    private List<Long> resolveCategoryScope(Long categoryId) {
        if (categoryId == null || categoryId <= 0) return null;
        List<ProductCategory> all = productCategoryMapper.selectList(
                new LambdaQueryWrapper<ProductCategory>().eq(ProductCategory::getDeleted, 0));
        if (all == null || all.isEmpty()) return Collections.singletonList(categoryId);

        Map<Long, List<Long>> childrenMap = new HashMap<>();
        for (ProductCategory c : all) {
            Long pid = c.getParentId() != null ? c.getParentId() : 0L;
            childrenMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(c.getId());
        }

        List<Long> scope = new ArrayList<>();
        Deque<Long> queue = new ArrayDeque<>();
        Set<Long> visited = new HashSet<>();
        queue.add(categoryId);
        while (!queue.isEmpty()) {
            Long cur = queue.poll();
            if (!visited.add(cur)) continue;
            scope.add(cur);
            List<Long> children = childrenMap.get(cur);
            if (children != null) queue.addAll(children);
        }
        return scope;
    }

    /**
     * 数量汇总（服务端权威口径，避免前端可篡改导致「已订/未订」滚动失真）：
     * 主表 预订数量 = Σ 明细预订数量；未订数量 = 预订数量 − 已订数量；
     * 明细 未订数量 = 预订数量 − 已订数量（明细行独立滚动，供批量订货逐行扣减）。
     */
    private void applyQuantitySummary(SalePreOrder order, List<SalePreOrderItem> items) {
        BigDecimal preQty = BigDecimal.ZERO;
        BigDecimal weight = BigDecimal.ZERO;
        BigDecimal volume = BigDecimal.ZERO;
        if (items != null) {
            for (SalePreOrderItem item : items) {
                BigDecimal qty = item.getQuantity() != null ? item.getQuantity() : BigDecimal.ZERO;
                BigDecimal ordered = item.getOrderedQuantity() != null ? item.getOrderedQuantity() : BigDecimal.ZERO;
                item.setOrderedQuantity(ordered);
                item.setUnOrderedQuantity(qty.subtract(ordered).max(BigDecimal.ZERO));
                BigDecimal shipped = item.getShippedQuantity() != null ? item.getShippedQuantity() : BigDecimal.ZERO;
                item.setUnShippedQuantity(qty.subtract(shipped).max(BigDecimal.ZERO));
                if (item.getAmount() == null && item.getUnitPrice() != null) {
                    item.setAmount(qty.multiply(item.getUnitPrice()));
                }
                preQty = preQty.add(qty);
                // 重量/体积口径与销售订单一致：单位重量 × 数量
                weight = weight.add(item.getWeight() != null ? item.getWeight().multiply(qty) : BigDecimal.ZERO);
                volume = volume.add(item.getVolume() != null ? item.getVolume().multiply(qty) : BigDecimal.ZERO);
            }
        }
        order.setPreOrderQuantity(preQty);
        BigDecimal orderedTotal = order.getOrderedQuantity() != null ? order.getOrderedQuantity() : BigDecimal.ZERO;
        order.setUnOrderedQuantity(preQty.subtract(orderedTotal).max(BigDecimal.ZERO));
        order.setShippedQuantity(order.getShippedQuantity() != null ? order.getShippedQuantity() : BigDecimal.ZERO);
        order.setUnShippedQuantity(order.getPreOrderQuantity().subtract(order.getShippedQuantity()).max(BigDecimal.ZERO));
        order.setTotalWeight(weight);
        order.setTotalVolume(volume);
    }

    /**
     * 服务端权威取价（审计 D1）：明细单价按「客户/级别规则价 → 标准售价 → 成本价」解析，
     * 解析到即覆盖前端传的 unitPrice；前端 priceLevel1..8 仅作参考快照，不参与金额计算。
     *
     * <p>金额重算口径（宁缺勿猜）：仅在「该行没有折扣字段」时按 qty × 权威单价 重算 amount；
     * 若前端带了 discountRate/discountedPrice/discountedAmount，折扣口径不明确，
     * 保持原 amount 不动，避免把「已打折扣的净额」当成原价再算一遍。</p>
     *
     * <p>本单金额 orderAmount：仅当全部明细都无折扣字段且金额可算时，才用 Σ amount 覆盖前端值
     * （供信用校验用服务端口径）；否则保留前端值并告警。</p>
     */
    private void applyServerPrices(SalePreOrder order, List<SalePreOrderItem> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        boolean allPriced = true;
        boolean anyDiscount = false;
        BigDecimal serverTotal = BigDecimal.ZERO;
        for (SalePreOrderItem item : items) {
            boolean hasDiscount = item.getDiscountRate() != null || item.getDiscountedPrice() != null
                    || item.getDiscountedAmount() != null;
            if (hasDiscount) {
                anyDiscount = true;
            }
            cn.aiedge.erp.pricing.dto.PricingResult pricing = pricingService.resolve(
                    item.getProductId(), order.getCustomerId(), "SALE", item.getQuantity(), null);
            if (pricing.resolved()) {
                item.setUnitPrice(pricing.price());
                if (!hasDiscount && item.getQuantity() != null) {
                    item.setAmount(item.getQuantity().multiply(pricing.price())
                            .setScale(2, java.math.RoundingMode.HALF_UP));
                }
            } else {
                log.warn("预订货明细未解析到服务端权威价，保留前端值: orderNo={}, productId={}, customerId={}",
                        order.getOrderNo(), item.getProductId(), order.getCustomerId());
            }
            if (item.getAmount() == null) {
                allPriced = false;
            } else {
                serverTotal = serverTotal.add(item.getAmount());
            }
        }
        if (allPriced && !anyDiscount) {
            order.setOrderAmount(serverTotal);
        }
    }

    /** 当前登录用户ID（未登录返回 null，避免对外键列写入脏值） */
    private Long currentUserId() {
        try {
            return StpUtil.isLogin() ? StpUtil.getLoginIdAsLong() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 当前登录用户真实姓名（昵称优先，其次用户名） */
    private String currentUserName() {
        Long userId = currentUserId();
        if (userId == null) return "系统";
        try {
            SysUser user = sysUserMapper.selectById(userId);
            if (user != null) {
                if (StringUtils.hasText(user.getNickname())) return user.getNickname();
                if (StringUtils.hasText(user.getUsername())) return user.getUsername();
            }
        } catch (Exception e) {
            log.warn("查询当前用户姓名失败: userId={}", userId, e);
        }
        return String.valueOf(userId);
    }
}
