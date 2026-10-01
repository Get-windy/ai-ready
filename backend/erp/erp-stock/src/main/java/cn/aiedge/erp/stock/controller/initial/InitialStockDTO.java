package cn.aiedge.erp.stock.controller.initial;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 期初库存数据传输对象（新增/编辑入参）
 * <p>
 * ⚠️ 历史缺陷（2026-09-18 修复）：原 DTO 只有 productCode/productName/warehouseName，
 * **没有 productId / warehouseId** → 弹窗里选的商品与仓库根本传不出去，数据无法归属到具体商品/仓库。
 * 现补齐 productId / warehouseId，名称类字段仍作为冗余快照保留（列表展示不必回查商品档案）。
 * <p>
 * 同时补齐 unit / productionDate / validityDate / remark：
 * 原 DTO 缺这四项，弹窗填了也不落库（erp_stock 表本身有 unit / production_date / validity_date / remark 列）。
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
public class InitialStockDTO {

    /** 期初行主键（编辑时必填） */
    private Long id;

    /** 商品ID（新增/编辑必填） */
    private Long productId;

    /** 商品名称（快照） */
    private String productName;

    /** 货号（快照，对应 erp_stock.product_code） */
    private String productCode;

    /** 仓库ID（新增/编辑必填） */
    private Long warehouseId;

    /** 仓库名称（快照） */
    private String warehouseName;

    /** 小单位（快照，写入 erp_stock.unit） */
    private String unit;

    /** 期初数量 */
    private BigDecimal quantity;

    /** 期初成本单价 */
    private BigDecimal unitPrice;

    /** 生产日期 */
    private LocalDateTime productionDate;

    /** 有效期至（与 DB 列 validity_date 同名口径） */
    private LocalDateTime validityDate;

    /** 备注 */
    private String remark;

    /**
     * 期初归属的**会计年度**（迁移 V11.577.0）。
     *
     * <p>业界口径（金蝶 / 用友）：期初数据是**按期（会计年 / 启用期间）**存在的，且受该期是否结账约束 ——
     * 金蝶「账户初始数据仅允许在启用期间录入或修改；如已完成结账，需先反结账至启用期间再操作」，
     * 用友则是「已记账后不能改期初，要改必须恢复记账到期初」。本仓财务期初早已按年度存
     * （`finance_initial_subject.period_year`）并硬拦已关账年度，而库存期初**没有年度**、
     * 也就无从判定，故补这一列对齐（见 StockServiceImpl#assertInitialPeriodEditable）。</p>
     *
     * <p>为空时按「不校验关账」处理 —— 存量数据缺年度的兜底，不因为缺一个字段就让人录不进去。</p>
     */
    private Integer initialPeriodYear;
}
