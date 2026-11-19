package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class PrinterGroupVO {

    private Long groupId;
    private Long tenantId;
    private String groupName;
    private Long storeId;
    private String storeName;
    private String status;
    private String remark;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private List<Item> items;

    @Data
    public static class Item {
        private Long itemId;
        private Long clientId;
        private String clientName;
        private String printerName;
        private Integer sortOrder;
    }
}
