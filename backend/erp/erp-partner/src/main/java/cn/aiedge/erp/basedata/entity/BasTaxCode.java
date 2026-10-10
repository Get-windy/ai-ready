package cn.aiedge.erp.basedata.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 税码档案（{@code bas_tax_code}）。
 *
 * <p>税率 {@code rate} 为百分数（0~100，如 13 表示 13%）；
 * 税种 {@code taxType}：VAT 增值税 / CONSUMPTION 消费税；
 * 方向 {@code direction}：INPUT 进项 / OUTPUT 销项。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("bas_tax_code")
public class BasTaxCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 税码编码 */
    private String code;

    /** 税码名称 */
    private String name;

    /** 税率（百分数 0~100） */
    private BigDecimal rate;

    /** 税种：VAT 增值税 / CONSUMPTION 消费税 */
    private String taxType;

    /** 方向：INPUT 进项 / OUTPUT 销项 */
    private String direction;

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
