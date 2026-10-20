package cn.aiedge.erp.printing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.printing.dto.v2.DocumentPrintResult;
import cn.aiedge.erp.printing.dto.v2.PrintAuditQuery;
import cn.aiedge.erp.printing.entity.v2.SysPrintAuditLog;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.mapper.SysPrintAuditLogMapper;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
import cn.aiedge.erp.printing.service.PrintAuditService;
import cn.aiedge.erp.printing.support.PrintTemplateScene;
import cn.aiedge.erp.printing.support.PrintTenantSupport;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 打印审计实现。
 *
 * <p>审计写入是**尽力而为**：日志表异常不能阻断业务打印，因此 insert 统一吞异常并记 error 日志；
 * 次数校验失败则仍然抛出 400 —— 这是业务规则，不是日志问题。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PrintAuditServiceImpl implements PrintAuditService {

    private static final String SUCCESS = "SUCCESS";
    private static final String FAIL = "FAIL";
    private static final String DEFAULT_PRINT_MODE = "LOCAL";
    private static final int MAX_ERROR_LENGTH = 1000;

    private final SysPrintAuditLogMapper auditLogMapper;
    private final SysPrintTemplateMapper templateMapper;
    private final ObjectMapper objectMapper;

    @Override
    public Page<SysPrintAuditLog> page(PrintAuditQuery query) {
        PrintAuditQuery condition = query == null ? new PrintAuditQuery() : query;
        int pageNo = condition.getPageNum() == null || condition.getPageNum() < 1 ? 1 : condition.getPageNum();
        int pageSize = condition.getPageSize() == null || condition.getPageSize() < 1 ? 20 : condition.getPageSize();
        // 与全局分页上限保持一致，避免前端传超大 size 拖垮数据库
        pageSize = Math.min(pageSize, 500);

        LambdaQueryWrapper<SysPrintAuditLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintAuditLog::getTenantId, PrintTenantSupport.currentTenantId());
        if (StringUtils.hasText(condition.getPageCode())) {
            wrapper.eq(SysPrintAuditLog::getPageCode, condition.getPageCode().trim());
        }
        if (StringUtils.hasText(condition.getDocumentType())) {
            wrapper.eq(SysPrintAuditLog::getDocumentType, condition.getDocumentType().trim());
        }
        if (condition.getDocumentId() != null) {
            wrapper.eq(SysPrintAuditLog::getDocumentId, condition.getDocumentId());
        }
        if (StringUtils.hasText(condition.getDocumentNo())) {
            wrapper.like(SysPrintAuditLog::getDocumentNo, condition.getDocumentNo().trim());
        }
        if (condition.getTemplateId() != null) {
            wrapper.eq(SysPrintAuditLog::getTemplateId, condition.getTemplateId());
        }
        if (StringUtils.hasText(condition.getResult())) {
            wrapper.eq(SysPrintAuditLog::getResult, condition.getResult().trim().toUpperCase(Locale.ROOT));
        }
        if (StringUtils.hasText(condition.getPrintMode())) {
            wrapper.eq(SysPrintAuditLog::getPrintMode,
                    normalizePrintMode(condition.getPrintMode()));
        }
        if (condition.getStartTime() != null) {
            wrapper.ge(SysPrintAuditLog::getCreatedAt, condition.getStartTime());
        }
        if (condition.getEndTime() != null) {
            wrapper.le(SysPrintAuditLog::getCreatedAt, condition.getEndTime());
        }
        wrapper.orderByDesc(SysPrintAuditLog::getCreatedAt);
        return auditLogMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
    }

    @Override
    public void checkLimitAndRecordSuccess(String pageCode, Long documentId, DocumentPrintResult result,
                                           Integer copies, String printMode) {
        if (result == null) {
            return;
        }
        SysPrintTemplate template = result.getTemplateId() == null
                ? null : templateMapper.selectById(result.getTemplateId());
        Integer maxPrintCount = template == null ? null : readMaxPrintCount(template.getTemplateJson());
        int requestCopies = copies == null || copies < 1 ? 1 : copies;
        if (maxPrintCount != null && result.getTemplateId() != null) {
            long used = countSuccessCopies(pageCode, documentId, result.getTemplateId());
            if (used + requestCopies > maxPrintCount) {
                throw BusinessException.badRequest("该单据打印次数已达上限（最多 " + maxPrintCount
                        + " 次，已打印 " + used + " 次，本次 " + requestCopies + " 份）。"
                        + "如需继续打印，请联系管理员调整模板的 maxPrintCount 配置。");
            }
        }
        insert(buildLog(pageCode, documentId,
                result.getTemplateId(), result.getTemplateName(), result.getDocumentNo(),
                template == null ? null : template.getScene(),
                copies, printMode, SUCCESS, null));
    }

    @Override
    public void recordFailure(String pageCode, Long documentId, Long templateId, String templateName,
                              String documentNo, String errorMessage, Integer copies, String printMode) {
        // 审计失败绝不能覆盖真正的业务异常（否则用户看到的是审计错误而不是打印失败原因）
        try {
            String scene = null;
            if (templateId != null) {
                SysPrintTemplate template = templateMapper.selectById(templateId);
                if (template != null) {
                    scene = template.getScene();
                    if (!StringUtils.hasText(templateName)) {
                        templateName = template.getTemplateName();
                    }
                }
            }
            insert(buildLog(pageCode, documentId, templateId, templateName, documentNo, scene,
                    copies, printMode, FAIL, errorMessage));
        } catch (Exception e) {
            log.warn("打印失败审计记录异常: {}", e.getMessage());
        }
    }

    /**
     * 已打印份数：按 SUCCESS 记录的 copies 求和（一次打印 3 份就是 3 次）。
     */
    private long countSuccessCopies(String pageCode, Long documentId, Long templateId) {
        LambdaQueryWrapper<SysPrintAuditLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.select(SysPrintAuditLog::getCopies)
                .eq(SysPrintAuditLog::getTenantId, PrintTenantSupport.currentTenantId())
                .eq(SysPrintAuditLog::getPageCode, pageCode)
                .eq(SysPrintAuditLog::getDocumentId, documentId)
                .eq(SysPrintAuditLog::getTemplateId, templateId)
                .eq(SysPrintAuditLog::getResult, SUCCESS);
        long used = 0;
        for (SysPrintAuditLog row : auditLogMapper.selectList(wrapper)) {
            used += row.getCopies() == null || row.getCopies() < 1 ? 1 : row.getCopies();
        }
        return used;
    }

    /**
     * 读取模板 JSON 中的 maxPrintCount。
     *
     * <p>根节点优先；同时兼容设计器把打印设置放在 settings/printSettings/options 下的写法。
     * 未配置、非数字、≤0 一律视为「不限制」。</p>
     */
    private Integer readMaxPrintCount(String templateJson) {
        if (!StringUtils.hasText(templateJson)) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(templateJson);
            if (root == null || !root.isObject()) {
                return null;
            }
            JsonNode node = root.get("maxPrintCount");
            if (node == null || node.isNull()) {
                for (String container : new String[]{"settings", "printSettings", "options"}) {
                    JsonNode child = root.get(container);
                    if (child != null && child.isObject()) {
                        node = child.get("maxPrintCount");
                        if (node != null && !node.isNull()) {
                            break;
                        }
                    }
                }
            }
            if (node == null || node.isNull()) {
                return null;
            }
            Integer value = null;
            if (node.isNumber()) {
                value = node.asInt();
            } else if (node.isTextual()) {
                value = Integer.valueOf(node.asText().trim());
            }
            return value != null && value > 0 ? value : null;
        } catch (Exception e) {
            log.warn("解析模板 maxPrintCount 失败，按不限制处理: {}", e.getMessage());
            return null;
        }
    }

    private SysPrintAuditLog buildLog(String pageCode, Long documentId, Long templateId,
                                      String templateName, String documentNo, String scene,
                                      Integer copies, String printMode, String result, String errorMessage) {
        SysPrintAuditLog entity = new SysPrintAuditLog();
        entity.setTenantId(PrintTenantSupport.currentTenantId());
        entity.setUserId(PrintTenantSupport.currentUserId());
        entity.setPageCode(pageCode);
        // document_type 当前取业务页面编码，便于按业务域聚合
        entity.setDocumentType(pageCode);
        entity.setDocumentId(documentId);
        entity.setDocumentNo(documentNo);
        entity.setTemplateId(templateId);
        entity.setTemplateName(templateName);
        entity.setScene(scene == null ? null : PrintTemplateScene.normalizeScene(scene));
        entity.setCopies(copies == null || copies < 1 ? 1 : copies);
        entity.setPrintMode(normalizePrintMode(printMode));
        entity.setResult(result);
        entity.setErrorMessage(truncate(errorMessage));
        entity.setCreatedAt(LocalDateTime.now());
        return entity;
    }

    private void insert(SysPrintAuditLog entity) {
        try {
            auditLogMapper.insert(entity);
        } catch (Exception e) {
            // 审计不能反向阻断打印：写失败只记日志
            log.error("打印审计写入失败, pageCode={}, documentId={}, result={}",
                    entity.getPageCode(), entity.getDocumentId(), entity.getResult(), e);
        }
    }

    private String normalizePrintMode(String printMode) {
        return "REMOTE".equalsIgnoreCase(printMode) ? "REMOTE" : DEFAULT_PRINT_MODE;
    }

    private String truncate(String message) {
        if (!StringUtils.hasText(message)) {
            return null;
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
