package cn.aiedge.erp.purchase.inbound.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
public class PurchaseInboundItemDTO {

    private Long productId;

    private String productCode;

    private String productName;

    private String productSpec;

    private String productUnit;

    private String image;

    private String barcode;

    private String model;

    private String origin;

    private String brand;

    private Long orderItemId;

    private BigDecimal orderQuantity;

    private BigDecimal inboundQuantity;

    private BigDecimal pendingQuantity;

    private String conversionRelation;

    private BigDecimal pieceQuantity;

    private BigDecimal bigPack;

    private BigDecimal midPack;

    private BigDecimal smallPack;

    private LocalDate latestPurchaseDate;

    private BigDecimal retailPrice;

    private BigDecimal wholesalePrice;

    private BigDecimal unitPrice;

    private BigDecimal unitCost;

    private BigDecimal lineAmount;

    private BigDecimal taxRate;

    private BigDecimal taxAmount;

    private BigDecimal unitPriceWithTax;

    private BigDecimal lineTotal;

    private String smallUnit;

    private BigDecimal smallUnitPrice;

    private BigDecimal smallUnitQuantity;

    private BigDecimal costAmount;

    private String floatUnit;

    private BigDecimal floatQuantity;

    private BigDecimal discountPercent;

    private BigDecimal discountUnitPrice;

    private BigDecimal discountLineAmount;

    private BigDecimal discountRate;

    private BigDecimal discountedUnitPrice;

    private BigDecimal discountedAmount;

    private BigDecimal volume;

    private BigDecimal weight;

    private Boolean gift;

    /** 批次条码 */
    private String batchCode;

    private String batchNo;

    /** 保质期 */
    private String shelfLife;

    private LocalDateTime productionDate;

    private LocalDateTime validityDate;

    private Integer warehouseLocationId;

    private String warehouseLocationCode;

    private String qualityStatus;

    private String qualityNote;

    private Boolean restaurant;
    private Boolean canteen;
    private Boolean outRestaurant;
    private Boolean vipSelf;
    private Boolean largeGroup;
    private Boolean vipLevel1;
    private Boolean vipLevel2;
    private Boolean specialCustomer;

    private BigDecimal customField1;
    private BigDecimal customField2;
    private BigDecimal customField3;
    private String customField4;
    private String customField5;
    private BigDecimal customField6;
    private BigDecimal customField7;
    private Long customField8;
    private Long customField9;
    private Long customField10;

    private String remark;

    /**
     * 序列号列表（瞬态，不落明细表）。
     *
     * <p>BeanUtils.copyProperties 会原样映射到实体同名字段；真正的采集发生在
     * 确认入库（{@code confirmWarehouse}）时，因为明细表没有 serial_no 列，
     * 确认入库请求需要再次携带本列表（见 PurchaseInboundController）。</p>
     */
    private List<String> serialNos;
}