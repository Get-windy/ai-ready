package cn.aiedge.erp.batchsn.service;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 批次台账（{@code batch_number} + {@code batch_flow_record}）的**唯一写入口**。
 *
 * <p><b>定位</b>：{@code erp_stock} 是「商品 × 仓库」的单行汇总账（唯一索引
 * {@code (tenant_id, product_id, warehouse_id) WHERE deleted=0}），刻意不按批次拆行；
 * 批次维度的在手量、生产日期、有效期由本服务维护。两者是同一笔业务的**两个账本维度**，
 * 必须在同一事务内一起变动，否则会出现"仓库账变了、批次账没变"的漂移。</p>
 *
 * <p><b>键与幂等</b>：批次行的业务键是
 * {@code (tenant_id, product_id, warehouse_id, batch_no)}
 * （逻辑删除条件 {@code is_deleted = 0}，对应迁移 V11.646.0 的部分唯一索引）——
 * 仓库是业务键的一部分，否则两个仓库的同一批次会共用数量、调拨净额变 0。
 * 每次数量变动写一条 {@code batch_flow_record}，其幂等键分两套
 * （对应迁移 V11.647.0 的两个部分唯一索引）：</p>
 * <ul>
 *   <li>有明细行 ID：{@code (tenant_id, source_type, source_item_id, batch_id, flow_type)}；</li>
 *   <li>无明细行 ID：{@code (tenant_id, source_type, flow_id, batch_id, flow_type)}。</li>
 * </ul>
 * <p>事件重投/补跑时命中已有流水即视为已入账，直接跳过，不会重复加减数量；
 * 同一单据的多行明细因 {@code source_item_id} 不同而各自入账。</p>
 *
 * <p><b>生效范围</b>：只有商品开启了批次特性
 * （{@code erp_product.is_batch_expiry_managed = 1 OR is_batch_managed = 1}）
 * 且 {@code batchNo} 非空时才记账；其余情况**静默跳过**（不抛异常）。
 * 强制批次必填属于单据校验，不在本服务职责内。</p>
 */
public interface BatchLedgerService {

    /** 流水类型：入库（对应 {@code batch_number} 增加）。 */
    String FLOW_IN = "IN";

    /** 流水类型：出库（对应 {@code batch_number} 减少）。 */
    String FLOW_OUT = "OUT";

    /**
     * 批次台账变动入参。
     *
     * @param productId       商品 ID
     * @param warehouseId     仓库 ID
     * @param locationId      库位 ID（可为 null）
     * @param batchNo         批次号（为空则跳过）
     * @param quantity        变动数量（正数；方向由调用的方法决定）
     * @param productionDate  生产日期（可为 null）
     * @param validityDate    显式有效期（可为 null，null 时按生产日期 + 商品保质期推导）
     * @param sourceType      来源单据类型（幂等键的一部分，同时写入流水便于追溯）
     * @param sourceId        来源单据 ID（无明细行 ID 时作为幂等键，可为 null）
     * @param sourceItemId    来源明细行 ID（幂等键的首选口径，可为 null）
     * @param sourceNo        来源单据号
     * @param operatorId      操作人 ID（可为 null）
     * @param operatorName    操作人姓名（可为 null）
     */
    record Entry(Long productId,
                 Long warehouseId,
                 Long locationId,
                 String batchNo,
                 BigDecimal quantity,
                 LocalDate productionDate,
                 LocalDate validityDate,
                 String sourceType,
                 Long sourceId,
                 Long sourceItemId,
                 String sourceNo,
                 Long operatorId,
                 String operatorName) {
    }

    /**
     * 入库：批次已存在则累加 {@code total_quantity / available_quantity}，
     * 不存在则按本次信息新建批次，并写一条 {@code flow_type = IN} 的流水。
     *
     * @return true=已入账；false=按规则跳过（未开启批次特性 / 批次号为空 / 重复入账）
     */
    boolean applyInbound(Entry entry);

    /**
     * 出库：扣减批次可用量并写一条 {@code flow_type = OUT} 的流水。
     *
     * <p>批次不存在时**只记 warning 并跳过**（过渡期存量单据没有批次）；
     * 批次存在但可用量不足时抛业务异常（批次账不允许被扣成负数）。</p>
     *
     * @return true=已入账；false=按规则跳过（未开启批次特性 / 批次号为空 / 重复入账 / 批次不存在）
     */
    boolean applyOutbound(Entry entry);
}
