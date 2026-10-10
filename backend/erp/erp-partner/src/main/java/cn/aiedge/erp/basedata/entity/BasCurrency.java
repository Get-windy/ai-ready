package cn.aiedge.erp.basedata.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 币种档案（{@code bas_currency}）。
 *
 * <p>全局参考数据：编码用 ISO 4217 三字母码（如 CNY / USD / EUR），
 * 供汇率档案 {@link BasExchangeRate} 的 {@code from_code} / {@code to_code} 引用。
 *
 * <p>租户口径：与同模块既有主数据（如 {@code biz_supplier_grade}）一致 —— 表带
 * {@code tenant_id} 列且**不**登记进 {@code MyBatisPlusConfig.isTenantIgnoredTable}，
 * 由租户拦截器按会话租户自动过滤。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("bas_currency")
public class BasCurrency {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** ISO 4217 币种编码（如 CNY） */
    private String code;

    /** 币种名称（如 人民币） */
    private String name;

    /** 货币符号（如 ¥） */
    private String symbol;

    /** 小数位数（金额精度，默认 2） */
    private Integer decimalPlaces;

    private Integer sortOrder;

    /** 状态：1 = 启用，0 = 停用 */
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
