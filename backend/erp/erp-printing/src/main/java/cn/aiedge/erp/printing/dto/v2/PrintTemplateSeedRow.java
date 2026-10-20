package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;

/**
 * 种子状态统计用的轻量行（只取 page_code + template_name）。
 *
 * <p>用可变类而不是 record：MyBatis 默认按 setter 映射普通结果集。</p>
 */
@Data
public class PrintTemplateSeedRow {

    private String pageCode;

    private String templateName;
}
