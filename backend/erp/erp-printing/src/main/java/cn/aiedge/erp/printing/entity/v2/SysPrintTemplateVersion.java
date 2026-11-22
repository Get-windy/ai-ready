package cn.aiedge.erp.printing.entity.v2;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 打印模板版本快照。
 *
 * <p>每次模板发布、修改（保存）或手动快照时写入一条，供历史查看与回滚使用。</p>
 */
@Data
@TableName("sys_print_template_version")
public class SysPrintTemplateVersion {

    @TableId(value = "version_id", type = IdType.AUTO)
    private Long versionId;

    private Long templateId;

    private Long tenantId;

    /** 同一模板内递增的快照序号，从 1 开始 */
    private Integer versionNo;

    /** 模板 JSON 原文（与 sys_print_template.template_json 内容一致；PG 列是 jsonb） */
    @TableField(value = "template_json", typeHandler = cn.aiedge.erp.printing.support.JsonbStringTypeHandler.class)
    private String templateJson;

    private String paperSize;

    private BigDecimal paperWidth;

    private BigDecimal paperHeight;

    private BigDecimal marginTop;

    private BigDecimal marginBottom;

    private BigDecimal marginLeft;

    private BigDecimal marginRight;

    private String status;

    private Long createdBy;

    private LocalDateTime createdAt;
}
