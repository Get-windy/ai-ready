package cn.aiedge.erp.stock.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 库存调整单（第三种库存语义：外部镜像 / 手工 / 盘点差异的**绝对量**）。
 *
 * <p>为什么要有它：事件式入口收增减量，而同步引擎拿到的是外部系统的绝对量。
 * 此前没有绝对量单据，同步引擎直接 {@code UPDATE erp_stock}（绕过行锁/乐观锁/审计）。
 * 现在绝对量先成单、再过账，过账走 {@code StockService.adjustToAbsolute} 唯一写入口。</p>
 *
 * <p>幂等键 {@code idempotencyKey = source|sourceBatch|warehouseId}，与
 * {@code uk_stock_adj_tenant_key} 配合 ⇒ 同一批次重复同步不会产生第二张单
 * （见 V11.597.0）。</p>
 *
 * @since 2026-10-02（第三批 T2 / 拍板 D2）
 */
@Data
@Accessors(chain = true)
@TableName("erp_stock_adjustment")
public class StockAdjustment {

    /** 来源：ql361 同步镜像 */
    public static final String SOURCE_QL361_SYNC = "QL361_SYNC";
    /** 来源：手工录单 */
    public static final String SOURCE_MANUAL = "MANUAL";
    /** 调整原因：外部绝对量镜像 */
    public static final String REASON_ABSOLUTE_MIRROR = "ABSOLUTE_MIRROR";

    /** 状态：草稿（待过账） */
    public static final String STATUS_DRAFT = "DRAFT";
    /** 状态：过账中（在飞；并发双过账的闸门） */
    public static final String STATUS_POSTING = "POSTING";
    /** 状态：已过账（终态，不可重入） */
    public static final String STATUS_POSTED = "POSTED";
    /** 状态：过账有失败（可被调度重试） */
    public static final String STATUS_FAILED = "FAILED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    /** 单号（号段 KCTZ-） */
    private String adjustNo;

    private String source;

    /** 同步批次号（如 sync-20261002-1530） */
    private String sourceBatch;

    private String adjustReason;

    private Long warehouseId;

    private String warehouseName;

    private String status;

    /** 幂等键 = source|sourceBatch|warehouseId */
    private String idempotencyKey;

    private Integer itemCount;

    private BigDecimal diffQuantity;

    private BigDecimal diffCostAmount;

    private LocalDateTime postedAt;

    private Long postedBy;

    private String remark;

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

    /** 明细（非表字段） */
    @TableField(exist = false)
    private List<StockAdjustmentItem> items;
}
