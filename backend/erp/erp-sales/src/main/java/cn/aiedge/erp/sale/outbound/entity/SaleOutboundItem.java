package cn.aiedge.erp.sale.outbound.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 销售出库明细实体
 * 遵循主从表快照模型：存外键ID + 快照字段（成交后锁定不变）
 * 预留 ext_num/ext_text/ext_partner/ext_staff/ext_dept 自定义扩展字段
 */
@Data
@Accessors(chain = true)
@TableName("erp_sale_outbound_item")
public class SaleOutboundItem {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private Long outboundId;

    private Integer lineNo;

    // ═══ 产品快照 ═══
    private Long productId;
    private String productCode;       // 货号
    private String productName;
    private String imageUrl;          // 图片URL
    private String barcode;           // 条码
    private String smallUnitBarcode;  // 小单位条码
    private String specification;     // 规格
    private String productSpec;       // 产品规格（兼容字段）
    private String model;             // 型号
    private String origin;            // 产地
    private String brand;             // 品牌
    private String productUnit;       // 计价单位（兼容字段）
    private String productAttribute;  // 商品行属性

    // ═══ 货位/区域 ═══
    private String location;          // 货位
    private String region;            // 区域（库中已有 region 列，前端可展示）
    private Integer warehouseLocationId;
    private String warehouseLocationCode;

    // ═ 来源订单 ═══
    private Long orderItemId;
    @TableField(exist = false)
    private String orderNo;           // 来源订单编号
    private BigDecimal orderQuantity; // 订单数量

    // ══ 数量 ═══
    @TableField(exist = false)
    private BigDecimal quantity;           // 出库数量（前端字段名）
    private BigDecimal outboundQuantity;   // 出库数量（后端字段名）
    private BigDecimal pendingQuantity;    // 待处理数量
    private BigDecimal pieceQuantity;      // 件散数量

    // ═══ 包装 ══
    private BigDecimal bigPack;        // 大包装
    private BigDecimal midPack;        // 中包装
    private BigDecimal smallPack;      // 小包装

    // ═══ 单位换算 ═══
    private String conversionRelation;   // 换算关系（展示文本，换算出错时的旧口径回退来源）
    /**
     * 多单位换算率快照（相对基本单位 = 1 的倍数；审计 A7，列由 V11.590.0 建）。
     *
     * <p>由销售订单行带出（BeanUtils 全字段复制），或建单/改单时按「商品 + 计价单位」
     * 从 {@code erp_product_unit.conversion_rate} 取**当时**值写死。
     * 重算/打印/查询历史单据的数量换算一律读本列；{@code NULL} = 无快照，退回解析
     * {@link #conversionRelation} 文本的旧口径，不按当前档案率回填。</p>
     */
    private BigDecimal conversionRate;
    private BigDecimal conversionResult; // 换算结果
    private String smallUnit;            // 小单位
    private BigDecimal smallUnitQuantity;// 小单位数量

    // ══ 价格快照 ═══
    private BigDecimal unitPrice;            // 单价
    private BigDecimal lineAmount;           // 金额
    @TableField(exist = false)
    private BigDecimal originalPrice;        // 折单原价
    private BigDecimal smallUnitPrice;       // 小单位单价
    private BigDecimal taxRate;              // 税率
    private BigDecimal taxAmount;            // 税额（ql361 taxmoney）
    private BigDecimal unitPriceWithTax;     // 税后单价（ql361 mtaxedprice）
    private BigDecimal amountWithTax;        // 价税合计（ql361 taxedmoney）

    // ═══ 折扣 ═══
    private BigDecimal discountRate;         // 折扣(%)
    private BigDecimal discountedAmount;     // 折后金额
    private BigDecimal discountedPrice;      // 折后单价
    private BigDecimal favorableDiscountRate;// 优惠折扣(%)
    private BigDecimal favorableUnitPrice;   // 惠后单价
    private BigDecimal favorableAmount;      // 优惠后金额

    // ═══ 成本/毛利 ═══
    // 口径（2026-10-01 审计 A3/D-4）：出库单是**实际成本**的落点 —— 出库过账后由
    // refreshStockSnapshotAndCost 按该商品在该仓库的库存移动加权单价（erp_stock.unit_price）
    // 回写 costPrice 并重算 costAmount/grossProfit。所有毛利/成本报表一律以本表为准；
    // 销售订单行的 costPrice 只是「下单时参考快照」，两者不得混用。
    private BigDecimal costPrice;        // 实际出库成本单价（库存移动加权）
    private BigDecimal costAmount;       // 实际出库成本金额
    private BigDecimal grossProfit;      // 毛利（金额口径取本表）

    // ═══ 市场价格快照 ═══
    private BigDecimal retailPrice;          // 零售价
    private BigDecimal wholesalePrice;       // 批发价
    private BigDecimal minSalePrice;         // 最低售价
    private BigDecimal lastSalePrice;        // 最近售价
    private LocalDate lastSaleDate;          // 最近销售日期

    // ═══ 价格等级（8级） ═══
    private BigDecimal priceLevel1;
    private BigDecimal priceLevel2;
    private BigDecimal priceLevel3;
    private BigDecimal priceLevel4;
    private BigDecimal priceLevel5;
    private BigDecimal priceLevel6;
    private BigDecimal priceLevel7;
    private BigDecimal priceLevel8;

    // ═══ 库存快照 ═══
    private BigDecimal availableStock;       // 可用库存
    private BigDecimal availableStockConverted; // 可用库存换算结果
    private BigDecimal bookStock;            // 账面库存

    // ═══ 批次/保质期 ═══
    private String shelfLife;                // 保质期
    private String batchNo;                  // 批次条码（历史字段名，实际存批次条码）
    private String batchNumber;              // 批号（ql361 batchno）
    private LocalDateTime productionDate;    // 生产日期
    private LocalDateTime validityDate;      // 到期日期（兼容性）
    private LocalDate expiryDate;            // 到期日期

    // ═══ 体积/重量 ═══
    private BigDecimal volume;   // 体积(m³)
    private BigDecimal weight;   // 重量(kg)

    // ═══ 赠品/兑换/积分 ═══
    private Boolean gift;                    // 赠品
    private String giftItem;                 // 兑换礼品
    private BigDecimal exchangePoints;       // 兑换积分
    private BigDecimal usedPoints;           // 使用积分
    private BigDecimal generatedPoints;      // 产生积分

    // ═══ 签收/收货（ql361 canreceivemqty/receivemqty/rejectmqty/wmsinqty） ═══
    private BigDecimal pendingReceiveQuantity; // 待签数量
    private BigDecimal receivedQuantity;       // 签收数量
    private BigDecimal rejectedQuantity;       // 拒收数量
    private BigDecimal wmsInQuantity;          // 收货小单位数量

    // ═══ 浮动单位/费用商品（ql361 floatufullname/floatqty/iscontractgoods/contractgoodsmoney） ═══
    private String floatUnit;                  // 浮动单位
    private BigDecimal floatQuantity;          // 浮动数量
    private Boolean isContractGoods;           // 费用商品
    private BigDecimal contractGoodsAmount;    // 兑付金额

    // ═══ 箱号 ═══
    private String boxNo;
    private String customerTicket;     // 客户一票通

    // ═══ 拣货/打包流程 ═══
    private Integer pickingStatus;
    private Long pickingBy;
    private LocalDateTime pickingTime;
    private Integer packingStatus;
    private Long packingBy;
    private LocalDateTime packingTime;

    // ═══ 备注 ═══
    private String remark;

    /**
     * 本次出库核销的序列号列表（瞬态字段，不落 erp_sale_outbound_item）。
     *
     * <p>明细表没有 serial_no 列；序列号由发货请求携带，{@code postOutbound}
     * 在同一事务内交给 {@code SerialCaptureService} 校验并核销。为空且商品启用了
     * 序列号管理时会拦截出库（不允许「没有序列号也出库」）。</p>
     */
    @TableField(exist = false)
    private List<String> serialNos;

    // ═══ 主数据透出字段（不落明细快照） ═══
    /** 实物库存（ql361 real_qty，来源 Stock 主数据） */
    @TableField(exist = false)
    private BigDecimal physicalStock;
    /** 口味（ql361 deal1name，来源商品主数据） */
    @TableField(exist = false)
    private String deal1Name;
    /** 型号/第二属性（ql361 deal2name，来源商品主数据） */
    @TableField(exist = false)
    private String deal2Name;
    /** 商品自定义字段1（ql361 uf1，来源商品主数据） */
    @TableField(exist = false)
    private String uf1;
    /** 商品自定义字段2（ql361 uf2，来源商品主数据） */
    @TableField(exist = false)
    private String uf2;
    /** 商品自定义字段3（ql361 uf3，来源商品主数据） */
    @TableField(exist = false)
    private String uf3;
    /** 商品自定义字段4（ql361 uf4，来源商品主数据） */
    @TableField(exist = false)
    private String uf4;
    /** 商品自定义字段5（ql361 uf5，来源商品主数据） */
    @TableField(exist = false)
    private String uf5;

    // ═══ 表体自定义字段（数字 1-7） ═══
    private BigDecimal extNum1;
    private BigDecimal extNum2;
    private BigDecimal extNum3;
    private BigDecimal extNum4;
    private BigDecimal extNum5;
    private BigDecimal extNum6;
    private BigDecimal extNum7;

    // ═══ 表体自定义字段（文本 1-2） ═══
    private String extText1;
    private String extText2;

    // ═══ 表体自定义字段（往来单位/职员/部门） ═══
    private Long extPartner;
    private Long extStaff;
    private Long extDept;

    // ═══ 系统字段 ═══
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
