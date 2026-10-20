package cn.aiedge.erp.printing.dto.v2;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
public class HeartbeatRequest {

    @NotNull
    private Long clientId;

    @NotBlank
    private String authKey;

    private String clientVersion;

    private String defaultPrinter;

    /** 兼容旧客户端：只上报打印机名称 */
    private List<String> availablePrinters;

    /** 打印机列表（name/displayName/isDefault/status），服务端落库供远程打印选择 */
    private List<PrintClientPrinterVO> printers;
}
