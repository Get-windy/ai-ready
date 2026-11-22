package cn.aiedge.assistant.controller;

import cn.aiedge.assistant.model.AssistantRequest;
import cn.aiedge.assistant.model.AssistantResponse;
import cn.aiedge.assistant.entity.Conversation;
import cn.aiedge.assistant.service.AssistantService;
import cn.aiedge.base.utils.SecurityUtils;
import cn.dev33.satoken.annotation.SaCheckLogin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 智能助手控制器
 * 提供智能助手相关的 REST API 接口
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@RestController
@RequestMapping("/api/assistant")
@SaCheckLogin
public class AssistantController {

    @Autowired
    private AssistantService assistantService;

    @SaCheckPermission("system:assistant:execute")
    @PostMapping("/chat")
    public AssistantResponse chat(@RequestBody AssistantRequest request) {
        // 身份一律以登录会话为准，请求体里的 userId/tenantId 仅供兼容旧调用方，
        // 不允许客户端借此读写其他用户/租户的会话记录。
        request.setUserId(SecurityUtils.getCurrentUserId());
        request.setTenantId(SecurityUtils.getCurrentTenantId());
        return assistantService.processMessage(request);
    }

    @SaCheckPermission("system:assistant:create")
    @PostMapping("/session/create")
    public String createSession() {
        return assistantService.createNewSession(
                SecurityUtils.getCurrentUserId(), SecurityUtils.getCurrentTenantId());
    }

    @SaCheckPermission("system:assistant:view")
    @GetMapping("/history")
    public List<Conversation> getHistory(@RequestParam String sessionId, 
                                         @RequestParam(defaultValue = "20") Integer limit) {
        return assistantService.getConversationHistory(sessionId, limit);
    }

    @SaCheckPermission("system:assistant:delete")
    @DeleteMapping("/session")
    public boolean clearSession(@RequestParam String sessionId) {
        return assistantService.clearSessionHistory(sessionId);
    }

    @SaCheckPermission("system:assistant:execute")
    @PostMapping("/action")
    public Object executeAction(@RequestParam String sessionId,
                               @RequestParam String action,
                               @RequestBody Map<String, Object> parameters) {
        return assistantService.executeAction(sessionId, action, parameters);
    }

    @SaCheckPermission("system:assistant:view")
    @GetMapping("/functions")
    public List<String> getFunctions() {
        return assistantService.getAvailableFunctions(SecurityUtils.getCurrentTenantId());
    }
}
