package cn.aiedge.erp.b2b.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商城线下付款单（表 {@code mall_payment_record}，迁移 V11.690.0）。
 *
 * <p>与在线渠道回调分开：本表只记录「买家已表达付款意向、等待财务核对到账」这件事。
 * 只有 {@link #status} 被财务侧确认为 {@code CONFIRMED} 时，订单才允许被置为已支付 ——
 * 买家端任何操作都不能直接改状态，前端也不得本地伪造。</p>
 */
@Data
@TableName("mall_payment_record")
public class MallPaymentRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 支付渠道：线下转账 / 业务员代收 */
    public static final String CHANNEL_OFFLINE = "OFFLINE";

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final String STATUS_CANCELLED = "CANCELLED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private Long orderId;

    private String orderNo;

    /** 创建时的订单总额快照 */
    private BigDecimal amount;

    /** 支付渠道，当前固定 OFFLINE */
    private String channel;

    /** PENDING / CONFIRMED / CANCELLED */
    private String status;

    /** 买家备注（转账流水号、付款说明等） */
    private String remark;

    private Long createdBy;

    private LocalDateTime createdAt;

    /** 财务/管理员确认人 */
    private Long confirmedBy;

    private LocalDateTime confirmedAt;

    @TableLogic
    private Integer deleted;
}
