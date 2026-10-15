package cn.aiedge.erp.finance.subjectmap;

/**
 * 业财集成里用到的**记账角色** —— 「一笔业务里这个位置该挂哪个会计科目」。
 *
 * <h3>为什么要有它</h3>
 * <p>原先这些科目码是**写死在代码里的字符串**（{@code setSubjectCode("1122")}），
 * 散落在采购/销售/收付款/费用/固定资产五个集成服务里。后果是：换一套会计科目表
 * （不同行业、不同租户的科目体系本就不同）就得改代码重新发版。本枚举把这些位置
 * <b>命名</b>出来，具体科目码由 {@code finance_accounting_subject_map} 表按租户配置，
 * 见 {@link AccountingSubjectResolver}。</p>
 *
 * <h3>默认值 = 改造前写死在代码里的那一个</h3>
 * <p>每个角色的 {@link #getDefaultCode()} 就是本次重构前源码里的字面量，
 * 逐个取自 {@code setSubjectCode} 调用点。配不到就回落它 ⇒ <b>本次改造对既有账务
 * 零行为变化</b>（没建配置的租户记账结果完全一样）。</p>
 *
 * <h3>两个「存货」角色不是笔误</h3>
 * <p>{@link #INVENTORY_PURCHASE}(1403) 与 {@link #INVENTORY_SALES}(1405) 在改造前的代码里
 * 就是两个不同的码（采购入库借记 1403、销售结转成本贷记 1405）。本枚举<b>如实保留两个槽位</b>，
 * 不替租户合并——商贸企业通常把两者都指向 1405，那是配置的选择，不是代码该替它决定的事。</p>
 */
public enum AccountingSubjectRole {

    /** 销售出库/退货：借记应收 */
    ACCOUNTS_RECEIVABLE("accounts_receivable", "应收账款", "1122", "销售出库、销售退货：往来科目行（挂客户辅助核算）"),

    /** 销售出库：贷记收入 */
    MAIN_REVENUE("main_revenue", "主营业务收入", "6001", "销售出库：确认收入"),

    /** 销售出库：借记成本 */
    COST_OF_SALES("cost_of_sales", "主营业务成本", "6401", "销售出库：结转销售成本；退货时反向转回"),

    /** 销售出库：贷记存货（成本段对手科目） */
    INVENTORY_SALES("inventory_sales", "库存商品（销售成本对应）", "1405", "销售出库成本段的贷方；退货时反向转回"),

    /** 采购入库：借记存货 */
    INVENTORY_PURCHASE("inventory_purchase", "存货（采购入库）", "1403", "采购入库：借记存货；采购退货时反向冲减"),

    /** 采购入库：贷记应付 */
    ACCOUNTS_PAYABLE("accounts_payable", "应付账款", "2202", "采购入库：贷记应付；付款、采购退货冲减"),

    /** 收付款：银行侧 */
    BANK_DEPOSIT("bank_deposit", "银行存款", "1002", "收付款单的资金侧（默认银行存款，票据/现金账户可另配）"),

    /** 预收款单 */
    ADVANCE_RECEIPT("advance_receipt", "预收账款", "2203", "预收款单：贷记预收（负债，不是应收账款）"),

    /** 预付款单 */
    PREPAYMENT("prepayment", "预付账款", "1123", "预付款单：借记预付（资产）"),

    /** 费用单兜底：明细没指定费用项时用它 */
    DEFAULT_EXPENSE("default_expense", "管理费用（费用兜底）", "6602", "费用单明细未指定费用项时的借方兜底"),

    /** 费用单贷方 */
    OTHER_PAYABLE("other_payable", "其他应付款", "2241", "费用单：贷记其他应付款"),

    /** 固定资产折旧：借记折旧费 */
    DEPRECIATION_EXPENSE("depreciation_expense", "折旧费", "6604", "固定资产计提折旧：借记折旧费"),

    /** 固定资产折旧：贷记累计折旧 */
    ACCUMULATED_DEPRECIATION("accumulated_depreciation", "累计折旧", "1602", "固定资产计提折旧：贷记累计折旧（备抵科目）");

    private final String key;
    private final String label;
    private final String defaultCode;
    private final String desc;

    AccountingSubjectRole(String key, String label, String defaultCode, String desc) {
        this.key = key;
        this.label = label;
        this.defaultCode = defaultCode;
        this.desc = desc;
    }

    /** 配置表里的 {@code role_key}（稳定标识，不随中文名变化） */
    public String getKey() {
        return key;
    }

    /** 管理员界面上显示的业务名称 */
    public String getLabel() {
        return label;
    }

    /** 改造前写死在代码里的科目码；配置缺失时回落到它 */
    public String getDefaultCode() {
        return defaultCode;
    }

    /** 这个位置在业务上代表什么（界面上作为说明文字） */
    public String getDesc() {
        return desc;
    }

    /** 按 {@code role_key} 找枚举；认不出返回 null（调用方自行决定是报错还是忽略） */
    public static AccountingSubjectRole ofKey(String key) {
        if (key == null) {
            return null;
        }
        for (AccountingSubjectRole role : values()) {
            if (role.key.equals(key)) {
                return role;
            }
        }
        return null;
    }
}
