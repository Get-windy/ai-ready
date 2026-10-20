package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;

/**
 * 客户端上报的一台打印机。
 *
 * <p>name 是操作系统里的打印机名（下发任务时写进 sys_print_task.printer_name），
 * displayName 仅用于界面展示。</p>
 */
@Data
public class PrintClientPrinterVO {

    /** 操作系统打印机名称 */
    private String name;

    /** 展示名称，缺省与 name 相同 */
    private String displayName;

    /** 是否为客户端本地默认打印机 */
    private Boolean isDefault;

    /** ready / printing / error / offline */
    private String status;
}
