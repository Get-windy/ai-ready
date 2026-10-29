package cn.aiedge.integration.ai;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 登录后的能力发现入口。
 *
 * <p>只对「AI 操作员」账号开放；返回内容按当前账号权限过滤，路径全部是相对路径。</p>
 */
@RestController
@RequestMapping("/api/integration/v1")
@RequiredArgsConstructor
public class AiManifestController {

    private final AiManifestService manifestService;

    /** 机器可读能力清单：能力、方法、相对路径、权限、参数/请求体提示。 */
    @GetMapping("/ai-manifest")
    public IntegrationApiResponse manifest() {
        return IntegrationApiResponse.ok(manifestService.manifest(), AiRequestContext.requestId());
    }

    /** 人类/AI 都可读的 Markdown 调用指南。 */
    @GetMapping("/ai-guide")
    public IntegrationApiResponse guide() {
        return IntegrationApiResponse.ok(manifestService.guide(), AiRequestContext.requestId());
    }
}
