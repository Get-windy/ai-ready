package cn.aiedge.erp.stock.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 库存实体
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
@Accessors(chain = true)
@TableName("erp_stock")
public class Stock {

    /**
     * 库存ID（主键）
     */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /**
     * 查询结果标记：商品存在但尚无库存行时返回 true，数量为 0（不落库）。
     */
    @TableField(exist = false)
    private Boolean found;

    /**
     * 租户ID（多租户支持）
     */
    private Long tenantId;

    /**
     * 产品ID
     */
    private Long productId;

    /**
     * 产品名称
     */
    private String productName;

    /**
     * 产品编码
     */
    private String productCode;

    /**
     * 仓库ID
     */
    private Long warehouseId;

    /**
     * 仓库名称
     */
    private String warehouseName;

    /**
     * 库存数量
     */
    private BigDecimal quantity;

    /**
     * 可用数量（可用数量 = 总数量 - 冻结数量）
     */
    private BigDecimal availableQuantity;

    /**
     * 冻结数量（可用数量 = 总数量 - 冻结数量）
     */
    private BigDecimal frozenQuantity;

    /**
     * 安全库存
     */
    private BigDecimal safetyStock;

    /**
     * 最低库存
     */
    private BigDecimal minStock;

    /**
     * 最高库存
     */
    private BigDecimal maxStock;

    /**
     * 库存单位
     */
    private String unit;

    /**
     * 单价
     */
    private BigDecimal unitPrice;

    /**
     * 批次号（批次管理）
     */
    private String batchNo;

    /**
     * 生产日期
     */
    private LocalDateTime productionDate;

    /**
     * 有效期至
     */
    private LocalDateTime validityDate;

    /**
     * 序列号（序列号管理模式使用）
     */
    private String serialNo;

    /**
     * SKU（SKU管理模式使用）
     */
    private String sku;

    /**
     * 是否为期初库存（0-否，1-是）
     */
    private Integer isInitial;

    /**
     * 期初库存**归属的会计年度**（迁移 V11.577.0；仅 isInitial=1 有意义）。
     *
     * <p>该年度会计期间已全部关账时禁止增/改/删期初，口径与财务期初
     * （`finance_initial_subject.period_year`）**完全一致** —— 不是新造一套规则，
     * 而是把库存期初接到财务既有的关账判定上（见 StockServiceImpl#assertInitialPeriodEditable）。</p>
     */
    private Integer initialPeriodYear;

    /**
     * 供应商ID
     */
    private Long supplierId;

    /**
     * 供应商名称
     */
    private String supplierName;

    /**
     * 备注
     */
    private String remark;

    /**
     * 是否删除（0-未删除 1-已删除）
     */
    @TableLogic
    private Integer deleted;

    /**
     * 创建时间
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /**
     * 创建人ID
     */
    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    /**
     * 更新人ID
     */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;

    /**
     * 乐观锁版本号（对应 erp_stock.version 列，迁移 V11.583.0）。
     *
     * <p>库存是全系统并发最高、也最不能写错的一张表，而所有增减都是
     * 「读出数量 → 加减 → updateById」的读改写。没有版本号时，两个并发请求各自读到同一份旧值、
     * 各写各的，后写者**静默覆盖**先写者的成果 —— 表现为丢更新、可用量虚高、超卖
     * （审计 A1）。加上 {@code @Version} 后，冲突方更新 0 行并抛出/返回失败，
     * 由上层作业失败重试，而不是悄悄算错账。</p>
     *
     * <p>与 {@code StockServiceImpl} 中所有写路径的 {@code SELECT ... FOR UPDATE} 行锁配合：
     * 行锁负责串行化，版本号负责兜住「不经过行锁的旁路写入」。</p>
     */
    @Version
    private Integer version;
}
