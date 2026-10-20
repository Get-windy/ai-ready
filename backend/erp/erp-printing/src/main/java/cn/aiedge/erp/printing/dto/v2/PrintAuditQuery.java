package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

/**
 * 打印审计日志查询条件（GET /api/v2/print/audit）。
 */
@Data
public class PrintAuditQuery {

    /** 分页入参遵循 AI_DEVELOPER_RULES §10.1：pageNum / pageSize */
    private Integer pageNum = 1;

    private Integer pageSize = 20;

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
