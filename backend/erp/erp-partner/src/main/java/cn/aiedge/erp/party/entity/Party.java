package cn.aiedge.erp.party.entity;

import cn.aiedge.base.annotation.DataMask;
import cn.aiedge.base.annotation.DataMaskNumber;
import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Getter
@Setter
@EqualsAndHashCode(callSuper = false)
@TableName("biz_party")
public class Party {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String partyCode;

    private String partyName;

    private String shortName;

    /** 助记码（基础资料快速检索，如物流公司/客户名称拼音首字母） */
    private String mnemonicCode;

    private Integer partyType;

    /**
     * 关联的平台租户：交易对手本身是平台上的另一家租户时填写。
     *
     * <p>与 {@code internalOrgId} 的区别：后者是同一租户内跨法人，本字段是**跨租户**。
     * 关联后，双方的跨租户共享仍必须经 {@code tenant_link} 双边同意（见身份与主体模型设计 §3.7）。</p>
     */
    private Long linkedTenantId;

    /**
     * 是否「内部往来单位」（B7-3 法人间内部交易）：1 是 / 0 否。
     *
     * <p>法人 A 调货给法人 B = A 视同销售、B 视同采购，两边各需一个客户/供应商主体 ——
     * 这个主体就是**对方法人**，用本标记的虚拟往来单位承载（系统按法人自动生成，
     * 一个法人至多一条；复用 {@code roles} 的「既是客户又是供应商」多重身份）。</p>
     */
    private Integer isInternal;

    /** 该内部单位代表哪个法人（{@code sys_org.id}）；仅 {@code isInternal=1} 时有值。 */
    private Long internalOrgId;

    private Long categoryId;

    private String partyLevel;

    // 金额型敏感字段：只支持「可见/不可见」（不可见时不下发，而不是给 0）
    @DataMaskNumber(table = "biz_party")
    private BigDecimal creditLimit;

    @DataMaskNumber(table = "biz_party")
    private BigDecimal currentDebt;

    private Integer settlementType;

    private Integer settlementDays;

    @DataMask(type = "CUSTOM", maskPrefixLen = 4, maskSuffixLen = 4, table = "biz_party")
    private String unifiedCode;

    private String businessLicense;

    @DataMask(type = "CUSTOM", maskPrefixLen = 4, maskSuffixLen = 4, table = "biz_party")
    private String taxNumber;

    @DataMask(type = "CUSTOM", maskPrefixLen = 2, maskSuffixLen = 2, table = "biz_party")
    private String bankName;

    @DataMask(type = "BANK_CARD", table = "biz_party")
    private String bankAccount;

    // ── 纳税人信息（基础资料：公司全称 / 地址 / 开户行地址） ──
    private String companyFullName;

    private String address;

    private String bankAddress;

    @DataMask(type = "PHONE", table = "biz_party")
    private String phone;

    private String fax;

    @DataMask(type = "EMAIL", table = "biz_party")
    private String email;

    private String website;

    @DataMask(type = "CUSTOM", maskPrefixLen = 1, table = "biz_party")
    private String legalPerson;

    @DataMask(type = "PHONE", table = "biz_party")
    private String legalPersonPhone;

    private Integer status;

    private String remark;

    // ── 默认经手人（客户主数据：销售单据默认带出的业务员/经手人） ──
    private Long defaultHandlerId;

    private String defaultHandlerName;

    // ── 期初信息 ──
    /** 期初应付金额 */
    private BigDecimal openingPayable;

    /** 期初预付金额 */
    private BigDecimal openingPrepaid;

    // ── 供应商经营信息 ──
    /** 经营系列 */
    private String operatingSeries;

    /** 经营面积 */
    private BigDecimal operatingArea;

    // ── 账期（动态付款期限 / 固定账期 / 结算期） ──
    /** 付款期限方式：DYNAMIC 动态付款期限 / FIXED 固定账期 */
    private String paymentTermType;

    /** 动态付款期限(天) */
    private Integer paymentDays;

    /** 固定账期日(号) */
    private Integer fixedPaymentDay;

    /** 结算期(号) */
    private Integer settlementDay;

    /** 启用价格跟踪：0-否 1-是 */
    private Integer priceTrackEnabled;

    /** 多重身份，逗号分隔：CUSTOMER/SUPPLIER/LOGISTICS/OTHER */
    private String roles;

    // ── 客户列表/表单专属字段（V11.151.0） ──
    /** 所属仓库 */
    private String warehouseName;

    /** 所属区域 */
    private String region;

    // ── 所在地区（省/市/区县，来源 sys_region 行政区划；保存时同步默认联系人所在地区） ──
    /** 所在地区-省 */
    private String province;

    /** 所在地区-市 */
    private String city;

    /** 所在地区-区县 */
    private String district;

    /** 推广人ID */
    private Long promoterId;

    /** 推广人 */
    private String promoterName;

    /** 买家账号（商城账号） */
    private String buyerAccount;

    /** 客户一票通 */
    private String customerOnePass;

    /** 客户来源 */
    private String customerSource;

    /** 营业执照有效期 */
    private LocalDate businessLicenseExpiry;

    /** 最近交易时间 */
    private LocalDateTime lastTradeTime;

    /** 动态收款期限（天） */
    private Integer creditDays;

    /** 固定账期（号） */
    private Integer fixedCreditDay;

    /** 结算期（号） */
    private Integer statementDay;

    /** 期初应收金额 */
    private BigDecimal openingReceivable;

    /** 期初预收金额 */
    private BigDecimal openingPreReceived;

    // ── 个人会员扩展字段（party_level = 'MEMBER' 时使用） ──
    private String memberCardNo;

    private LocalDate birthday;

    private Integer points;

    // ── 会员管理子标签字段（V11.151.0） ──
    /** 会员名称 */
    private String memberName;

    /** 会员级别 */
    private String memberLevel;

    /** 会员卡状态：NORMAL 正常 / STOPPED 停用 / EXPIRED 已过期 */
    private String memberCardStatus;

    /** 会员卡有效期（起） */
    private LocalDate memberValidStart;

    /** 会员卡有效期（止） */
    private LocalDate memberValidEnd;

    /** 累计消费额 */
    private BigDecimal memberTotalConsume;

    /** 发卡时间 */
    private LocalDateTime memberIssueTime;

    /** 初始积分 */
    private Integer memberInitialPoints;

    /**
     * 真实建档日期（外链同步自源系统的 createtime，见 V11.611.0 加列）。
     * ⚠️ 别用 createTime 代替它：createTime 是"这行写进我们库的时刻"，外链同步批量导入时
     * 同一批会挤在同一个时间戳上（实测单值最多 2223 行），按它筛"新增日期"筛到的是导入批次。
     */
    private LocalDateTime establishTime;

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
