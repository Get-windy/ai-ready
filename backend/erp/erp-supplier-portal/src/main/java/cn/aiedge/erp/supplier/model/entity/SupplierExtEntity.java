package cn.aiedge.erp.supplier.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 供应商专有属性扩展（{@code biz_party_supplier_ext}，1:1 于 {@code biz_party}）。
 *
 * <p>2026-09-28 供应商主数据并入 {@code biz_party}（方案 §3）后，供应商**主数据只有一份**
 * （{@code biz_party}，{@code roles='SUPPLIER'}）。但 {@code SupplierDTO} 里约 20 个
 * 供应商专有字段（类型/企业性质/注册资本/发票类型/合作状态/认证状态/门户状态…）
 * 在主表没有落点，而主表已 77 列（远超仓库「≤25 列 / 禁止上帝表」规范）不能再堆
 * ⇒ 按仓库既有的「往来单位子表」范式（同 {@code party_cert}/{@code party_bank}）
 * 下沉到本表，靠 {@link #partyId} 1:1 关联。
 *
 * <p>本表**有** {@code tenant_id}，属租户维度表 ⇒ 不登记进 {@code IGNORE_TENANT_TABLES}，
 * 由租户拦截器自动过滤与盖章。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("biz_party_supplier_ext")
public class SupplierExtEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 往来单位ID（biz_party.id），1:1 */
    private Long partyId;

    /** 供应商类型：1-生产商，2-代理商，3-经销商，4-服务商，5-其他 */
    private Integer supplierType;

    /** 企业性质：1-国有，2-民营，3-外资，4-合资，5-其他 */
    private Integer enterpriseNature;

    /** 注册资本（万元） */
    private BigDecimal registeredCapital;

    /** 成立日期 */
    private LocalDateTime establishmentDate;

    private String businessScope;

    /** 供应商主联系人（联系人的权威落点仍是 biz_party_contact，此处为档案上的主联系快照） */
    private String contactPerson;

    private String postalCode;

    /** 发票类型：1-增值税普通发票，2-增值税专用发票，3-其他 */
    private Integer invoiceType;

    /** 付款方式：1-月结30天，2-月结60天，3-预付，4-货到付款，5-其他 */
    private Integer paymentMethod;

    /** 付款账期（天） */
    private Integer paymentPeriod;

    /** 运输方式：1-自提，2-供应商送货，3-第三方物流，4-快递 */
    private Integer transportMethod;

    /** 合作状态：1-潜在，2-合格，3-战略，4-暂停，5-终止 */
    private Integer cooperationStatus;

    /** 认证状态：0-未认证，1-认证中，2-已认证，3-认证失败 */
    private Integer certificationStatus;

    /** 门户账户状态：0-未激活，1-已激活，2-已禁用，3-已锁定 */
    private Integer portalStatus;

    private String portalAccountId;

    /** 分类标签（JSON 数组） */
    private String categoryTags;

    /** 地理位置信息（JSON 对象） */
    private String locationInfo;

    /** 附件信息（JSON 数组） */
    private String attachmentInfo;

    /** 扩展字段（JSON 对象） */
    private String extInfo;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
