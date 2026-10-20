package cn.aiedge.erp.printing.service;

import cn.aiedge.erp.printing.dto.v2.PrintTemplateImportResult;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 打印模板导入/导出。
 */
public interface PrintTemplateImportExportService {

    /**
     * 导出模板。
     *
     * @param pageCode 可选；为空表示导出本租户全部模板（上限 500 条）
     * @param scene    可选；为空表示不按场景过滤
     * @return 命中 1 条时返回单个对象，否则返回数组
     */
    Object exportTemplates(String pageCode, String scene);

    /**
     * 导入模板。
     *
     * @param payload  单个模板对象或模板数组（JSON）
     * @param strategy skip=重名跳过 / overwrite=覆盖 / rename=改名新建
     */
    PrintTemplateImportResult importTemplates(JsonNode payload, String strategy);
}
