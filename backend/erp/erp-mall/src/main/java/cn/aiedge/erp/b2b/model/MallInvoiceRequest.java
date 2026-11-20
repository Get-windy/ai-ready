package cn.aiedge.erp.b2b.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商城发票开具申请（{@code mall_invoice_request}）。
 *
 * <p>只登记开票要素与金额；税控开票、发票文件生成不在本期范围。
 * 权威结构见 {@code V11.692.0__Mall_AfterSale_Invoice.sql}。</p>
 */
@Data
@TableName("mall_invoice_request")
public class MallInvoiceRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private Long tenantId;

    private Long orderId;

    private String orderNo;

    /** 提交申请的商城买家（shop_user.id） */
    private Long buyerId;

    /** NORMAL=普通发票，SPECIAL=专用发票 */
    private String invoiceType;

    /** 发票抬头 */
    private String title;

    /** 纳税人识别号（专票必填） */
    private String taxNo;

    /** 开户行及账号（专票可选） */
    private String bankAccount;

    /** 地址电话（专票可选） */
    private String addressPhone;

    /** 接收发票的邮箱 */
    private String email;

    /** 开票金额：服务端取订单总额写入，不接受前端传值 */
    private BigDecimal amount;

    /** PENDING/ISSUED/REJECTED；本批只写入 PENDING */
    private String status;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
