package cn.aiedge.erp.batchsn.service;

/**
 * 单据序列号采集服务：采购入库登记、销售出库校验/核销。
 *
 * <h3>职责边界</h3>
 * <p>本服务只维护 {@code serial_number}（序列号主表）与
 * {@code serial_flow_record}（流转流水）。库存数量本身由
 * {@code InventoryChangeEvent → InventoryChangeEventListener → InventoryService}
 * 过账，批次维度由 {@link BatchLedgerService} 维护，三者是同一笔业务的不同账本维度，
 * 必须在**同一事务**内一起变动。因此本服务的实现方法均标注
 * {@code @Transactional(rollbackFor = Exception.class)}，失败会连同单据状态、
 * 库存事件一起回滚。</p>
 *
 * <h3>为什么入参是瞬态列表</h3>
 * <p>{@code erp_purchase_inbound_item / erp_sale_outbound_item} 没有
 * {@code serial_no} 列，序列号列表由实体上的 {@code @TableField(exist = false)}
 * 字段随请求传入。明细行落库后该列表不会保留，因此**过账请求需要再次携带**
 * （采购确认入库 / 销售发货）。</p>
 *
 * <h3>当前接入点</h3>
 * <ul>
 *   <li>采购入库：{@code PurchaseInboundServiceImpl#updateStock}（确认入库）；</li>
 *   <li>销售出库：{@code SaleOutboundServiceImpl#postOutbound}（发货/WMS 回写）。</li>
 * </ul>
 *
 * <h3>后续接入点（本期刻意不做，避免一次改动覆盖过多单据）</h3>
 * <ul>
 *   <li>采购退货 / 销售退货 / 换货；</li>
 *   <li>其他入库、其他出库；</li>
 *   <li>调拨（调出核销、调入登记）；</li>
 *   <li>报损、报溢、盘点调整；</li>
 *   <li>期初库存导入；</li>
 *   <li>WMS 直接回写（需在 WMS 请求体中补 serialNos）。</li>
 * </ul>
 * <p>这些路径目前只由 {@link ProductFeatureValidator} 记 warning，不做强制。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public interface SerialCaptureService {

    /**
     * 采购入库登记序列号。
     *
     * <p>仅当商品 {@code is_serial_managed = 1} 时处理，否则直接返回。规则：</p>
     * <ol>
     *   <li>序列号去重后数量必须等于入库数量（数量必须为正整数）；</li>
     *   <li>同号已存在：同来源明细且仍为 AVAILABLE → 幂等跳过；状态非 AVAILABLE →
     *       抛「已出库/不可用」；来源不同但 AVAILABLE → 抛「已存在」；</li>
     *   <li>新号写入 serial_number（AVAILABLE / WAREHOUSE）并写一条 flow_type=IN 的流水。</li>
     * </ol>
     *
     * @param command 采集参数
     */
    void captureInbound(SerialCaptureCommand command);

    /**
     * 销售出库校验并核销序列号。
     *
     * <p>仅当商品 {@code is_serial_managed = 1} 时处理，否则直接返回。规则：</p>
     * <ol>
     *   <li>序列号去重后数量必须等于出库数量（数量必须为正整数）；</li>
     *   <li>序列号必须存在、状态为 AVAILABLE、商品匹配、仓库匹配；</li>
     *   <li>核销后状态置为 IN_USE（枚举无 SOLD，用 IN_USE 表示已售出/使用中），
     *       阶段置为 EOF_CUSTOMER，并写一条 flow_type=OUT 的流水；</li>
     *   <li>同一来源明细行重复过账且已处于目标状态 → 幂等跳过。</li>
     * </ol>
     *
     * @param command 采集参数
     */
    void captureOutbound(SerialCaptureCommand command);
}
