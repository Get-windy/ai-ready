package cn.aiedge.erp.stock.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
@TableName("erp_stock_cost_adjust_item")
public class StockCostAdjustItem {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private Long adjustId;

    private Long productId;

    private String productCode;

    private String productName;

    private String productSpec;

    private String productUnit;

    private Long warehouseId;

    private String batchNo;

    /** 批次条码 */
    private String batchCode;

    private String barcode;

    private String location;

    private String shelfLife;

    private LocalDate productionDate;

    private LocalDate validityDate;

    private String taste;

    private String model;

    private String origin;

    private String brand;

    /** 区域 */
    private String region;

    /** 图片 */
    private String image;

    private String conversionRelation;

    private String conversionResult;

    private BigDecimal pieceQuantity;

    private BigDecimal wholesalePrice;

    private BigDecimal retailPrice;

    private BigDecimal currentQuantity;

    private BigDecimal oldCost;

    private BigDecimal newCost;

    private BigDecimal oldAmount;

    private BigDecimal newAmount;

    private BigDecimal diffAmount;

    /** 单据自定义1~3(数字字段) */
    private BigDecimal itemExtNum1;
    private BigDecimal itemExtNum2;
    private BigDecimal itemExtNum3;
    /** 单据自定义4~5(文本字段) */
    private String itemExtText1;
    private String itemExtText2;

    private String remark;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
