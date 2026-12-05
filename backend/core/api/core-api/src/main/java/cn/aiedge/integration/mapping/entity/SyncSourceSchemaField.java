package cn.aiedge.integration.mapping.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 外部系统字段目录（sync_source_schema_field）。
 *
 * <p>来源：引擎跑通一次取数后把源侧字段清单回填（{@code /schema-fields/refresh}），
 * 供映射页的字段选择器与「源字段漂移」对比使用。没有登记也能手工填映射 ——
 * 它只是**辅助目录**，不是映射的前置条件。</p>
 *
 * <p>⚠️ 本表在 {@code IGNORE_TENANT_TABLES} 里（{@code tenant_id} 是数据归属列，0 = 平台目录），
 * 查询必须显式 {@code tenant_id IN (本租户, 0)}。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_source_schema_field")
public class SyncSourceSchemaField {

    @TableId(type = IdType.ASSIGN_ID)
    @TableField("id")
    private Long id;

    private Long tenantId;

    private String sourceType;

    /** 单据类型（601/604/…，与映射行的 bill_type 同一口径） */
    private String billType;

    private String fieldName;

    private String fieldLabel;

    /** string / number / date / bool / object / array */
    private String dataType;

    private Boolean required;

    /** 样例值（截断存储，仅用于预览与人工核对） */
    private String sampleValue;

    private String sourceVersion;

    private LocalDateTime discoveredAt;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
