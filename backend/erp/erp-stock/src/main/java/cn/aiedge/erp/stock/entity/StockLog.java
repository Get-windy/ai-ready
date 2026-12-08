package cn.aiedge.erp.stock.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * ERP 库存变动流水（仓库级）—— 表 {@code erp_stock_log}，由迁移 V11.603.0 建。
 *
 * <h3>为什么要有这张表</h3>
 * <p>「库存流水」在 2026-10-02 之前只有 WMS 一侧有（{@code wms_inventory_log}），
 * 而 WMS 已是**可选**模块 ⇒ 未开通 WMS 的租户**永远看不到库存流水**。
 * 按「基础模块不能断档」的原则，ERP 账必须自带变动明细。</p>
 *
 * <h3>与 {@code wms_inventory_log} 的分工（不是重复表）</h3>
 * <ul>
 *   <li>本表：**仓库级**（{@code product × warehouse}），属基础模块 {@code warehouse}，覆盖**全部租户**；</li>
 *   <li>{@code wms_inventory_log}：**库位/批次级**，属可选模块 {@code wms}，只覆盖开通 WMS 的租户。</li>
 * </ul>
 * <p>WMS 轨的写入最终也会调 {@code StockServiceImpl}，因此**本表对 WMS 租户同样是完整的**
 * —— 前端可以统一读这一张表，不必按模块分叉。
 * 业界同构：SAP 的 MM-IM 物料凭证（必装）与 EWM 仓库凭证（选装）。</p>
 *
 * <h3>字段口径</h3>
 * <ul>
 *   <li>{@code changeType}：{@code INCREASE} / {@code DECREASE} / {@code ADJUST}（绝对量写入）；</li>
 *   <li>{@code quantity} 恒为正的**变动量**，方向由 {@code changeType} 表达；</li>
 *   <li>{@code beforeQuantity}/{@code afterQuantity}/{@code beforeAvailable}/{@code afterAvailable}
 *       是变动前后的账面值 —— 这是流水账相对汇总账的唯一增量价值（能回放"某时刻库存是多少"）；</li>
 *   <li>{@code unitPrice} 为 NULL 表示调用方**没有可靠成本**，绝不按 0 冒充（审计 A2）；</li>
 *   <li>{@code traceId} 与 {@code wms_inventory_log.trace_id} 对应，便于跨轨对账。</li>
 * </ul>
 *
 * <p>本实体刻意**不继承 BaseEntity**：流水是只追加的事实记录，没有 {@code create_by/update_by}
 * 语义，也不该被"修改"。{@code tenantId} 由多租户拦截器在 insert 时盖章。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.40
 */
@Data
@Accessors(chain = true)
@TableName("erp_stock_log")
public class StockLog {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 租户（由租户拦截器在 insert 时盖章，见 tenant-stamp-on-insert-mechanism） */
    private Long tenantId;

    private Long productId;
    private String productCode;
    private String productName;

    private Long warehouseId;
    private String warehouseName;

    /** INCREASE / DECREASE / ADJUST（绝对量写入，见 {@code StockService#adjustToAbsolute}） */
    private String changeType;

    /** 变动量，恒为正 */
    private BigDecimal quantity;

    private BigDecimal beforeQuantity;
    private BigDecimal afterQuantity;
    private BigDecimal beforeAvailable;
    private BigDecimal afterAvailable;

    /** 本次成本单价；NULL = 无可靠成本（不参与移动加权，绝不按 0） */
    private BigDecimal unitPrice;

    /** 来源单据类型，如 PURCHASE_INBOUND / SALE_OUTBOUND / STOCK_DAMAGE / STOCK_ADJUSTMENT */
    private String sourceType;
    private Long sourceId;
    /** 来源单据明细行 id（同单多行时用于幂等去重；历史/无明细来源为 NULL） */
    private Long sourceItemId;
    private String sourceNo;

    /** 组织维度（页内上下文，无上下文时为 NULL） */
    private Long orgId;

    /** 与 wms_inventory_log.trace_id 对应 */
    private String traceId;

    private Long operatorId;
    private String operatorName;
    private String remark;

    private Integer deleted;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
