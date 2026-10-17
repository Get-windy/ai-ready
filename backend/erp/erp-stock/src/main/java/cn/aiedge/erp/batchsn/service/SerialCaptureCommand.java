package cn.aiedge.erp.batchsn.service;

import cn.aiedge.erp.stock.entity.Product;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.util.List;

/**
 * 序列号采集入参（入库登记 / 出库核销共用）。
 *
 * <p><b>为什么需要 product 对象而不是 productId</b>：调用方在明细循环前已经用
 * {@code ProductFeatureValidator#prefetch} 一次性取回了商品档案，直接传入可避免
 * 逐行 N+1，也能复用同一份档案判断 {@code is_serial_managed}。</p>
 *
 * <p><b>来源字段与幂等键</b>：</p>
 * <ul>
 *   <li>入库幂等键：{@code (source_type, source_id, source_item_id, serial_no)}；</li>
 *   <li>出库幂等键：{@code (source_type, source_item_id, serial_no)} + 目标状态。</li>
 * </ul>
 * <p>sourceItemId 是首选口径（同一单据的多行明细各自独立），没有明细行 ID 时
 * 退化为 sourceId。序列号主表只保存最近一次来源，历史流转看 serial_flow_record。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
@Accessors(chain = true)
public class SerialCaptureCommand {

    /** 商品档案（为空时静默跳过，不阻断业务）。 */
    private Product product;

    /** 本次变动的数量（必须为正整数；与去重后的序列号个数一致）。 */
    private BigDecimal quantity;

    /** 请求携带的序列号列表（允许重复，服务内去重后再校验数量）。 */
    private List<String> serialNos;

    /** 业务场景（写进异常文案，例如「采购入库」「销售出库」）。 */
    private String scene;

    /** 来源类型：PURCHASE_INBOUND / SALE_OUTBOUND。 */
    private String sourceType;

    /** 来源单据 ID（入库单 / 出库单主键）。 */
    private Long sourceId;

    /** 来源明细行 ID（erp_*_item 主键）。 */
    private Long sourceItemId;

    /** 来源单据号（写入流水 flow_no）。 */
    private String sourceNo;

    /** 仓库 ID。 */
    private Long warehouseId;

    /** 仓库名称（用于 current_location 与流水的可读位置）。 */
    private String warehouseName;

    /** 库位 ID。 */
    private Long locationId;

    /** 库位名称/编码（优先于仓库名写入 current_location）。 */
    private String locationName;

    /** 批次 ID（可为 null，由调用方按需查批次台账）。 */
    private Long batchId;

    /** 批次号。 */
    private String batchNo;

    /** 采购订单 ID（入库时写 serial_number.purchase_order_id）。 */
    private Long purchaseOrderId;

    /** 采购订单号（入库时写 serial_number.purchase_order_no）。 */
    private String purchaseOrderNo;

    /** 销售订单 ID（出库时写 serial_number.sale_order_id）。 */
    private Long saleOrderId;

    /** 销售订单号（出库时写 serial_number.sale_order_no）。 */
    private String saleOrderNo;

    /** 操作人 ID（字符串，兼容不同主体类型）。 */
    private String operatorId;

    /** 操作人姓名。 */
    private String operatorName;
}
