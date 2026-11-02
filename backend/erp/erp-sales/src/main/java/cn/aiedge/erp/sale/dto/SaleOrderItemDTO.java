package cn.aiedge.erp.sale.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 销售订单明细DTO - 完整字段版
 * 对标生产级ERP系统，覆盖所有76个业务字段
 */
@Data
public class SaleOrderItemDTO {

    private Long id;
    private Long orderId;
    private Integer lineNo;

    // ═══ 商品信息 ═══
    private Long productId;
    /** 商品 SKU（外部下单可直接传 SKU，服务端解析成 productId） */
    private String sku;
    private String productCode;
    private String productName;
    private String image;
    private String itemCode;
    private String barcode;
    private String smallUnitBarcode;
    private String specification;
    private String model;
    private String origin;
    private String brand;
    private String shelfLife;
    private String unit;
    private String pricingUnit;
    private String smallUnit;
    private String lineAttribute;
    private String area;
    private String location;

    // ══ 批次信息 ═══
    private LocalDate productionDate;
    private LocalDate expiryDate;
    private String batchCode;
    /** 批号（ql361 batchno，区别于批次条码） */
    private String batchNumber;

    // ═══ 包装/数量 ═══
    private BigDecimal quantity;
    private BigDecimal bigPack;
    private BigDecimal midPack;
    private BigDecimal smallPack;
    private BigDecimal smallUnitQuantity;

    // ═══ 库存相关 ═══
    private BigDecimal availableStock;
    private BigDecimal availableStockConverted;
    private BigDecimal bookStock;
    private String conversionRelation;
    /** 多单位换算率快照（相对基本单位=1 的倍数；历史单据读取口径，见实体注释） */
    private BigDecimal conversionRate;
    private BigDecimal unshippedQuantity;
    private BigDecimal shippedQuantityDetail;

    // ═══ 价格信息 ═══
    private BigDecimal smallUnitPrice;
    private LocalDate latestSaleDate;
    private BigDecimal latestSalePrice;
    private BigDecimal retailPrice;
    private BigDecimal wholesalePrice;
    private BigDecimal lowestPrice;
    private BigDecimal unitPrice;
    private BigDecimal costPrice;

    // ═══ 客户类型（价格等级标准化字段） ═══
    private Boolean restaurant;
    private Boolean canteen;
    private Boolean vipSelf;
    private Boolean largeGroup;
    private Boolean specialCustomer;
    private Boolean outRestaurant;
    private Boolean vipLevel1;
    private Boolean vipLevel2;

    // ═══ 预订货 ═══
    private String preOrderNo;
    private BigDecimal usePreOrderAmount;

    // ═══ 折扣 ═══
    private BigDecimal discountRate;
    private BigDecimal discountPercent;
    private BigDecimal originalPrice;
    private BigDecimal discountedUnitPrice;
    private BigDecimal favorableUnitPrice;

    // ═══ 积分/礼品 ═══
    private String giftItem;
    private BigDecimal exchangePoints;
    private BigDecimal usedPoints;

    // ═══ 物理属性 ═══
    private BigDecimal volume;
    private BigDecimal weight;

    // ═══ 赠品 ═══
    private Boolean gift;

    // ═══ 备注 ══
    private String remark;

    // ══ 仓库 ═══
    private Long warehouseId;

    // ═══ 价格等级（快照） ═══
    private String customerGradeCode;
    private String customerGradeName;
    private String priceGradeCode;
    private String priceSource;
    private BigDecimal calculatedPrice;
    private String discountApplied;

    // ═══ 自定义字段 ══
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

    // ═══ 计算字段 ═══
    private BigDecimal amount;
    private BigDecimal costAmount;
    private BigDecimal grossProfit;
    private BigDecimal discountedAmount;
    private BigDecimal favorableAmount;
    private BigDecimal taxAmount;
    private BigDecimal unitPriceWithTax;
    private BigDecimal amountWithTax;
    private BigDecimal discountAmount;
    private BigDecimal taxRate;
    private BigDecimal shippedQuantity;

    // ═══ ql361 补充字段（行快照） ═══
    /** 已拣货数量 */
    private BigDecimal pickedQuantity;
    /** 已签收数量（ql361 finishedreceiveqty） */
    private BigDecimal receivedQuantity;
    /** 拒收数量（ql361 bizrejectmqty） */
    private BigDecimal rejectedQuantity;
    /** 箱号（ql361 boxno） */
    private String boxNo;
    /** 浮动单位（ql361 floatufullname） */
    private String floatUnit;
    /** 浮动数量（ql361 floatqty） */
    private BigDecimal floatQuantity;
    /** 费用商品（ql361 iscontractgoods） */
    private Boolean isContractGoods;
    /** 兑付金额（ql361 contractgoodsmoney） */
    private BigDecimal contractGoodsAmount;

    // ═══ 商品主数据透出字段（不落明细快照） ═══
    /** 口味（ql361 deal1name，来源商品主数据） */
    private String deal1Name;
    /** 型号/第二属性（ql361 deal2name，来源商品主数据） */
    private String deal2Name;
    /** 商品自定义字段1（ql361 uf1，来源商品主数据） */
    private String uf1;
    /** 商品自定义字段2（ql361 uf2，来源商品主数据） */
    private String uf2;
    /** 商品自定义字段3（ql361 uf3，来源商品主数据） */
    private String uf3;
    /** 商品自定义字段4（ql361 uf4，来源商品主数据） */
    private String uf4;
    /** 商品自定义字段5（ql361 uf5，来源商品主数据） */
    private String uf5;
}
