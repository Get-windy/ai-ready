package cn.aiedge.erp.stock.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 库存调整单明细：一行一个「商品×仓库」的账面量 → 绝对量。
 *
 * <p>唯一键 {@code (tenant_id, adjustment_id, product_id)}：同单同商品只有一行，
 * 重复传入按"最后值覆盖"处理（未过账时）。</p>
 *
 * @since 2026-10-02（第三批 T2 / 拍板 D2）
 */
@Data
@Accessors(chain = true)
@TableName("erp_stock_adjustment_item")
public class StockAdjustmentItem {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private Long adjustmentId;

    /**
     * 同步批次 + 仓库：从父单冗余下来，与 product_id 一起构成**明细业务键**
     * {@code (tenant_id, source_batch, warehouse_id, product_id) WHERE deleted = 0}
     * —— 明细自身即可判幂等，不依赖父单还在不在（裁决书 §1.1）。
     */
    private String sourceBatch;

    private Long warehouseId;

    private Long productId;

    private String productCode;

    private String productName;

    /** 过账时从 erp_stock 行锁读到的账簿数量 */
    private BigDecimal qtyBefore;

    /** 来源报的绝对量（同步镜像值 / 实盘值） */
    private BigDecimal qtyAfter;

    /** qtyAfter - qtyBefore（过账后回填） */
    private BigDecimal diffQty;

    /** 来源成本单价（ql361 costprice），可空 */
    private BigDecimal unitCost;

    private BigDecimal diffCostAmount;

    /** 该明细是否已过账（断点续跑用） */
    private Boolean applied;

    /** 单条失败原因（单条隔离，不整单回滚） */
    private String failReason;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
