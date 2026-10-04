package cn.aiedge.common.event;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;

/**
 * 销售出库单「下达」→ WMS 下推发货任务请求事件（进程内）。
 *
 * <p><b>用途：</b>ERP 销售出库单审批通过（{@code SaleOutboundServiceImpl.approve}，即「下达」）后，
 * 需要把该出库单下推给仓库，由 WMS 生成一张发货任务（覆盖「不拣货直接发货」的场景）。
 * WMS 不依赖 {@code erp-sales}（依赖方向要求），故由 ERP 侧发布本事件、WMS 侧
 * {@code @EventListener} 消费。</p>
 *
 * <p><b>为什么不用 HTTP：</b>与 {@link ShipConfirmedEvent} 同理 —— 跨模块机机调用若走 HTTP，
 * 端点带 Sa-Token 登录拦截会 401/403，且 {@code /api/wms/erp/*} 一直无会话无验签
 * （{@code known-unauthorized-controllers.txt} 已承认）。进程内事件无鉴权问题、同线程同步。</p>
 *
 * <p><b>字段口径：</b>{@code saleOrderId} 是发货单的 {@code sourceOrderId}（出库过账的唯一去向，
 * {@code confirmFromWms} 的入参）；{@code outboundNo} 是本次下达的出库单号，WMS 侧用它作为
 * 「同一出库单不重复建」的幂等判据（一个销售订单可拆多张发货单，故不能只按订单去重）。</p>
 *
 * <p><b>事务性：</b>监听方为同线程同步监听；WMS 侧以独立事务消费，建单失败只记 ERROR、
 * 不回滚 ERP 下达（见 WMS 监听器注释）。</p>
 */
public class SaleOutboundReleasedEvent {

    /** 销售出库单主键 */
    private final Long outboundId;

    /** 销售出库单号（WMS 侧作为来源单号 + 幂等判据） */
    private final String outboundNo;

    /** 来源销售订单主键（WMS 发货单的 sourceOrderId，出库过账去向） */
    private final Long saleOrderId;

    /** 来源销售订单号 */
    private final String saleOrderNo;

    /** 客户 ID（快照） */
    private final Long customerId;

    /** 客户名称（快照） */
    private final String customerName;

    /** 发货仓库 ID */
    private final Long warehouseId;

    /** 发货仓库名称 */
    private final String warehouseName;

    /** 出库明细行（只带 WMS 建发货明细需要的字段） */
    private final List<Line> items;

    public SaleOutboundReleasedEvent(Long outboundId, String outboundNo,
                                     Long saleOrderId, String saleOrderNo,
                                     Long customerId, String customerName,
                                     Long warehouseId, String warehouseName,
                                     List<Line> items) {
        this.outboundId = outboundId;
        this.outboundNo = outboundNo;
        this.saleOrderId = saleOrderId;
        this.saleOrderNo = saleOrderNo;
        this.customerId = customerId;
        this.customerName = customerName;
        this.warehouseId = warehouseId;
        this.warehouseName = warehouseName;
        this.items = items == null ? Collections.emptyList() : items;
    }

    public Long getOutboundId() { return outboundId; }
    public String getOutboundNo() { return outboundNo; }
    public Long getSaleOrderId() { return saleOrderId; }
    public String getSaleOrderNo() { return saleOrderNo; }
    public Long getCustomerId() { return customerId; }
    public String getCustomerName() { return customerName; }
    public Long getWarehouseId() { return warehouseId; }
    public String getWarehouseName() { return warehouseName; }
    public List<Line> getItems() { return items; }

    /** 一行出库明细 → 发货明细的来源数据 */
    public static class Line {

        private final Long productId;
        private final String productCode;
        private final String productName;
        private final String productSpec;
        private final String productUnit;
        /** 出库数量（WmsShipDetail.expectedQuantity 的口径） */
        private final BigDecimal quantity;
        private final String batchNo;
        private final Long locationId;
        private final String locationCode;

        public Line(Long productId, String productCode, String productName, String productSpec,
                    String productUnit, BigDecimal quantity, String batchNo,
                    Long locationId, String locationCode) {
            this.productId = productId;
            this.productCode = productCode;
            this.productName = productName;
            this.productSpec = productSpec;
            this.productUnit = productUnit;
            this.quantity = quantity;
            this.batchNo = batchNo;
            this.locationId = locationId;
            this.locationCode = locationCode;
        }

        public Long getProductId() { return productId; }
        public String getProductCode() { return productCode; }
        public String getProductName() { return productName; }
        public String getProductSpec() { return productSpec; }
        public String getProductUnit() { return productUnit; }
        public BigDecimal getQuantity() { return quantity; }
        public String getBatchNo() { return batchNo; }
        public Long getLocationId() { return locationId; }
        public String getLocationCode() { return locationCode; }
    }
}
