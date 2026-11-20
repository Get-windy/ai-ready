package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;

/**
 * 种子状态统计用的轻量行（只取 page_code + scene + template_name）。
 *
 * <p>用可变类而不是 record：MyBatis 默认按 setter 映射普通结果集。</p>
 */
@Data
public class PrintTemplateSeedRow {

    private String pageCode;

    /** DOC / BOX / LOGISTICS / … 状态按 pageCode + scene 分组统计 */
    private String scene;

    private String templateName;
}
