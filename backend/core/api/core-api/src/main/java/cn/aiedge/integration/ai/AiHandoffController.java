package cn.aiedge.integration.ai;

import cn.aiedge.integration.ai.model.AiHandoff;
import cn.dev33.satoken.annotation.SaCheckPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 委托队列（契约链路 B2）。we-x 主动拉取，不需要它开公网入口。
 *
 * <p>身份 = AI 操作员账号的 Sa-Token 会话；租户由会话决定，不接受 tenant_id 入参。</p>
 */
@RestController
@RequestMapping("/api/integration/v1/handoffs")
@RequiredArgsConstructor
public class AiHandoffController {

    private final AiHandoffService handoffService;

    /** 长轮询拉取可领取的委托；空队列返回空数组。 */
    @SaCheckPermission("integration:handoff:list")
    @GetMapping("/pending")
    public IntegrationApiResponse pending(
            @RequestParam(defaultValue = "0") int wait,
            @RequestParam(defaultValue = "20") int limit) {
        List<AiHandoff> rows = handoffService.pending(wait, limit);
        List<Object> data = rows.stream().map(handoffService::toView).map(v -> (Object) v).toList();
        return IntegrationApiResponse.ok(data, AiRequestContext.requestId());
    }

    /** 领取（拿租约）；租约到期后委托重新可见。 */
    @SaCheckPermission("integration:handoff:ack")
    @PostMapping("/{id}/ack")
    public IntegrationApiResponse ack(@PathVariable Long id,
                                      @RequestBody(required = false) AiHandoffDtos.AckRequest request) {
        AiHandoff handoff = handoffService.ack(id,
                request == null ? null : request.leaseSeconds());
        return IntegrationApiResponse.ok(handoffService.toView(handoff), AiRequestContext.requestId());
    }

    /** 回执：REPLIED（已回复）或 CLOSED（已关闭）。回信成功后自动置为 REPLIED。 */
    @SaCheckPermission("integration:handoff:ack")
    @PostMapping("/{id}/result")
    public IntegrationApiResponse result(@PathVariable Long id,
                                         @RequestBody AiHandoffDtos.ResultRequest request) {
        AiHandoff handoff = handoffService.result(id,
                request == null ? null : request.status(),
                request == null ? null : request.note());
        return IntegrationApiResponse.ok(handoffService.toView(handoff), AiRequestContext.requestId());
    }
}
