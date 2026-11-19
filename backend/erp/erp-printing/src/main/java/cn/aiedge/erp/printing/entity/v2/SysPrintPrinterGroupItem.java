package cn.aiedge.erp.printing.entity.v2;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 打印机组内的一个打印目标（客户端 + 打印机）。
 */
@Data
@TableName("sys_print_printer_group_item")
public class SysPrintPrinterGroupItem {

    @TableId(type = IdType.AUTO)
    private Long itemId;

    private Long groupId;

    private Long clientId;

    private String printerName;

    private Integer sortOrder;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableLogic
    private Integer deleted;
}
