package cn.aiedge.integration.ai;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.util.DataMaskSerializer;
import cn.aiedge.base.util.NumberDataMaskSerializer;
import cn.aiedge.common.exception.BusinessException;
import cn.dev33.satoken.stp.StpUtil;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.aiedge.erp.pricing.dto.PricingResult;
import cn.aiedge.erp.pricing.service.PricingService;
import cn.aiedge.erp.sale.dto.SaleOrderDTO;
import cn.aiedge.erp.sale.dto.SaleOrderItemDTO;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.entity.SaleOrderItem;
import cn.aiedge.erp.sale.mapper.SaleOrderItemMapper;
import cn.aiedge.erp.sale.saleexchange.entity.SaleExchange;
import cn.aiedge.erp.sale.saleexchange.entity.SaleExchangeItem;
import cn.aiedge.erp.sale.saleexchange.service.SaleExchangeService;
import cn.aiedge.erp.sale.salereturn.entity.SaleReturn;
import cn.aiedge.erp.sale.salereturn.entity.SaleReturnItem;
import cn.aiedge.erp.sale.salereturn.service.SaleReturnService;
import cn.aiedge.erp.sale.service.ISaleOrderService;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.Warehouse;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.mapper.WarehouseMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外部 AI 集成接口业务实现（一期：只读为主 + 下单 + 按外部单号回查）。
 *
 * <p>数据隔离完全复用现有用户体系：AI 账号登录后，Sa-Token 会话里带着 tenant_id，
 * MyBatis-Plus 多租户插件按会话租户统一注入；权限由 {@code @SaCheckPermission} 在
 * Controller 层校验。本类不解析 {@code X-Tenant-Id}，也不维护第二套凭据。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiIntegrationService {

    /**
     * 外部单号在本系统内的幂等键格式：{@code <source>:<external_order_id>}，
     * 写入 {@code erp_sale_order.third_party_order_no}。
     *
     * <p>调用方可显式传 {@code source}；不传时用当前登录账号的用户名，
     * 从而天然按 AI 账号隔离。例：调用方传 {@code source="CRM-AI"}、外部单号 {@code 1001}
     * → 落库 {@code CRM-AI:1001}。</p>
     */
    private static final String SOURCE_SEPARATOR = ":";

    private static final int MAX_PAGE_SIZE = 200;

    private final ISaleOrderService saleOrderService;
    private final ProductMapper productMapper;
    private final StockMapper stockMapper;
    private final WarehouseMapper warehouseMapper;
    private final PartyMapper partyMapper;
    private final SaleOrderItemMapper saleOrderItemMapper;
    private final PricingService pricingService;
    private final SaleReturnService saleReturnService;
    private final SaleExchangeService saleExchangeService;

    // ═══════════════════════════ 商品 ═══════════════════════════

    public AiDtos.PageData<AiDtos.ProductItem> listProducts(int page, int size, String sku,
                                                            String keyword, boolean includeDisabled,
                                                            String updatedSince) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        LambdaQueryWrapper<Product> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(sku)) {
            wrapper.eq(Product::getSku, sku.trim());
        }
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            // 名称/编码/条码/品牌/SKU 任一命中；客户说“黄桃罐头”时由 AI 拿候选再让客户确认
            wrapper.and(w -> w.like(Product::getProductName, kw)
                    .or().like(Product::getProductCode, kw)
                    .or().like(Product::getBarcode, kw)
                    .or().like(Product::getBrand, kw)
                    .or().like(Product::getSku, kw));
        }
        if (!includeDisabled) {
            // 库内存的是 '1'/'0'；历史脏数据里也可能写 'ENABLED'，两者都算启用
            wrapper.and(w -> w.eq(Product::getStatus, "1").or().eq(Product::getStatus, "ENABLED"));
        }
        LocalDateTime since = parseUpdatedSince(updatedSince);
        wrapper.ge(since != null, Product::getUpdateTime, since);
        wrapper.orderByDesc(Product::getUpdateTime).orderByDesc(Product::getId);

        Page<Product> result = productMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<AiDtos.ProductItem> items = result.getRecords().stream()
                .map(this::toProductItem)
                .toList();
        return new AiDtos.PageData<>(items, safePage, safeSize, result.getTotal());
    }

    // ═══════════════════════════ 库存 ═══════════════════════════

    public List<AiDtos.StockItem> queryStock(String sku, Long warehouseId) {
        Product product = resolveSingleProduct(requireText(sku, "sku"));

        LambdaQueryWrapper<Stock> wrapper = new LambdaQueryWrapper<Stock>()
                .eq(Stock::getProductId, product.getId());
        if (warehouseId != null) {
            wrapper.eq(Stock::getWarehouseId, warehouseId);
        }
        List<Stock> rows = stockMapper.selectList(wrapper);

        if (rows.isEmpty()) {
            // SKU 存在但没有库存行：found=true、数量为 0，调用方不需要把“无库存”当异常
            return List.of(new AiDtos.StockItem(
                    product.getSku(), product.getId(), warehouseId, null, true,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, product.getUnit()));
        }

        // 同一商品在同一仓库可能有多行（批次/序列号），对外按仓库汇总
        Map<Long, Aggregate> byWarehouse = new LinkedHashMap<>();
        for (Stock row : rows) {
            Long wid = row.getWarehouseId();
            Aggregate aggregate = byWarehouse.computeIfAbsent(wid, k -> new Aggregate(row.getWarehouseName()));
            aggregate.add(row);
        }

        List<AiDtos.StockItem> items = new ArrayList<>(byWarehouse.size());
        byWarehouse.forEach((wid, aggregate) -> items.add(new AiDtos.StockItem(
                product.getSku(), product.getId(), wid, aggregate.warehouseName, true,
                aggregate.quantity, aggregate.availableQuantity, aggregate.frozenQuantity, product.getUnit())));
        return items;
    }

    // ═══════════════════════════ 价格 ═══════════════════════════

    public AiDtos.PriceItem queryPrice(String sku, Long customerId) {
        Product product = resolveSingleProduct(requireText(sku, "sku"));
        PricingResult pricing = pricingService.resolve(product.getId(), customerId, "SALE", BigDecimal.ONE, null);
        return new AiDtos.PriceItem(
                product.getSku(),
                product.getId(),
                pricing.resolved(),
                pricing.resolved() ? pricing.price() : null,
                "CNY",
                pricing.source(),
                product.getStandardPrice(),
                product.getWholesalePrice(),
                product.getRetailPrice());
    }

    // ═══════════════════════════ 报价（不落单） ═══════════════════════════

    /**
     * 与下单同一套服务端计算：单价、促销、券、运费、总额；不落库。
     * 信用额度只返回是否足够（credit_ok），金额字段仍按字段权限脱敏。
     */
    public AiDtos.QuoteView quote(AiDtos.QuoteRequest request) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "items 不能为空");
        }
        Party customer = resolveQuoteCustomer(request);
        Long customerId = customer == null ? null : customer.getId();
        List<SaleOrderItemDTO> items = buildQuoteItems(request.items(), customerId);

        SaleOrderDTO dto = new SaleOrderDTO();
        dto.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());
        dto.setCustomerId(customerId);
        dto.setWarehouseId(request.warehouseId());
        dto.setSaleType(1);
        dto.setOrderSource(1);
        dto.setShippingFee(BigDecimal.ZERO);
        dto.setDiscountAmount(BigDecimal.ZERO);
        dto.setTotalQuantity(items.stream()
                .map(SaleOrderItemDTO::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        dto.setItems(items);

        try {
            saleOrderService.calculateAmount(dto);
        } catch (BusinessException e) {
            throw mapBusinessException(e);
        }

        BigDecimal creditLimit = null;
        BigDecimal currentDebt = null;
        BigDecimal availableCredit = null;
        boolean creditOk = true;
        if (customer != null) {
            BigDecimal limit = customer.getCreditLimit();
            BigDecimal debt = customer.getCurrentDebt() == null ? BigDecimal.ZERO : customer.getCurrentDebt();
            if (limit != null && limit.signum() > 0 && dto.getBillAmount() != null) {
                BigDecimal available = limit.subtract(debt).max(BigDecimal.ZERO);
                creditOk = dto.getBillAmount().compareTo(available) <= 0;
            }
            creditLimit = NumberDataMaskSerializer.maskForCurrentUser("biz_party", "creditLimit", limit);
            currentDebt = NumberDataMaskSerializer.maskForCurrentUser("biz_party", "currentDebt", debt);
            if (creditLimit != null && currentDebt != null && limit != null) {
                availableCredit = limit.subtract(debt).max(BigDecimal.ZERO);
            }
        }

        List<AiDtos.QuoteItemView> itemViews = items.stream()
                .map(i -> new AiDtos.QuoteItemView(
                        i.getItemCode(),
                        i.getProductName(),
                        i.getQuantity(),
                        i.getUnitPrice(),
                        i.getAmount()))
                .toList();

        return new AiDtos.QuoteView(
                customerId,
                customer == null ? null : customer.getPartyName(),
                dto.getProductAmount(),
                dto.getPromoDiscount(),
                dto.getCouponAmount(),
                dto.getDiscountAmount(),
                dto.getShippingFee(),
                dto.getBillAmount(),
                dto.getTotalQuantity(),
                creditLimit,
                currentDebt,
                availableCredit,
                creditOk,
                "CNY",
                itemViews);
    }

    /** 提交审批（权限 sale:order:submit）；已提交/后续状态幂等返回。 */
    public AiDtos.OrderStatus submitOrder(Long erpOrderId) {
        SaleOrder order = saleOrderService.getById(erpOrderId);
        if (order == null) {
            throw new IntegrationApiException(IntegrationErrorCode.ORDER_NOT_FOUND,
                    "未找到 erp_order_id=" + erpOrderId + " 的订单");
        }
        if (order.getStatus() != null && order.getStatus() >= 1) {
            return toOrderStatus(order);
        }
        try {
            saleOrderService.submitForApproval(erpOrderId);
        } catch (BusinessException e) {
            throw mapBusinessException(e);
        } catch (RuntimeException e) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, e.getMessage());
        }
        SaleOrder submitted = saleOrderService.getById(erpOrderId);
        return toOrderStatus(submitted == null ? order : submitted);
    }

    // ═══════════════════════════ 客户 ═══════════════════════════

    public List<AiDtos.CustomerItem> findCustomers(Long customerId, String customerCode, String phone) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        if (customerId != null) {
            wrapper.eq(Party::getId, customerId);
        } else if (StringUtils.hasText(customerCode)) {
            wrapper.eq(Party::getPartyCode, customerCode.trim())
                    .and(w -> w.eq(Party::getPartyType, 1).or().like(Party::getRoles, "CUSTOMER"));
        } else if (StringUtils.hasText(phone)) {
            wrapper.eq(Party::getPhone, phone.trim())
                    .and(w -> w.eq(Party::getPartyType, 1).or().like(Party::getRoles, "CUSTOMER"));
        } else {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "需提供 customer_id、customer_code 或 phone 之一");
        }
        wrapper.orderByDesc(Party::getId).last("LIMIT 50");

        return partyMapper.selectList(wrapper).stream().map(this::toCustomerItem).toList();
    }

    // ═══════════════════════════ 下单 ═══════════════════════════

    public AiDtos.OrderView createOrder(AiDtos.CreateOrderRequest request) {
        if (request == null) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "请求体不能为空");
        }
        String externalOrderId = normalizeExternalOrderId(request.externalOrderId());
        String source = normalizeSource(request.source());

        // 幂等：同一 source + external_order_id 重复提交直接返回已有单据
        SaleOrder existing = findOrderByExternalId(source, externalOrderId);
        if (existing != null) {
            log.info("[AI集成] 重复下单，返回已有单据: source={}, externalOrderId={}, erpOrderId={}",
                    source, externalOrderId, existing.getId());
            return toOrderView(existing, true);
        }

        Party customer = resolveCustomer(request);
        Warehouse warehouse = resolveWarehouse(request.warehouseId());
        List<SaleOrderItemDTO> items = buildItems(request, customer);

        SaleOrderDTO dto = new SaleOrderDTO();
        dto.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());
        dto.setThirdPartyOrderNo(thirdPartyKey(source, externalOrderId));
        dto.setCustomerId(customer.getId());
        dto.setWarehouseId(warehouse == null ? null : warehouse.getId());
        dto.setOrderDate(parseOrderDate(request.orderDate()));
        dto.setSaleType(1);
        dto.setOrderSource(1); // 1 = ERP_API，见 SaleOrderServiceImpl#getOrderSource
        dto.setItems(items);
        dto.setRemark(request.remark());
        dto.setBuyerRemark(request.buyerRemark());
        dto.setReceiverName(request.receiverName());
        dto.setReceiverPhone(request.receiverPhone());
        dto.setShippingAddress(request.shippingAddress());
        // 运费由 ERP 规则算；AI 不得自报金额类字段
        dto.setShippingFee(BigDecimal.ZERO);
        dto.setTotalQuantity(items.stream()
                .map(SaleOrderItemDTO::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add));

        try {
            Long orderId = saleOrderService.createOrder(dto);
            SaleOrder order = saleOrderService.getById(orderId);
            log.info("[AI集成] 下单成功: source={}, externalOrderId={}, erpOrderId={}, orderNo={}",
                    source, externalOrderId, orderId, order == null ? null : order.getOrderNo());
            return toOrderView(order, false);
        } catch (DuplicateKeyException e) {
            // 并发首单：唯一索引兜底，回查后按幂等成功返回
            SaleOrder concurrent = findOrderByExternalId(source, externalOrderId);
            if (concurrent != null) {
                return toOrderView(concurrent, true);
            }
            throw new IntegrationApiException(IntegrationErrorCode.DUPLICATE_ORDER,
                    "该外部单号已存在，请按 external_order_id 回查");
        } catch (BusinessException e) {
            throw mapBusinessException(e);
        }
    }

    // ═══════════════════════════ 回查 ═══════════════════════════

    public AiDtos.OrderView getOrderByExternalId(String rawExternalOrderId, String rawSource) {
        String externalOrderId = normalizeExternalOrderId(rawExternalOrderId);
        String source = normalizeSource(rawSource);
        SaleOrder order = findOrderByExternalId(source, externalOrderId);
        if (order == null) {
            throw new IntegrationApiException(IntegrationErrorCode.ORDER_NOT_FOUND,
                    "未找到 source=" + source + ", external_order_id=" + externalOrderId + " 对应的 ERP 订单");
        }
        return toOrderView(order, false);
    }

    public AiDtos.OrderStatus getOrderStatus(Long erpOrderId) {
        SaleOrder order = saleOrderService.getById(erpOrderId);
        if (order == null) {
            throw new IntegrationApiException(IntegrationErrorCode.ORDER_NOT_FOUND,
                    "未找到 erp_order_id=" + erpOrderId + " 的订单");
        }
        return toOrderStatus(order);
    }

    /**
     * 取消订单（草稿/待审核/待发货可取消；已取消视为幂等成功）。
     * 权限由 {@code sale:order:cancel} 控制，AI 账号没被授予就是 403。
     */
    public AiDtos.OrderStatus cancelOrder(Long erpOrderId, AiDtos.CancelOrderRequest request) {
        SaleOrder order = saleOrderService.getById(erpOrderId);
        if (order == null) {
            throw new IntegrationApiException(IntegrationErrorCode.ORDER_NOT_FOUND,
                    "未找到 erp_order_id=" + erpOrderId + " 的订单");
        }
        if (Integer.valueOf(6).equals(order.getStatus())) {
            return toOrderStatus(order);
        }
        if (order.getStatus() == null || order.getStatus() >= 4) {
            throw new IntegrationApiException(IntegrationErrorCode.ORDER_STATE_INVALID,
                    "当前状态不允许取消（仅草稿/待审核/待发货可取消）");
        }
        try {
            saleOrderService.cancelOrder(erpOrderId, request == null ? null : request.reason());
        } catch (BusinessException e) {
            throw mapBusinessException(e);
        }
        SaleOrder cancelled = saleOrderService.getById(erpOrderId);
        if (cancelled == null) {
            order.setStatus(6);
            return toOrderStatus(order);
        }
        return toOrderStatus(cancelled);
    }

    // ═══════════════════════ 售后：退货申请 ═══════════════════════

    public AiDtos.ReturnView createReturn(AiDtos.CreateReturnRequest request) {
        if (request == null) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "请求体不能为空");
        }
        String externalReturnId = normalizeExternalId(request.externalReturnId(), "external_return_id");
        String source = normalizeSource(request.source());
        String key = thirdPartyKey(source, externalReturnId);

        SaleReturn existing = findReturnByKey(key);
        if (existing != null) {
            return toReturnView(saleReturnService.getByIdWithItems(existing.getId()), true);
        }

        SaleOrder original = resolveOriginalOrder(request.erpOrderId(), request.externalOrderId(), source);
        assertSameCustomer(request.customerId(), original);

        Long warehouseId = request.warehouseId() != null ? request.warehouseId() : original.getWarehouseId();
        Warehouse warehouse = resolveWarehouse(warehouseId);

        SaleReturn entity = new SaleReturn();
        entity.setThirdPartyNo(key);
        entity.setCustomerId(original.getCustomerId());
        entity.setCustomerName(original.getCustomerName());
        entity.setCustomerCode(original.getCustomerCode());
        entity.setWarehouseId(warehouseId);
        entity.setWarehouseName(warehouse == null ? null : warehouse.getWarehouseName());
        entity.setSourceOrderId(original.getId());
        entity.setSourceOrder(original.getOrderNo());
        entity.setOrderDate(LocalDateTime.now());
        entity.setStatus(0);
        entity.setGenerateType("AI");
        entity.setReason(request.reason());
        entity.setRemark(request.remark());
        entity.setItems(buildReturnItems(request.items(), original));

        try {
            return toReturnView(saleReturnService.createReturn(entity), false);
        } catch (DuplicateKeyException e) {
            SaleReturn concurrent = findReturnByKey(key);
            if (concurrent != null) {
                return toReturnView(saleReturnService.getByIdWithItems(concurrent.getId()), true);
            }
            throw new IntegrationApiException(IntegrationErrorCode.DUPLICATE_REQUEST,
                    "该外部售后单号已存在，请按 external_return_id 回查");
        } catch (BusinessException e) {
            throw mapBusinessException(e);
        } catch (IntegrationApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, e.getMessage());
        }
    }

    public AiDtos.ReturnView getReturnByExternalId(String rawExternalReturnId, String rawSource) {
        String externalReturnId = normalizeExternalId(rawExternalReturnId, "external_return_id");
        String source = normalizeSource(rawSource);
        SaleReturn entity = findReturnByKey(thirdPartyKey(source, externalReturnId));
        if (entity == null) {
            throw new IntegrationApiException(IntegrationErrorCode.RETURN_NOT_FOUND,
                    "未找到 source=" + source + ", external_return_id=" + externalReturnId + " 的退货申请单");
        }
        return toReturnView(saleReturnService.getByIdWithItems(entity.getId()), false);
    }

    public AiDtos.ReturnView getReturn(Long erpReturnId) {
        SaleReturn entity = saleReturnService.getByIdWithItems(erpReturnId);
        if (entity == null) {
            throw new IntegrationApiException(IntegrationErrorCode.RETURN_NOT_FOUND,
                    "未找到 erp_return_id=" + erpReturnId + " 的退货申请单");
        }
        return toReturnView(entity, false);
    }

    // ═══════════════════════ 售后：换货 ═══════════════════════

    public AiDtos.ExchangeView createExchange(AiDtos.CreateExchangeRequest request) {
        if (request == null) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "请求体不能为空");
        }
        String externalExchangeId = normalizeExternalId(request.externalExchangeId(), "external_exchange_id");
        String source = normalizeSource(request.source());
        String key = thirdPartyKey(source, externalExchangeId);

        SaleExchange existing = findExchangeByKey(key);
        if (existing != null) {
            existing.setItems(saleExchangeService.getItems(existing.getId()));
            return toExchangeView(existing, true);
        }

        SaleOrder original = resolveOriginalOrder(request.erpOrderId(), request.externalOrderId(), source);
        assertSameCustomer(request.customerId(), original);

        Long inWarehouseId = request.inWarehouseId() != null ? request.inWarehouseId() : original.getWarehouseId();
        Long outWarehouseId = request.outWarehouseId() != null ? request.outWarehouseId() : original.getWarehouseId();
        Warehouse inWarehouse = resolveWarehouse(inWarehouseId);
        Warehouse outWarehouse = resolveWarehouse(outWarehouseId);

        SaleExchange entity = new SaleExchange();
        entity.setThirdPartyNo(key);
        entity.setCustomerId(original.getCustomerId());
        entity.setCustomerName(original.getCustomerName());
        entity.setCustomerCode(original.getCustomerCode());
        entity.setInWarehouseId(inWarehouseId);
        entity.setInWarehouseName(inWarehouse == null ? null : inWarehouse.getWarehouseName());
        entity.setOutWarehouseId(outWarehouseId);
        entity.setOutWarehouseName(outWarehouse == null ? null : outWarehouse.getWarehouseName());
        entity.setOriginalOrderId(original.getId());
        entity.setOriginalOrderNo(original.getOrderNo());
        entity.setExchangeDate(LocalDateTime.now());
        entity.setStatus(0);
        entity.setExchangeReason(request.reason());
        entity.setRemark(request.remark());
        entity.setItems(buildExchangeItems(request.inItems(), request.outItems(), original));

        try {
            SaleExchange created = saleExchangeService.createExchange(entity);
            created.setItems(saleExchangeService.getItems(created.getId()));
            return toExchangeView(created, false);
        } catch (DuplicateKeyException e) {
            SaleExchange concurrent = findExchangeByKey(key);
            if (concurrent != null) {
                concurrent.setItems(saleExchangeService.getItems(concurrent.getId()));
                return toExchangeView(concurrent, true);
            }
            throw new IntegrationApiException(IntegrationErrorCode.DUPLICATE_REQUEST,
                    "该外部换货单号已存在，请按 external_exchange_id 回查");
        } catch (BusinessException e) {
            throw mapBusinessException(e);
        } catch (IntegrationApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, e.getMessage());
        }
    }

    public AiDtos.ExchangeView getExchangeByExternalId(String rawExternalExchangeId, String rawSource) {
        String externalExchangeId = normalizeExternalId(rawExternalExchangeId, "external_exchange_id");
        String source = normalizeSource(rawSource);
        SaleExchange entity = findExchangeByKey(thirdPartyKey(source, externalExchangeId));
        if (entity == null) {
            throw new IntegrationApiException(IntegrationErrorCode.EXCHANGE_NOT_FOUND,
                    "未找到 source=" + source + ", external_exchange_id=" + externalExchangeId + " 的换货单");
        }
        entity.setItems(saleExchangeService.getItems(entity.getId()));
        return toExchangeView(entity, false);
    }

    public AiDtos.ExchangeView getExchange(Long erpExchangeId) {
        SaleExchange entity = saleExchangeService.getById(erpExchangeId);
        if (entity == null) {
            throw new IntegrationApiException(IntegrationErrorCode.EXCHANGE_NOT_FOUND,
                    "未找到 erp_exchange_id=" + erpExchangeId + " 的换货单");
        }
        entity.setItems(saleExchangeService.getItems(entity.getId()));
        return toExchangeView(entity, false);
    }

    // ═══════════════════════════ 内部方法 ═══════════════════════════

    private SaleOrder findOrderByExternalId(String source, String externalOrderId) {
        return saleOrderService.getOne(new LambdaQueryWrapper<SaleOrder>()
                .eq(SaleOrder::getThirdPartyOrderNo, thirdPartyKey(source, externalOrderId))
                .last("LIMIT 1"), false);
    }

    private SaleReturn findReturnByKey(String key) {
        return saleReturnService.getOne(new LambdaQueryWrapper<SaleReturn>()
                .eq(SaleReturn::getThirdPartyNo, key)
                .last("LIMIT 1"), false);
    }

    private SaleExchange findExchangeByKey(String key) {
        return saleExchangeService.getOne(new LambdaQueryWrapper<SaleExchange>()
                .eq(SaleExchange::getThirdPartyNo, key)
                .last("LIMIT 1"), false);
    }

    /**
     * 解析原销售订单：优先 erp_order_id；否则按 source + external_order_id。
     * source 不匹配时按 {@code :<externalOrderId>} 后缀回退一次；命中多条则要求用 erp_order_id 澄清。
     */
    private SaleOrder resolveOriginalOrder(Long erpOrderId, String externalOrderId, String source) {
        if (erpOrderId != null) {
            SaleOrder order = saleOrderService.getById(erpOrderId);
            if (order == null) {
                throw new IntegrationApiException(IntegrationErrorCode.ORDER_NOT_FOUND,
                        "未找到 erp_order_id=" + erpOrderId + " 的订单");
            }
            return order;
        }
        if (!StringUtils.hasText(externalOrderId)) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "需提供 erp_order_id 或 external_order_id");
        }
        String id = normalizeExternalOrderId(externalOrderId);
        SaleOrder order = findOrderByExternalId(source, id);
        if (order == null) {
            List<SaleOrder> candidates = saleOrderService.list(new LambdaQueryWrapper<SaleOrder>()
                    .likeLeft(SaleOrder::getThirdPartyOrderNo, SOURCE_SEPARATOR + id)
                    .last("LIMIT 2"));
            if (candidates.size() > 1) {
                throw new IntegrationApiException(IntegrationErrorCode.AMBIGUOUS_ORDER,
                        "同一 external_order_id 命中多个 source，请改用 erp_order_id");
            }
            order = candidates.isEmpty() ? null : candidates.get(0);
        }
        if (order == null) {
            throw new IntegrationApiException(IntegrationErrorCode.ORDER_NOT_FOUND,
                    "未找到 source=" + source + ", external_order_id=" + id + " 的订单");
        }
        return order;
    }

    private void assertSameCustomer(Long requestedCustomerId, SaleOrder original) {
        if (requestedCustomerId != null && !requestedCustomerId.equals(original.getCustomerId())) {
            throw new IntegrationApiException(IntegrationErrorCode.FORBIDDEN,
                    "售后单客户必须与原订单客户一致");
        }
    }

    private List<SaleReturnItem> buildReturnItems(List<AiDtos.ReturnItemRequest> requests, SaleOrder original) {
        if (requests == null || requests.isEmpty()) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "items 不能为空");
        }
        Map<Long, OrderLine> orderLines = loadOrderLines(original.getId());
        List<SaleReturnItem> items = new ArrayList<>(requests.size());
        int lineNo = 1;
        for (AiDtos.ReturnItemRequest req : requests) {
            if (req == null) {
                throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "明细行不能为空");
            }
            String sku = requireText(req.sku(), "items[].sku");
            if (req.quantity() == null || req.quantity().signum() <= 0) {
                throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                        "SKU " + sku + " 的 quantity 必须大于 0");
            }
            Product product = resolveSingleProduct(sku);
            OrderLine line = orderLines.get(product.getId());
            if (line == null) {
                throw new IntegrationApiException(IntegrationErrorCode.ITEM_NOT_IN_ORDER,
                        "SKU " + sku + " 不在原订单中");
            }
            if (req.quantity().compareTo(line.quantity()) > 0) {
                throw new IntegrationApiException(IntegrationErrorCode.QUANTITY_EXCEEDS_ORDER,
                        "SKU " + sku + " 退货数量 " + req.quantity() + " 超过原订单数量 " + line.quantity());
            }
            BigDecimal price = line.unitPrice();
            if (price == null) {
                PricingResult pricing = pricingService.resolve(
                        product.getId(), original.getCustomerId(), "SALE", req.quantity(), null);
                if (!pricing.resolved()) {
                    throw new IntegrationApiException(IntegrationErrorCode.PRICE_NOT_FOUND,
                            "SKU " + sku + " 未配置可用的销售价格");
                }
                price = pricing.price();
            }

            SaleReturnItem item = new SaleReturnItem();
            item.setLineNo(lineNo++);
            item.setProductId(product.getId());
            item.setProductCode(product.getProductCode());
            item.setProductName(product.getProductName());
            item.setBarcode(product.getBarcode());
            item.setSpecification(product.getSpec());
            item.setUnit(product.getUnit());
            item.setReturnQuantity(req.quantity());
            item.setUnitPrice(price);
            item.setLineAmount(req.quantity().multiply(price).setScale(2, RoundingMode.HALF_UP));
            item.setReason(req.reason());
            item.setRemark(req.remark());
            items.add(item);
        }
        return items;
    }

    private List<SaleExchangeItem> buildExchangeItems(List<AiDtos.ExchangeItemRequest> inItems,
                                                      List<AiDtos.ExchangeItemRequest> outItems,
                                                      SaleOrder original) {
        if (inItems == null || inItems.isEmpty() || outItems == null || outItems.isEmpty()) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "换货需同时提供 in_items（换入）与 out_items（换出）");
        }
        Map<Long, OrderLine> orderLines = loadOrderLines(original.getId());
        List<SaleExchangeItem> items = new ArrayList<>(inItems.size() + outItems.size());
        appendExchangeItems(items, inItems, 1, original, orderLines, true);
        appendExchangeItems(items, outItems, 2, original, orderLines, false);
        return items;
    }

    private void appendExchangeItems(List<SaleExchangeItem> target,
                                     List<AiDtos.ExchangeItemRequest> requests,
                                     int warehouseType,
                                     SaleOrder original,
                                     Map<Long, OrderLine> orderLines,
                                     boolean mustBeInOriginalOrder) {
        for (AiDtos.ExchangeItemRequest req : requests) {
            if (req == null) {
                throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "明细行不能为空");
            }
            String sku = requireText(req.sku(), "items[].sku");
            if (req.quantity() == null || req.quantity().signum() <= 0) {
                throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                        "SKU " + sku + " 的 quantity 必须大于 0");
            }
            Product product = resolveSingleProduct(sku);
            OrderLine line = orderLines.get(product.getId());
            if (mustBeInOriginalOrder) {
                if (line == null) {
                    throw new IntegrationApiException(IntegrationErrorCode.ITEM_NOT_IN_ORDER,
                            "SKU " + sku + " 不在原订单中");
                }
                if (req.quantity().compareTo(line.quantity()) > 0) {
                    throw new IntegrationApiException(IntegrationErrorCode.QUANTITY_EXCEEDS_ORDER,
                            "SKU " + sku + " 换入数量 " + req.quantity() + " 超过原订单数量 " + line.quantity());
                }
            }
            BigDecimal price = line == null ? null : line.unitPrice();
            if (price == null) {
                PricingResult pricing = pricingService.resolve(
                        product.getId(), original.getCustomerId(), "SALE", req.quantity(), null);
                if (!pricing.resolved()) {
                    throw new IntegrationApiException(IntegrationErrorCode.PRICE_NOT_FOUND,
                            "SKU " + sku + " 未配置可用的销售价格");
                }
                price = pricing.price();
            }

            SaleExchangeItem item = new SaleExchangeItem();
            item.setWarehouseType(warehouseType);
            item.setProductId(product.getId());
            item.setProductName(product.getProductName());
            item.setProductCode(product.getProductCode());
            item.setBarcode(product.getBarcode());
            item.setSpecification(product.getSpec());
            item.setUnit(product.getUnit());
            item.setQuantity(req.quantity());
            item.setUnitPrice(price);
            item.setAmount(req.quantity().multiply(price).setScale(2, RoundingMode.HALF_UP));
            item.setRemark(req.remark());
            target.add(item);
        }
    }

    /** 原订单每个商品的已下单数量与成交单价（同一商品多行时数量累加、价格取首个非空） */
    private Map<Long, OrderLine> loadOrderLines(Long orderId) {
        Map<Long, OrderLine> lines = new LinkedHashMap<>();
        for (SaleOrderItem item : saleOrderItemMapper.selectByOrderId(orderId)) {
            if (item.getProductId() == null) {
                continue;
            }
            BigDecimal qty = item.getQuantity() == null ? BigDecimal.ZERO : item.getQuantity();
            OrderLine prev = lines.get(item.getProductId());
            if (prev == null) {
                lines.put(item.getProductId(), new OrderLine(qty, item.getUnitPrice()));
            } else {
                BigDecimal price = prev.unitPrice() != null ? prev.unitPrice() : item.getUnitPrice();
                lines.put(item.getProductId(), new OrderLine(prev.quantity().add(qty), price));
            }
        }
        return lines;
    }

    private record OrderLine(BigDecimal quantity, BigDecimal unitPrice) {
    }

    private Party resolveCustomer(AiDtos.CreateOrderRequest request) {
        if (request.customerId() != null) {
            return requireCustomer(request.customerId());
        }
        if (StringUtils.hasText(request.customerPhone()) || StringUtils.hasText(request.customerCode())) {
            return resolveCustomerByPhoneOrCode(request.customerPhone(), request.customerCode());
        }
        throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                "需提供 customer_id、customer_phone 或 customer_code 之一");
    }

    private Party resolveQuoteCustomer(AiDtos.QuoteRequest request) {
        if (request.customerId() != null) {
            return requireCustomer(request.customerId());
        }
        if (StringUtils.hasText(request.customerPhone()) || StringUtils.hasText(request.customerCode())) {
            return resolveCustomerByPhoneOrCode(request.customerPhone(), request.customerCode());
        }
        // 报价允许不指定客户，按商品默认价/散客价计算
        return null;
    }

    private Party requireCustomer(Long customerId) {
        Party party = partyMapper.selectById(customerId);
        if (party == null) {
            throw new IntegrationApiException(IntegrationErrorCode.CUSTOMER_NOT_FOUND,
                    "customer_id=" + customerId + " 不存在");
        }
        return party;
    }

    private Party resolveCustomerByPhoneOrCode(String phone, String code) {
        boolean hasPhone = StringUtils.hasText(phone);
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        if (hasPhone) {
            wrapper.eq(Party::getPhone, phone.trim());
        } else {
            wrapper.eq(Party::getPartyCode, code.trim());
        }
        wrapper.and(w -> w.eq(Party::getPartyType, 1).or().like(Party::getRoles, "CUSTOMER"))
                .last("LIMIT 2");

        List<Party> found = partyMapper.selectList(wrapper);
        if (found.isEmpty()) {
            throw new IntegrationApiException(IntegrationErrorCode.CUSTOMER_NOT_FOUND,
                    "未找到匹配的客户（手机号/编码需与 ERP 往来单位一致）");
        }
        if (found.size() > 1) {
            throw new IntegrationApiException(IntegrationErrorCode.AMBIGUOUS_CUSTOMER,
                    "该手机号/编码命中多个客户，请改用 customer_id");
        }
        return found.get(0);
    }

    private List<SaleOrderItemDTO> buildQuoteItems(List<AiDtos.QuoteItemRequest> requests, Long customerId) {
        List<SaleOrderItemDTO> items = new ArrayList<>(requests.size());
        for (AiDtos.QuoteItemRequest req : requests) {
            if (req == null) {
                throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "明细行不能为空");
            }
            String sku = requireText(req.sku(), "items[].sku");
            if (req.quantity() == null || req.quantity().signum() <= 0) {
                throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                        "SKU " + sku + " 的 quantity 必须大于 0");
            }
            Product product = resolveSingleProduct(sku);
            PricingResult pricing = pricingService.resolve(
                    product.getId(), customerId, "SALE", req.quantity(), null);
            if (!pricing.resolved()) {
                throw new IntegrationApiException(IntegrationErrorCode.PRICE_NOT_FOUND,
                        "SKU " + sku + " 未配置可用的销售价格");
            }
            SaleOrderItemDTO item = new SaleOrderItemDTO();
            item.setProductId(product.getId());
            item.setProductCode(product.getProductCode());
            item.setProductName(product.getProductName());
            item.setItemCode(product.getSku());
            item.setSpecification(product.getSpec());
            item.setUnit(product.getUnit());
            item.setQuantity(req.quantity());
            item.setUnitPrice(pricing.price());
            item.setCalculatedPrice(pricing.price());
            item.setPriceSource(pricing.source());
            item.setTaxRate(product.getTaxRate());
            items.add(item);
        }
        return items;
    }

    private Warehouse resolveWarehouse(Long warehouseId) {
        if (warehouseId == null) {
            return null;
        }
        Warehouse warehouse = warehouseMapper.selectById(warehouseId);
        if (warehouse == null) {
            throw new IntegrationApiException(IntegrationErrorCode.WAREHOUSE_NOT_FOUND,
                    "warehouse_id=" + warehouseId + " 不存在");
        }
        return warehouse;
    }

    private List<SaleOrderItemDTO> buildItems(AiDtos.CreateOrderRequest request, Party customer) {
        if (request.items() == null || request.items().isEmpty()) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "items 不能为空");
        }
        if (request.items().size() > 100) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "单次下单明细不能超过 100 行");
        }

        List<SaleOrderItemDTO> items = new ArrayList<>(request.items().size());
        for (AiDtos.OrderItemRequest line : request.items()) {
            if (line == null) {
                throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, "明细行不能为空");
            }
            String sku = requireText(line.sku(), "items[].sku");
            if (line.quantity() == null || line.quantity().compareTo(BigDecimal.ZERO) <= 0) {
                throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                        "SKU " + sku + " 的 quantity 必须大于 0");
            }

            Product product = resolveSingleProduct(sku);
            PricingResult pricing = pricingService.resolve(
                    product.getId(), customer.getId(), "SALE", line.quantity(), null);

            if (!pricing.resolved()) {
                // 金额一律服务端算；AI 不得自报单价（与普通用户字段权限同源）
                throw new IntegrationApiException(IntegrationErrorCode.PRICE_NOT_FOUND,
                        "SKU " + sku + " 未配置可用的销售价格");
            }
            BigDecimal price = pricing.price();
            String priceSource = pricing.source();

            SaleOrderItemDTO item = new SaleOrderItemDTO();
            item.setProductId(product.getId());
            item.setProductCode(product.getProductCode());
            item.setProductName(product.getProductName());
            item.setItemCode(product.getSku());
            item.setSpecification(product.getSpec());
            item.setUnit(product.getUnit());
            item.setQuantity(line.quantity());
            item.setUnitPrice(price);
            item.setCalculatedPrice(price);
            item.setPriceSource(priceSource);
            item.setTaxRate(product.getTaxRate());
            item.setRemark(line.remark());
            items.add(item);
        }
        return items;
    }

    private Product resolveSingleProduct(String sku) {
        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getSku, sku)
                .last("LIMIT 2"));
        if (products.isEmpty()) {
            throw new IntegrationApiException(IntegrationErrorCode.SKU_NOT_FOUND,
                    "未找到 sku=" + sku + " 的商品");
        }
        if (products.size() > 1) {
            // idx_product_sku 不是唯一索引：同一 SKU 可能命中多条商品，必须让调用方澄清，不能随便取第一条
            throw new IntegrationApiException(IntegrationErrorCode.AMBIGUOUS_SKU,
                    "sku=" + sku + " 命中多条商品，请先在 ERP 中清理重复 SKU");
        }
        return products.get(0);
    }

    private IntegrationApiException mapBusinessException(BusinessException e) {
        String message = e.getMessage() == null ? "业务校验失败" : e.getMessage();
        if (message.contains("信用额度不足")) {
            return new IntegrationApiException(IntegrationErrorCode.CREDIT_LIMIT_EXCEEDED, message);
        }
        return switch (e.getCode()) {
            case 400 -> new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, message);
            case 401 -> new IntegrationApiException(IntegrationErrorCode.UNAUTHORIZED, message);
            case 403 -> new IntegrationApiException(IntegrationErrorCode.FORBIDDEN, message);
            case 404 -> new IntegrationApiException(IntegrationErrorCode.NOT_FOUND, message);
            default -> new IntegrationApiException(IntegrationErrorCode.INTERNAL_ERROR, message);
        };
    }

    private AiDtos.OrderStatus toOrderStatus(SaleOrder order) {
        ExternalRef ref = splitThirdPartyKey(order.getThirdPartyOrderNo());
        return new AiDtos.OrderStatus(
                order.getId(),
                order.getOrderNo(),
                ref == null ? null : ref.externalOrderId(),
                ref == null ? null : ref.source(),
                order.getStatus(),
                statusName(order.getStatus()),
                order.getUpdateTime() == null ? null : order.getUpdateTime().toString());
    }

    private AiDtos.ReturnView toReturnView(SaleReturn entity, boolean idempotent) {
        if (entity == null) {
            throw new IntegrationApiException(IntegrationErrorCode.INTERNAL_ERROR,
                    "退货申请单已创建但读取失败，请按 external_return_id 回查");
        }
        ExternalRef ref = splitThirdPartyKey(entity.getThirdPartyNo());
        List<AiDtos.ReturnItemView> items = entity.getItems() == null ? List.of()
                : entity.getItems().stream()
                .map(i -> new AiDtos.ReturnItemView(
                        i.getLineNo(),
                        skuOf(i.getProductId()),
                        i.getProductName(),
                        i.getReturnQuantity(),
                        i.getUnitPrice(),
                        i.getLineAmount(),
                        i.getReason()))
                .toList();
        return new AiDtos.ReturnView(
                entity.getId(),
                entity.getReturnNo(),
                ref == null ? null : ref.externalOrderId(),
                ref == null ? null : ref.source(),
                entity.getThirdPartyNo(),
                entity.getStatus(),
                returnStatusName(entity.getStatus()),
                entity.getCustomerId(),
                entity.getCustomerName(),
                entity.getWarehouseId(),
                entity.getTotalQuantity(),
                entity.getTotalAmount(),
                entity.getCreateTime() == null ? null : entity.getCreateTime().toString(),
                idempotent,
                items);
    }

    private AiDtos.ExchangeView toExchangeView(SaleExchange entity, boolean idempotent) {
        if (entity == null) {
            throw new IntegrationApiException(IntegrationErrorCode.INTERNAL_ERROR,
                    "换货单已创建但读取失败，请按 external_exchange_id 回查");
        }
        ExternalRef ref = splitThirdPartyKey(entity.getThirdPartyNo());
        List<AiDtos.ExchangeItemView> items = entity.getItems() == null ? List.of()
                : entity.getItems().stream()
                .map(i -> new AiDtos.ExchangeItemView(
                        i.getWarehouseType(),
                        Integer.valueOf(1).equals(i.getWarehouseType()) ? "IN" : "OUT",
                        skuOf(i.getProductId()),
                        i.getProductName(),
                        i.getQuantity(),
                        i.getUnitPrice(),
                        i.getAmount(),
                        i.getRemark()))
                .toList();
        return new AiDtos.ExchangeView(
                entity.getId(),
                entity.getExchangeNo(),
                ref == null ? null : ref.externalOrderId(),
                ref == null ? null : ref.source(),
                entity.getThirdPartyNo(),
                entity.getStatus(),
                exchangeStatusName(entity.getStatus()),
                entity.getCustomerId(),
                entity.getCustomerName(),
                entity.getInWarehouseId(),
                entity.getOutWarehouseId(),
                entity.getTotalAmount(),
                entity.getCreateTime() == null ? null : entity.getCreateTime().toString(),
                idempotent,
                items);
    }

    private String skuOf(Long productId) {
        if (productId == null) {
            return null;
        }
        Product product = productMapper.selectById(productId);
        return product == null ? null : product.getSku();
    }

    /** 退货申请单：0 草稿 / 1 审核中 / 2 审核通过 / 3 已完成 / 4 已取消 */
    private String returnStatusName(Integer status) {
        if (status == null) {
            return "UNKNOWN";
        }
        return switch (status) {
            case 0 -> "DRAFT";
            case 1 -> "SUBMITTED";
            case 2 -> "APPROVED";
            case 3 -> "COMPLETED";
            case 4 -> "CANCELLED";
            default -> "UNKNOWN";
        };
    }

    /** 换货单：0 草稿 / 1 待审核 / 2 已审核 / 4 已完成 / 5 已拒绝 / 6 已取消 */
    private String exchangeStatusName(Integer status) {
        if (status == null) {
            return "UNKNOWN";
        }
        return switch (status) {
            case 0 -> "DRAFT";
            case 1 -> "SUBMITTED";
            case 2 -> "APPROVED";
            case 4 -> "COMPLETED";
            case 5 -> "REJECTED";
            case 6 -> "CANCELLED";
            default -> "UNKNOWN";
        };
    }

    private AiDtos.OrderView toOrderView(SaleOrder order, boolean idempotent) {
        if (order == null) {
            throw new IntegrationApiException(IntegrationErrorCode.INTERNAL_ERROR,
                    "订单已创建但读取失败，请按 external_order_id 回查");
        }
        List<SaleOrderItem> rows = saleOrderItemMapper.selectByOrderId(order.getId());
        List<AiDtos.OrderItemView> items = rows.stream()
                .map(row -> new AiDtos.OrderItemView(
                        row.getLineNo(),
                        StringUtils.hasText(row.getItemCode()) ? row.getItemCode() : row.getProductCode(),
                        row.getProductName(),
                        row.getQuantity(),
                        row.getUnitPrice(),
                        row.getAmount(),
                        row.getUnit()))
                .toList();

        ExternalRef ref = splitThirdPartyKey(order.getThirdPartyOrderNo());
        return new AiDtos.OrderView(
                order.getId(),
                order.getOrderNo(),
                ref == null ? null : ref.externalOrderId(),
                ref == null ? null : ref.source(),
                order.getThirdPartyOrderNo(),
                order.getStatus(),
                statusName(order.getStatus()),
                order.getCustomerId(),
                order.getCustomerName(),
                order.getWarehouseId(),
                order.getBillAmount(),
                order.getTotalQuantity(),
                order.getOrderDate() == null ? null : order.getOrderDate().toString(),
                order.getCreateTime() == null ? null : order.getCreateTime().toString(),
                idempotent,
                items);
    }

    private AiDtos.ProductItem toProductItem(Product product) {
        return new AiDtos.ProductItem(
                product.getId(),
                product.getSku(),
                product.getProductCode(),
                product.getProductName(),
                product.getSpec(),
                product.getUnit(),
                product.getBarcode(),
                product.getBrand(),
                product.getImageUrl(),
                product.getStatus(),
                product.getStandardPrice(),
                product.getWholesalePrice(),
                product.getRetailPrice(),
                product.getUpdateTime() == null ? null : product.getUpdateTime().toString());
    }

    private AiDtos.CustomerItem toCustomerItem(Party party) {
        // 字段级脱敏与普通用户完全一致：AI 账号没有特权，不能绕过 sys_field_permission
        String phone = DataMaskSerializer.maskForCurrentUser(
                "biz_party", "phone", party.getPhone(), "PHONE");
        BigDecimal creditLimit = NumberDataMaskSerializer.maskForCurrentUser(
                "biz_party", "creditLimit", party.getCreditLimit());
        BigDecimal currentDebt = NumberDataMaskSerializer.maskForCurrentUser(
                "biz_party", "currentDebt", party.getCurrentDebt());

        // 任一金额字段不可见时，不推导可用额度，避免通过差值反推被隐藏的欠款
        BigDecimal available = (creditLimit == null || currentDebt == null)
                ? null
                : creditLimit.subtract(currentDebt).max(BigDecimal.ZERO);

        boolean isCustomer = (party.getPartyType() != null && party.getPartyType() == 1)
                || (party.getRoles() != null && party.getRoles().contains("CUSTOMER"));
        return new AiDtos.CustomerItem(
                party.getId(),
                party.getPartyCode(),
                party.getPartyName(),
                phone,
                isCustomer,
                creditLimit,
                currentDebt,
                available,
                party.getStatus());
    }

    /** 0→DRAFT，1→SUBMITTED，2→CONFIRMED，3/4→SHIPPED，5→COMPLETED，6→CANCELLED */
    private String statusName(Integer status) {
        if (status == null) {
            return "UNKNOWN";
        }
        return switch (status) {
            case 0 -> "DRAFT";
            case 1 -> "SUBMITTED";
            case 2 -> "CONFIRMED";
            case 3, 4 -> "SHIPPED";
            case 5 -> "COMPLETED";
            case 6 -> "CANCELLED";
            default -> "UNKNOWN";
        };
    }

    private String normalizeExternalOrderId(String raw) {
        return normalizeExternalId(raw, "external_order_id");
    }

    private String normalizeExternalId(String raw, String field) {
        String value = requireText(raw, field).trim();
        if (value.length() > 100) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    field + " 长度需在 1..100 之间");
        }
        if (!value.matches("[A-Za-z0-9_.:\\-]+")) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    field + " 只允许字母、数字、下划线、点、冒号、连字符");
        }
        return value;
    }

    /**
     * source 为空时取当前登录账号的用户名（即 AI 账号），保证不同调用方之间不会撞幂等键。
     * source 不能包含冒号，否则无法与 external_order_id 拆分。
     */
    private String normalizeSource(String raw) {
        String value = StringUtils.hasText(raw) ? raw.trim() : currentUsername();
        if (value.isBlank() || value.length() > 32 || value.indexOf(':') >= 0) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "source 长度需在 1..32 之间且不能包含冒号");
        }
        return value;
    }

    private String currentUsername() {
        try {
            Object username = StpUtil.getSession().get("username");
            if (username != null && StringUtils.hasText(username.toString())) {
                return username.toString();
            }
        } catch (Exception ignored) {
            // 未登录由 @SaCheckPermission 先行拦截，这里只做兜底
        }
        return "AI";
    }

    private String thirdPartyKey(String source, String externalOrderId) {
        return source + SOURCE_SEPARATOR + externalOrderId;
    }

    private ExternalRef splitThirdPartyKey(String key) {
        if (!StringUtils.hasText(key)) {
            return null;
        }
        int idx = key.indexOf(SOURCE_SEPARATOR);
        if (idx <= 0 || idx >= key.length() - 1) {
            return null;
        }
        return new ExternalRef(key.substring(0, idx), key.substring(idx + 1));
    }

    private record ExternalRef(String source, String externalOrderId) {
    }

    private String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    field + " 不能为空");
        }
        return value.trim();
    }

    private LocalDate parseOrderDate(String value) {
        if (!StringUtils.hasText(value)) {
            return LocalDate.now();
        }
        try {
            return LocalDate.parse(value.trim(), DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (Exception e) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "order_date 需为 yyyy-MM-dd 格式");
        }
    }

    /**
     * 支持 {@code yyyy-MM-dd} 与 {@code yyyy-MM-ddTHH:mm:ss}；
     * 带时区的字符串请调用方先转成上述两种格式之一。
     */
    private LocalDateTime parseUpdatedSince(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String text = value.trim();
        try {
            if (text.length() == 10) {
                return LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE).atStartOfDay();
            }
            return LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (Exception e) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST,
                    "updated_since 需为 yyyy-MM-dd 或 yyyy-MM-ddTHH:mm:ss 格式");
        }
    }

    /** 同仓库多库存行（批次/序列号）的汇总累加器 */
    private static final class Aggregate {
        private final String warehouseName;
        private BigDecimal quantity = BigDecimal.ZERO;
        private BigDecimal availableQuantity = BigDecimal.ZERO;
        private BigDecimal frozenQuantity = BigDecimal.ZERO;

        private Aggregate(String warehouseName) {
            this.warehouseName = warehouseName;
        }

        private void add(Stock row) {
            quantity = quantity.add(row.getQuantity() == null ? BigDecimal.ZERO : row.getQuantity());
            availableQuantity = availableQuantity.add(
                    row.getAvailableQuantity() == null ? BigDecimal.ZERO : row.getAvailableQuantity());
            frozenQuantity = frozenQuantity.add(
                    row.getFrozenQuantity() == null ? BigDecimal.ZERO : row.getFrozenQuantity());
        }
    }
}
