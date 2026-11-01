package cn.aiedge.base.audit;

import cn.aiedge.base.entity.SysOperLog;
import cn.aiedge.base.security.EmployeeIdentityResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.base.service.SysOperLogService;
import cn.hutool.json.JSONUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 字段级变更留痕记录器。
 *
 * <p><b>复用的既有基建</b>：写入 {@code sys_oper_log.diff_data}。该列在 V3.8.0 就已存在
 * （注释：「变更对比数据（JSON格式，记录修改前后的内容差异）」），
 * 前端 {@code SysOperLogVO.diffData} 与日志查询接口也早已透出，只是**一直没有写入方**。
 * 因此这里不新造表 / 不加迁移，直接把差异写进这张既有审计表。</p>
 *
 * <p><b>为什么放在 core-base</b>：业务模块（erp-sales / erp-stock 等）依赖 core-base、
 * 不直接依赖 core-api（{@code sys_audit_log} 在 core-api）。放在 core-base 才能被业务侧复用。</p>
 *
 * <p><b>失败方向</b>：留痕失败绝不能影响业务写操作，所有异常在此吞掉并记 WARN。</p>
 *
 * @author AI-Ready Team
 * @since 2026-10-02
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FieldChangeAuditRecorder {

    private final SysOperLogService operLogService;
    private final SecurityContext securityContext;

    /** 可选：操作员绑定的员工（HR 模块提供），用于「以员工名义留痕」 */
    @Autowired(required = false)
    private EmployeeIdentityResolver employeeIdentityResolver;

    /**
     * 记录一次字段级变更。
     *
     * @param module     模块名（如「销售订单」）
     * @param action     动作（如「修改」「提交审批」）
     * @param method     来源方法（便于排查写入点，如 {@code SaleOrderServiceImpl.updateOrder}）
     * @param targetType 对象类型（如 {@code erp_sale_order}）
     * @param targetId   对象ID
     * @param diffJson   差异 JSON（含 before/after）；为 null / 空表示无变化，直接跳过
     */
    public void recordFieldChange(String module, String action, String method,
                                  String targetType, String targetId, String diffJson) {
        if (diffJson == null || diffJson.isEmpty()) {
            return;
        }
        try {
            SysOperLog log = new SysOperLog();
            log.setModule(module);
            log.setAction(action);
            log.setMethod(method);
            log.setStatus(0); // 0=成功
            log.setOperTime(LocalDateTime.now());
            log.setDiffData(diffJson);
            // sys_oper_log 没有 targetType/targetId 列，把对象标识写进 requestParams，
            // 使这条凭证能按业务对象检索（前端日志详情已展示 requestParams）。
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("targetType", targetType);
            target.put("targetId", targetId);
            log.setRequestParams(JSONUtil.toJsonStr(target));
            // 会话信息可能不存在（如工作流回调线程），逐个兜住，不能因为取不到用户就不留痕
            try {
                log.setTenantId(securityContext.getCurrentTenantId());
                log.setUserId(securityContext.getCurrentUserId());
                String username = securityContext.getCurrentUsername();
                if (employeeIdentityResolver != null && log.getUserId() != null) {
                    try {
                        String employeeName = employeeIdentityResolver.getEmployeeNameByUserId(log.getUserId());
                        if (employeeName != null && !employeeName.isBlank()) {
                            username = employeeName;
                        }
                    } catch (Exception ignored) {
                        // 解析失败不影响留痕本身，按登录账号记录
                    }
                }
                log.setUsername(username);
            } catch (Exception ignored) {
                // 无会话上下文：仍保留变更凭证（无操作者信息），审计的可用性优于完整性
            }
            operLogService.recordLogAsync(log);
        } catch (Exception e) {
            log.warn("记录字段级变更留痕失败: module={}, action={}, target={}:{}", module, action, targetType, targetId, e);
        }
    }
}
