package cn.aiedge.erp.printing.entity.v2;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 打印机组：多台「客户端 + 打印机」的逻辑目标。
 */
@Data
@TableName("sys_print_printer_group")
public class SysPrintPrinterGroup {

    @TableId(type = IdType.AUTO)
    private Long groupId;

    private Long tenantId;

    private String groupName;

    /** 可选的业务归属（门店/仓库） */
    private Long storeId;

    private String storeName;

    /** ACTIVE / DISABLED */
    private String status;

    private String remark;

    private Long createdBy;

    private Long updatedBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;
}
