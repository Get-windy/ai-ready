package cn.aiedge.erp.purchase.inbound.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Accessors(chain = true)
@TableName("erp_purchase_inbound_item")
public class PurchaseInboundItem {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private Long inboundId;

    private Integer lineNo;

    private Long productId;

    private String productCode;

    private String productName;

    private String productSpec;

    private String productUnit;

    /** 图片 */
    private String image;

    /** 条码 */
    private String barcode;

    /** 型号 */
    private String model;

    /** 产地 */
    private String origin;

    /** 品牌 */
    private String brand;

    private Long orderItemId;

    private BigDecimal orderQuantity;

    private BigDecimal inboundQuantity;

    private BigDecimal pendingQuantity;

    /** 换算关系 */
    private String conversionRelation;

    /** 件散数量 */
    private BigDecimal pieceQuantity;

    /** 大包装 */
    private BigDecimal bigPack;

    /** 中包装 */
    private BigDecimal midPack;

    /** 小包装 */
    private BigDecimal smallPack;

    /** 最近采购日期 */
    private LocalDate latestPurchaseDate;

    /** 零售价 */
    private BigDecimal retailPrice;

    /** 批发价 */
    private BigDecimal wholesalePrice;

    private BigDecimal unitPrice;

    private BigDecimal unitCost;

    private BigDecimal lineAmount;

    private BigDecimal taxRate;

    private BigDecimal taxAmount;

    /** 税后单价 */
    private BigDecimal unitPriceWithTax;

    private BigDecimal lineTotal;

    /** 小单位 */
    private String smallUnit;

    /** 小单位单价 */
    private BigDecimal smallUnitPrice;

    /** 小单位数量 */
    private BigDecimal smallUnitQuantity;

    /** 成本金额 */
    private BigDecimal costAmount;

    /** 浮动单位 */
    private String floatUnit;

    /** 浮动数量 */
    private BigDecimal floatQuantity;

    /** 折扣(%) */
    private BigDecimal discountPercent;

    /** 折后单价 */
    private BigDecimal discountUnitPrice;

    /** 折后金额 */
    private BigDecimal discountLineAmount;

    /** 优惠折扣(%) */
    private BigDecimal discountRate;

    /** 惠后单价 */
    private BigDecimal discountedUnitPrice;

    /** 惠后金额 */
    private BigDecimal discountedAmount;

    /** 体积(m³) */
    private BigDecimal volume;

    /** 重量(kg) */
    private BigDecimal weight;

    /** 赠品 */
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

    private String remark;

    // ═══ 价格等级（ql361 presaleprice1~8 的标准化布尔口径） ═══
    private Boolean restaurant;
    private Boolean canteen;
    private Boolean outRestaurant;
    private Boolean vipSelf;
    private Boolean largeGroup;
    private Boolean vipLevel1;
    private Boolean vipLevel2;
    private Boolean specialCustomer;

    // ═══ 单据自定义字段 1~10（DB 列名带下划线数字，与采购订单明细一致） ═══
    @TableField("custom_field_1")
    private BigDecimal customField1;
    @TableField("custom_field_2")
    private BigDecimal customField2;
    @TableField("custom_field_3")
    private BigDecimal customField3;
    @TableField("custom_field_4")
    private String customField4;
    @TableField("custom_field_5")
    private String customField5;
    @TableField("custom_field_6")
    private BigDecimal customField6;
    @TableField("custom_field_7")
    private BigDecimal customField7;
    @TableField("custom_field_8")
    private Long customField8;
    @TableField("custom_field_9")
    private Long customField9;
    @TableField("custom_field_10")
    private Long customField10;

    // ═══ 主数据联表字段（不落明细表快照） ═══
    /** 口味（erp_product.taste） */
    @TableField(exist = false)
    private String flavor;
    /** 实物库存（erp_stock.quantity） */
    @TableField(exist = false)
    private BigDecimal actualStock;
    /** 可用库存（erp_stock.available_quantity） */
    @TableField(exist = false)
    private BigDecimal availableStock;
    /** 可用库存换算结果 */
    @TableField(exist = false)
    private BigDecimal availableStockConverted;
    /** 账面库存 */
    @TableField(exist = false)
    private BigDecimal bookStock;
    /** 仓库名称（表头仓库） */
    @TableField(exist = false)
    private String warehouseName;

    /**
     * 本次入库登记的序列号列表（瞬态字段，不落 erp_purchase_inbound_item）。
     *
     * <p>明细表没有 serial_no 列；序列号由确认入库请求携带，{@code updateStock}
     * 在同一事务内交给 {@code SerialCaptureService} 写入 serial_number /
     * serial_flow_record。为空且商品启用了序列号管理时会拦截入库。</p>
     */
    @TableField(exist = false)
    private List<String> serialNos;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;
}