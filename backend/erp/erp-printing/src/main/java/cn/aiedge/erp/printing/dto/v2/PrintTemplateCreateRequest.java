package cn.aiedge.erp.printing.dto.v2;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class PrintTemplateCreateRequest {

    @NotBlank(message = "pageCode 不能为空")
    private String pageCode;

    /**
     * 场景：DOC/BOX/LOGISTICS/BARCODE/COMBO_BARCODE/BATCH_BARCODE/LOCATION_BARCODE。
     * 缺省 DOC，兼容历史调用方。
     */
    private String scene;

    /**
     * 渲染模式：PAGE/LABEL。缺省按 scene 推断（DOC → PAGE，标签场景 → LABEL）。
     */
    private String templateMode;

    @NotBlank(message = "模板名称不能为空")
    @Size(max = 200)
    private String templateName;

    private String templateJson;

    private String paperSize;

    private BigDecimal paperWidth;

    private BigDecimal paperHeight;

    private BigDecimal marginTop;

    private BigDecimal marginBottom;

    private BigDecimal marginLeft;

    private BigDecimal marginRight;

    private Boolean isDefault;
}
