package cn.aiedge.erp.party.mapper;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * Party 分页/搜索查询参数
 */
@Data
public class PartyQueryParam {
    private String keyword;
    private Integer partyType;
    private Integer status;
    /**
     * 「所选分类 + 其后代分类」的 id 集合，由
     * {@code IPartyCategoryService#listSelfAndDescendantIds} 展开后填入。
     * <p>分类过滤**只认这个集合**（不再有单值 categoryId）：源系统的往来单位全部挂在
     * **最末级分类**上，只按父分类精确匹配会一条都查不到（点「餐饮客户」0 条、点「炸鸡小吃」307 条）。
     * 调用方必须自己完成展开，避免又退化成精确匹配。</p>
     */
    private List<Long> categoryIds;
    /**
     * 操作员数据权限收敛后的往来单位 id 集合（由 Controller 按
     * customer/supplier/logistics/other/partner 维度填入）。
     * <p>null = 该维度未配置 ⇒ 不限制；非 null 时 SQL 追加 {@code p.id IN (...)}。</p>
     */
    private List<Long> ids;
    /**
     * 操作员数据权限：区域维度收敛后的区域 id 集合（{@code erp_customer_region.id}）。
     * <p>null = 该维度未配置 ⇒ 不限制；非 null 时 SQL 用子查询换算成区域名称
     * （{@code biz_party.region} 存的是名称而非 id）后过滤。</p>
     */
    private List<Long> regionIds;
    /**
     * 操作员数据权限：客户级别维度收敛后的级别 id 集合（{@code biz_customer_grade.id}）。
     * <p>null = 该维度未配置 ⇒ 不限制；非 null 时 SQL 用子查询换算成级别名称
     * （{@code biz_party.party_level} 存的是名称而非 id）后过滤。</p>
     */
    private List<Long> gradeIds;
    /** 结款方式：1 挂账 / 0 现结（null=全部）——库中为整型列，须用数值类型避免 PG 类型不匹配 */
    private Integer settleType;
    /** 所属区域（模糊） */
    private String region;
    /** 默认经手人（模糊） */
    private String handler;
    /** 联系地址（模糊，含主联系人地址） */
    private String address;
    /** 客户来源 */
    private String customerSource;
    private LocalDate createTimeStart;
    private LocalDate createTimeEnd;
    private LocalDate lastTradeStart;
    private LocalDate lastTradeEnd;
    /** 多重身份（CUSTOMER/SUPPLIER/...），配合 showAsRole 使用 */
    private String role;
    /** 显示供应商中的客户：本类型 ∪ roles 含 role 的记录 */
    private Boolean showAsRole;
    /** 只显示开通商城账号 */
    private Boolean onlyMallAccount;
    /** 只显示无销售记录客户（以 last_trade_time 为空判定） */
    private Boolean onlyNoTrade;
    /** 客户级别（模糊，对应 party_level） */
    private String gradeName;
    /** 所属仓库（模糊） */
    private String warehouse;
    /** 推广人（模糊） */
    private String promoter;

    // ── 全部联系人子标签查询条件 ──
    /** 对应客户 */
    private Long customerId;
    /** 配送方式 */
    private String deliveryMethod;

    // ── 会员管理子标签查询条件 ──
    /** 客户编号/客户名称复合检索（模糊）——营销「会员管理」页的「筛选条件」 */
    private String partyKeyword;
    /** 会员名称/会员卡号（模糊） */
    private String memberKeyword;
    /** 联系电话（模糊） */
    private String phone;
    /** 会员级别 */
    private String memberLevel;
    /** 会员卡状态：NORMAL/STOPPED/EXPIRED */
    private String memberCardStatus;
    /** 会员生日（精确到日） */
    private LocalDate birthday;
    /** 年龄区间 */
    private Integer ageMin;
    private Integer ageMax;
    /** 当前积分区间 */
    private Integer pointsMin;
    private Integer pointsMax;

    /** 排序字段（白名单：partyCode / partyName / createTime，在 XML 内映射到列名，避免注入） */
    private String sortField;
    /** 排序方向：asc / desc */
    private String sortOrder;

    private Integer pageSize;
}
