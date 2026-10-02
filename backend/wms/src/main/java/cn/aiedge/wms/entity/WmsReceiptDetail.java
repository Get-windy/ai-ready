package cn.aiedge.wms.entity;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_receipt_detail")
@Schema(description = "收货明细")
public class WmsReceiptDetail extends BaseEntity {
    @Schema(description = "关联收货任务ID")
    private Long taskId;
    @Schema(description = "行号")
    private Integer lineNo;
    @Schema(description = "商品ID")
    private Long productId;
    @Schema(description = "商品编码")
    private String productCode;
    @Schema(description = "商品名称")
    private String productName;
    @Schema(description = "商品规格")
    private String productSpec;
    @Schema(description = "单位")
    private String productUnit;
    @Schema(description = "应收数量")
    private BigDecimal expectedQuantity;
    @Schema(description = "实收数量")
    private BigDecimal receivedQuantity;
    @Schema(description = "破损数量（不入库，需红冲/调整）")
    private BigDecimal brokenQuantity;
    @Schema(description = "入库核定成本单价（由采购订单价带入，收货确认时传给库存；NULL=无可靠成本，保持原单价；不可界面手工录入）")
    private BigDecimal unitCost;
    @Schema(description = "已上架数量")
    private BigDecimal putawayQuantity;
    @Schema(description = "上架货位ID")
    private Long locationId;
    @Schema(description = "上架货位编码")
    private String locationCode;
    @Schema(description = "批次号")
    private String batchNo;
    @Schema(description = "生产日期")
    private LocalDateTime productionDate;
    @Schema(description = "有效期至")
    private LocalDateTime validityDate;
    @Schema(description = "状态 0-待收货 1-已收货 2-已上架")
    private Integer status;
    @Schema(description = "备注")
    private String remark;
}
