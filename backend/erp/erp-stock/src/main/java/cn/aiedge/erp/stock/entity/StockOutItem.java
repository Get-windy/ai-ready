package cn.aiedge.erp.stock.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 其他出库单明细
 */
@Data
@Accessors(chain = true)
@TableName("erp_stock_out_item")
public class StockOutItem {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long stockOutId;
    private Long productId;
    private String productCode;
    private String productName;
    private String productSpec;
    private String productUnit;
    private String barcode;
    private String model;
    private String origin;
    private String brand;
    private String location;
    /** 图片 */
    private String image;
    /** 区域 */
    private String region;
    private BigDecimal itemExtNum1;
    private BigDecimal itemExtNum2;
    private BigDecimal itemExtNum3;
    private String itemExtText1;
    private String itemExtText2;
    private String batchCode;
    /** 批号 */
    private String batchNo;
    private LocalDate productionDate;
    private String shelfLife;
    private LocalDate expiryDate;
    private BigDecimal quantity;
    private String conversionRelation;
    private BigDecimal conversionResult;
    private BigDecimal pieceQuantity;
    private BigDecimal bigPack;
    private BigDecimal midPack;
    private BigDecimal smallPack;
    private String smallUnit;
    private BigDecimal smallUnitQuantity;
    /** 浮动单位 */
    private String floatUnit;
    /** 浮动数量 */
    private BigDecimal floatQuantity;
    private BigDecimal smallUnitPrice;
    private BigDecimal unitPrice;
    private BigDecimal amount;
    private BigDecimal retailPrice;
    private BigDecimal wholesalePrice;
    private BigDecimal priceLevel1;
    private BigDecimal priceLevel2;
    private BigDecimal priceLevel3;
    private BigDecimal priceLevel4;
    private BigDecimal priceLevel5;
    private BigDecimal priceLevel6;
    private BigDecimal priceLevel7;
    private BigDecimal priceLevel8;
    private BigDecimal weight;
    private BigDecimal volume;
    private BigDecimal availableStock;
    /** 可用库存换算结果：联表 erp_stock 展示，不落快照列 */
    @TableField(exist = false)
    private BigDecimal availableStockConverted;
    /** 账面库存：联表 erp_stock 展示，不落快照列 */
    @TableField(exist = false)
    private BigDecimal bookStock;
    /** 口味：来自商品主数据联表展示，不落快照列 */
    @TableField(exist = false)
    private String taste;
    private String remark;
    @TableLogic
    private Integer deleted;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
