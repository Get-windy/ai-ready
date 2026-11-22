package cn.aiedge.erp.printing.dto.v2;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** 设计器预览：当前单据真实数据 + 设计器里的模板正文（可以是未保存草稿）。 */
@Data
public class DocumentPreviewRequest {

    @NotBlank(message = "templateJson 不能为空")
    private String templateJson;
}
