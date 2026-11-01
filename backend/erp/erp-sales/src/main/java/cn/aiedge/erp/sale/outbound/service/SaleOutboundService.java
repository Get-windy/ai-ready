package cn.aiedge.erp.sale.outbound.service;

import cn.aiedge.erp.sale.outbound.dto.SaleOutboundQueryDTO;
import cn.aiedge.erp.sale.outbound.entity.SaleOutbound;
import cn.aiedge.erp.sale.outbound.entity.SaleOutboundItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public interface SaleOutboundService extends IService<SaleOutbound> {

    SaleOutbound getByOutboundNo(String outboundNo);

    /** 详情（含单据归属校验：无权查看他人单据时抛 forbidden） */
    SaleOutbound getDetail(Long id);

    /** 按单据分页查询（对标文档 40 项查询条件） */
    Page<SaleOutbound> pageList(SaleOutboundQueryDTO query);

    /** 按明细分页查询（对标文档 18 项查询条件，分页口径 = 明细行） */
    Page<Map<String, Object>> pageDetail(SaleOutboundQueryDTO query);

    List<SaleOutbound> listByCustomerId(Long customerId);

    List<SaleOutbound> listByOrderId(Long orderId);

    String generateOutboundNo();

    SaleOutbound createOutbound(SaleOutbound outbound, List<SaleOutboundItem> items);

    SaleOutbound createFromOrder(Long orderId);

    SaleOutbound updateOutbound(Long outboundId, SaleOutbound outbound, List<SaleOutboundItem> items);

    SaleOutbound submitForApproval(Long outboundId);

    SaleOutbound approve(Long outboundId, Long approverId, String note);

    SaleOutbound reject(Long outboundId, String reason);

    SaleOutbound startPicking(Long outboundId, Long pickerId);

    SaleOutboundItem pickItem(Long itemId, BigDecimal outboundQuantity, String batchNo);

    SaleOutbound completePicking(Long outboundId);

    SaleOutbound startPacking(Long outboundId, Long packerId);

    SaleOutboundItem packItem(Long itemId);

    SaleOutbound completePacking(Long outboundId);

    SaleOutbound ship(Long outboundId, Long shipperId, String trackingNumber, String logisticsCompany);

    /**
     * 发货（携带序列号）。
     *
     * <p>明细表没有 serial_no 列，序列号列表不会随明细落库；需要在发货时由请求体
     * 再次携带。实现会按明细行 ID（回退 lineNo）合并到数据库明细上，并在
     * {@code postOutbound} 同一事务内完成校验/核销。</p>
     *
     * @param serialPayload 仅需 {@code id/lineNo + serialNos} 的明细列表，可为 null（未携带）
     */
    SaleOutbound ship(Long outboundId, Long shipperId, String trackingNumber,
                      String logisticsCompany, List<SaleOutboundItem> serialPayload);

    SaleOutbound complete(Long outboundId);

    SaleOutbound cancel(Long outboundId, String reason);

    void calculateTotals(Long outboundId);

    List<SaleOutboundItem> getItems(Long outboundId);

    SaleOutboundItem addItem(Long outboundId, SaleOutboundItem item);

    SaleOutboundItem updateItem(Long itemId, SaleOutboundItem item);

    void removeItem(Long itemId);

    /**
     * 删除出库单（仅草稿可删，且级联软删明细）。
     * 服务端独立校验状态：Controller 直接用 removeBatchByIds 会绕过校验，已过账单据也能被删。
     */
    void deleteOutbound(Long outboundId);

    /**
     * 批量删除出库单（逐个走 {@link #deleteOutbound(Long)}，同一事务，任一失败全部回滚）
     *
     * @return 是否有单据被删除（空集合返回 false，与 MyBatis-Plus 原行为一致）
     */
    boolean deleteOutbounds(List<Long> ids);

    void updateStock(Long outboundId);

    /**
     * 出库过账（携带序列号）。
     *
     * @param serialPayload 发货请求携带的序列号列表（可为 null）
     */
    void updateStock(Long outboundId, List<SaleOutboundItem> serialPayload);

    /**
     * 发货确认回调：从销售订单创建/定位销售出库单，推进为已发货，并交 {@code postOutbound} 过账。
     *
     * <p><b>两个触发源共用本方法</b>：WMS 确认发货（{@code ShipServiceImpl.confirmShip} →
     * {@code ShipConfirmedEvent}）与 ERP 订单级确认出库（{@code SaleOrderServiceImpl.confirmShipment}）。</p>
     *
     * <p><b>扣减口径（勿再据旧注释误判）</b>：WMS 侧已用 {@code InventoryService} 完成
     * <b>库位级物理减</b>；{@code erp_stock} 的记账在 {@code postOutbound} 里做（发
     * {@code InventoryChangeEvent} DECREASE，唯一裁决点），并以 {@code erp_sale_outbound.stock_posted}
     * 幂等去重 ⇒ 两个触发源都调也不会重复扣。本方法自身不重复扣库位账。</p>
     */
    SaleOutbound confirmFromWms(Long saleOrderId);

    /**
     * 导出售库单列表（按当前查询条件返回全部命中数据，供 Excel 流式导出）
     */
    List<SaleOutbound> exportList(SaleOutboundQueryDTO query);

    /**
     * 批量写入物流备注（列表页「物流备注」功能，真实落库到 logistics_remark）
     *
     * @return 实际更新的单据数
     */
    int batchUpdateLogisticsRemark(List<Long> ids, String logisticsRemark);

    /**
     * 复制出库单（从已有出库单复制为草稿）
     */
    SaleOutbound copyOutbound(Long sourceId);

    /**
     * 批量导入出库单
     */
    int importOutbound(org.springframework.web.multipart.MultipartFile file);

    /**
     * 计算商品价格（前端选品时调用，对标Odoo pricelist / SAP条件定价）
     *
     * @param customerId 客户ID
     * @param productId 商品ID
     * @param quantity 数量
     * @param unitPrice 手动输入单价（可选，null则自动计算）
     * @return 计算结果（含最终价、各价格等级、折扣信息等）
     */
    Map<String, Object> calculateItemPrice(Long customerId, Long productId, BigDecimal quantity, BigDecimal unitPrice);
}