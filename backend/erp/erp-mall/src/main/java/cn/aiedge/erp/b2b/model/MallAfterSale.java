package cn.aiedge.erp.b2b.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 商城售后申请（{@code mall_after_sale}）。
 *
 * <p>权威结构见 {@code V11.692.0__Mall_AfterSale_Invoice.sql}。
 * 本实体只映射实际存在的列；不继承 {@link BaseEntity}（本表没有 create_by/update_by）。</p>
 */
@Data
@TableName("mall_after_sale")
public class MallAfterSale implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private Long tenantId;

    private Long orderId;

    private String orderNo;

    /** 提交申请的商城买家（shop_user.id） */
    private Long buyerId;

    /** RETURN=退货，EXCHANGE=换货 */
    private String type;

    private String reason;

    private String description;

    /** PENDING/PROCESSING/COMPLETED/REJECTED；本批只写入 PENDING */
    private String status;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
