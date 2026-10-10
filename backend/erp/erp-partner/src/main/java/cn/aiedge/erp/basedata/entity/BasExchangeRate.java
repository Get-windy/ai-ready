package cn.aiedge.erp.basedata.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 汇率档案（{@code bas_exchange_rate}）。
 *
 * <p>按「源币种 × 目标币种 × 汇率类型 × 生效日期」唯一：同一组合下可保留多期汇率，
 * 取数时按 {@code effective_date <= 指定日期} 取最近一条（见 Service#getLatestRate）。
 *
 * <p>无单一 {@code code} 列，故唯一索引落在自然键上（{@code tenant_id, from_code, to_code, rate_type, effective_date}）。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("bas_exchange_rate")
public class BasExchangeRate {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 源币种编码（引用 bas_currency.code，如 CNY） */
    private String fromCode;

    /** 目标币种编码（引用 bas_currency.code，如 USD） */
    private String toCode;

    /** 汇率类型：SPOT 即期 / BUY 买入 / SELL 卖出 */
    private String rateType;

    /** 生效日期 */
    private LocalDate effectiveDate;

    /** 汇率值（1 单位源币种 = rate 单位目标币种） */
    private BigDecimal rate;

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
