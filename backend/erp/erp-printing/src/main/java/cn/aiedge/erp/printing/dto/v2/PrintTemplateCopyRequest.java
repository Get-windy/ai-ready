package cn.aiedge.erp.printing.dto.v2;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 复制模板：只允许指定新名称，来源由路径参数决定。 */
@Data
public class PrintTemplateCopyRequest {

    @NotBlank(message = "新模板名称不能为空")
    @Size(max = 200)
    private String newName;
}
