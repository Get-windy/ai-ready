package cn.aiedge.erp.stock.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
@TableName("erp_stock_overflow_item")
public class StockOverflowItem {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long overflowId;
    private Long tenantId;
    private Long productId;
    private String productCode;
    private String productName;
    private String productSpec;
    private String productUnit;
    private String barcode;
    private String model;
    private String origin;
    private String brand;
    private String region;
    private String location;
    private BigDecimal itemExtNum1;
    private BigDecimal itemExtNum2;
    private BigDecimal itemExtNum3;
    private String itemExtText1;
    private String itemExtText2;
    private String batchCode;
    private String batchNo;
    private LocalDate productionDate;
    private String shelfLife;
    @TableField("validity_date")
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
    private BigDecimal unitCost;
    private BigDecimal smallUnitPrice;
    private BigDecimal amount;
    private BigDecimal weight;
    private BigDecimal volume;
    private String image;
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
