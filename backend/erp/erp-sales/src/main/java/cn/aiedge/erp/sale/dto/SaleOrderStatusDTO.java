package cn.aiedge.erp.sale.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 销售订单状态快照（订单状态查询 / 增量变更共用）。
 *
 * <p>对外的状态码固定为 DRAFT / SUBMITTED / CONFIRMED / SHIPPED / COMPLETED / CANCELLED，
 * 与内部 0~6 的单据状态一一映射，避免调用方解析中文文案。</p>
 */
@Data
public class SaleOrderStatusDTO {

    /** ERP 内部订单 ID（erp_sale_order.id） */
    private Long erpOrderId;

    /** 业务单号 */
    private String orderNo;

    /** 外部系统单号（原样保存，不拼接 source 前缀） */
    private String thirdPartyOrderNo;

    /** 对外状态码 */
    private String statusCode;

    /** 对外状态名（中文） */
    private String statusName;

    /** 是否已收款 */
    private Boolean paid;

    /** 是否已发货 */
    private Boolean shipped;

    /** 是否已完成 */
    private Boolean delivered;

    /** 是否已取消 */
    private Boolean cancelled;

    /** 最后更新时间 */
    private LocalDateTime updatedAt;

    /** 物流信息；当前订单主表无结构化物流快照时返回 null */
    private Object logistics;
}
