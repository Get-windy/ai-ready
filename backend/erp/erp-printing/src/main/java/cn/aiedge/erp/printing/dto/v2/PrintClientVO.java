package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class PrintClientVO {

    private Long clientId;
    private Long tenantId;
    private String clientName;
    private String clientCode;
    private String authKey;
    private String status;
    private LocalDateTime lastHeartbeat;
    private String clientIp;
    private String clientVersion;
    private String defaultPrinter;

    /** 客户端上报的打印机列表（心跳时刷新）；远程打印选择目标打印机用 */
    private List<PrintClientPrinterVO> printers;

    private String machineId;
    private LocalDateTime createdAt;
}
