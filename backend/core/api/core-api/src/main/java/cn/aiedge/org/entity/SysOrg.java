package cn.aiedge.org.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 组织主数据（{@code sys_org}，B7-1）。
 *
 * <p>树形结构：{@code parentId} 指向同表父节点，顶层为 0。</p>
 *
 * <p><b>「组织」与「法人」是两个概念</b>：任意节点都是「组织」（业务发生单位），
 * 而 {@code orgType = COMPANY} 的节点才是「法人」（纳税 / 核算主体）。</p>
 *
 * <p><b>法人归属靠冗余列，不靠遍历祖先猜</b>：{@code COMPANY} 节点
 * {@code isLegalEntity = 1} 且 {@code legalEntityId = 自身 id}；其下所有节点的
 * {@code legalEntityId} 指向该 COMPANY。该列由服务端在新建 / 改父子关系时**级联维护**
 * （见 {@code SysOrgServiceImpl#cascadeLegalEntity}），因此「这单属于哪个法人」
 * 只需一条查询读 {@code legal_entity_id}。</p>
 *
 * <p><b>租户口径</b>：本表带 {@code tenant_id} 且**不**在
 * {@code MyBatisPlusConfig.isTenantIgnoredTable} 内 ⇒ 由租户拦截器按会话租户自动过滤。
 * 红线：{@code tenant_id} 优先于组织维度，组织过滤绝不能让 A 租户看到 B 租户数据。</p>
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("sys_org")
public class SysOrg {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 组织编码（同租户内唯一） */
    private String code;

    /** 组织名称 */
    private String name;

    /** 父组织 id，顶层为 0 */
    private Long parentId;

    /** 组织类型，取值见 {@link cn.aiedge.org.model.OrgType} */
    private String orgType;

    /** 祖级路径（不含自身），顶层为 "0"，如 "0,12,34" */
    private String levelPath;

    /** 是否法人：1 是（仅 COMPANY）/ 0 否 */
    private Integer isLegalEntity;

    /** 所属法人的 sys_org.id；COMPANY 节点为自身 */
    private Long legalEntityId;

    /** 法人代表（仅 COMPANY 填写） */
    private String legalPerson;

    /** 统一社会信用代码（仅 COMPANY 填写） */
    private String taxNo;

    /** 注册地址（仅 COMPANY 填写） */
    private String regAddress;

    /** 开票抬头（仅 COMPANY 填写） */
    private String invoiceTitle;

    /** 开户行（仅 COMPANY 填写） */
    private String bankName;

    /** 银行账号（仅 COMPANY 填写） */
    private String bankAccount;

    /**
     * 法人间内部交易的结算价策略（B7-3，仅 COMPANY 节点有意义）：
     * {@code COST} 成本价（默认）/ {@code COST_PLUS} 成本加成 / {@code MARKET} 市场价 / {@code MANUAL} 手工指定。
     *
     * <p>由**调出法人**（销方）的策略定价 —— 它直接影响两边税负，故留给业务配置，
     * 不由代码替客户定死。</p>
     */
    private String internalPriceMode;

    /** 成本加成率（{@code internalPriceMode = COST_PLUS} 时生效，0.1 表示加价 10%）。 */
    private BigDecimal internalMarkupRate;

    /** 状态：1 启用 / 0 停用 */
    private Integer status;

    /** 同层展示排序号，越小越前 */
    private Integer sortNo;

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
