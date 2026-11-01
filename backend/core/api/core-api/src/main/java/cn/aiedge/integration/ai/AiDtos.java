package cn.aiedge.integration.ai;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * 外部 AI 集成仅保留登录模型。
 *
 * <p>业务请求/响应直接使用标准 ERP/DMS DTO，不再维护 AI 专用模型。</p>
 */
public final class AiDtos {

    private AiDtos() {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AiLoginRequest(
            String username,
            String password,
            /**
             * 仅兼容旧调用方而保留，**不参与登录判定**：
             * 身份确认后由服务端按账号所属企业自动分流，与普通操作员一致。
             */
            Long tenantId
    ) {
    }
}
