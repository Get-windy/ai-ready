package cn.aiedge.erp.printing.service;

import cn.aiedge.erp.printing.dto.v2.DocumentPrintResult;
import cn.aiedge.erp.printing.dto.v2.PrintAuditQuery;
import cn.aiedge.erp.printing.entity.v2.SysPrintAuditLog;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

/**
 * 打印审计与次数限制。
 */
public interface PrintAuditService {

    /** 分页查询审计日志 */
    Page<SysPrintAuditLog> page(PrintAuditQuery query);

    /**
     * 打印次数校验 + 成功审计。
     *
     * <p>模板 JSON 根节点（或 settings/printSettings/options 下）配置了 {@code maxPrintCount} 时，
     * 按「同租户 + 同页面 + 同单据 + 同模板」的 SUCCESS 记录数校验；未配置或 ≤0 不限制。</p>
     *
     * @throws cn.aiedge.common.exception.BusinessException 超限时抛出 400，消息可直接展示给用户
     */
    void checkLimitAndRecordSuccess(String pageCode, Long documentId, DocumentPrintResult result,
                                    Integer copies, String printMode);

    /** 记录一次失败打印（渲染失败或次数超限） */
    void recordFailure(String pageCode, Long documentId, Long templateId, String templateName,
                       String documentNo, String errorMessage, Integer copies, String printMode);
}
