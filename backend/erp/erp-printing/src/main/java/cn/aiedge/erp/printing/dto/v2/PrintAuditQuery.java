package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

/**
 * 打印审计日志查询条件（GET /api/v2/print/audit）。
 */
@Data
public class PrintAuditQuery {

    private Integer page = 1;

    private Integer size = 20;

    private String pageCode;

    private String documentType;

    private Long documentId;

    private String documentNo;

    private Long templateId;

    private String result;

    /** LOCAL / REMOTE */
    private String printMode;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime startTime;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime endTime;
}
