package cn.aiedge.erp.purchase.inbound.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
public class PurchaseInboundItemDTO {

    private Long productId;

    private String productCode;

    private String productName;

    private String productSpec;

    private String productUnit;

    private Long orderItemId;

    private BigDecimal orderQuantity;

    private BigDecimal unitPrice;

    private BigDecimal unitCost;

    private BigDecimal taxRate;

    private String batchNo;

    private String remark;

    /**
     * 序列号列表（瞬态，不落明细表）。
     *
     * <p>BeanUtils.copyProperties 会原样映射到实体同名字段；真正的采集发生在
     * 确认入库（{@code confirmWarehouse}）时，因为明细表没有 serial_no 列，
     * 确认入库请求需要再次携带本列表（见 PurchaseInboundController）。</p>
     */
    private List<String> serialNos;
}