package cn.aiedge.org.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 账套（{@code sys_accounting_book}，B7-3 启用；B7-1 只建结构）。
 *
 * <p><b>账套挂在「法人」上</b>：{@code orgId} 必须指向 {@code orgType = COMPANY} 且
 * {@code is_legal_entity = 1} 的组织节点（法人）。多法人 = 多账套。</p>
 *
 * <p><b>单人单法人阶段只允许启用 1 个账套</b>：其余账套先建结构、置为未启用
 * （{@code status = 0}）；启用唯一的约束由 {@code SysAccountingBookServiceImpl} 兜底。</p>
 *
 * <p><b>租户口径</b>：本表带 {@code tenant_id} 且**不**在
 * {@code MyBatisPlusConfig.isTenantIgnoredTable} 内 ⇒ 由租户拦截器按会话租户自动过滤。</p>
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("sys_accounting_book")
public class SysAccountingBook {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 所属法人（{@code sys_org.id}，org_type=COMPANY） */
    private Long orgId;

    /** 账套编码（同租户内唯一） */
    private String code;

    /** 账套名称 */
    private String name;

    /** 会计年度起始（MM-DD，如 01-01） */
    private String fiscalYearStart;

    /** 记账本位币（引用 bas_currency.code） */
    private String currency;

    /** 科目表标识 */
    private String chartOfAccounts;

    /** 状态：1 启用 / 0 停用 */
    private Integer status;

    private String remark;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Long updateBy;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
