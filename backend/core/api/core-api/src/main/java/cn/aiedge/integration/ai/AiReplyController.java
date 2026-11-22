package cn.aiedge.integration.ai;

import cn.dev33.satoken.annotation.SaCheckPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 链路 C：回信投递。we-x 产出内容，AI-Ready 通过商城通道发给对应买家。
 *
 * <p>发送权在 AI-Ready：是否放行自动发送由本方策略决定，调用方传不传"自动"都不能绕过。</p>
 */
@RestController
@RequestMapping("/api/integration/v1")
@RequiredArgsConstructor
public class AiReplyController {

    private final AiReplyService replyService;

    /** 提交一条回信；wex_reply_id 幂等，重复提交返回首次结果，不重复发给客户。 */
    @SaCheckPermission("integration:reply:send")
    @PostMapping("/replies")
    public IntegrationApiResponse send(@RequestBody AiHandoffDtos.ReplyRequest request) {
        Map<String, Object> data = replyService.send(request);
        return IntegrationApiResponse.ok(data, AiRequestContext.requestId());
    }
}
