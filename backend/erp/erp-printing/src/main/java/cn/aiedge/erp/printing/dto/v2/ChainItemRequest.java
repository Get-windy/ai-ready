package cn.aiedge.erp.printing.dto.v2;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class ChainItemRequest {

    @Min(1) @Max(10)
    @NotNull
    private Integer stepOrder;

    @NotNull
    private Long templateId;

    /** 单机目标；与 groupId 二选一（都为空时保存会报错） */
    private Long clientId;

    private String printerName;

    /** 打印机组：非空时一次展开为组内每台打印机各一个任务 */
    private Long groupId;

    /**
     * 截图模式: DISABLED / MANUAL_CONFIRM / AUTO_CONFIRM，默认 DISABLED
     */
    private String screenshotMode;

    private Integer screenshotConfirmTimeout;

    /**
     * 截图自定义配置：可自定义截图内容、布局、水印等
     */
    private String screenshotConfigJson;
}
