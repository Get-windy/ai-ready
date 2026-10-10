package cn.aiedge.erp.basedata.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 原因码档案（{@code bas_reason_code}）。
 *
 * <p>供调整 / 盘盈亏 / 退货 / 差异等业务场景选择统一原因，避免各单据自由文本乱填。
 * {@code needRemark} = 1 表示选择该原因码时必须补充说明。
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName("bas_reason_code")
public class BasReasonCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 原因码编码 */
    private String code;

    /** 原因码名称 */
    private String name;

    /** 分类：ADJUST 调整 / TAKEOVER 盘盈亏 / RETURN 退货 / VARIANCE 差异 */
    private String category;

    /** 是否必填说明：1 = 是，0 = 否 */
    private Integer needRemark;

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
