package cn.aiedge.erp.printing.dto.v2;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
public class PrinterGroupRequest {

    @NotBlank(message = "分组名称不能为空")
    private String groupName;

    /** 可选的业务归属（门店/仓库） */
    private Long storeId;

    private String storeName;

    /** ACTIVE / DISABLED，默认 ACTIVE */
    private String status;

    private String remark;

    @Valid
    private List<Item> items;

    @Data
    public static class Item {

        @NotNull(message = "客户端不能为空")
        private Long clientId;

        private String printerName;

        private Integer sortOrder;
    }
}
