package cn.aiedge.erp.printing.entity.v2;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 打印审计日志。
 *
 * <p>一次打印请求一条记录：渲染成功写 SUCCESS，渲染/次数校验失败写 FAIL。
 * 只有 SUCCESS 会计入模板的 maxPrintCount 次数限制。</p>
 */
@Data
@TableName("sys_print_audit_log")
public class SysPrintAuditLog {

    @TableId(value = "audit_id", type = IdType.AUTO)
    private Long auditId;

    private Long tenantId;

    private Long userId;

    private String pageCode;

    /** 单据类型：当前取业务页面编码 */
    private String documentType;

    private Long documentId;

    private String documentNo;

    private Long templateId;

    private String templateName;

    private String scene;

    private Integer copies;

    /** LOCAL / REMOTE */
    private String printMode;

    /** SUCCESS / FAIL */
    private String result;

    private String errorMessage;

    private LocalDateTime createdAt;
}
