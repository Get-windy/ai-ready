package cn.aiedge.erp.b2b.controller;

import cn.aiedge.erp.b2b.dto.ApiResponse;
import cn.aiedge.erp.b2b.dto.MallChatDtos;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.service.MallChatService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 商城买家侧客户会话（C 端「客服」Tab）。
 *
 * <p>身份 = 当前 {@code shop_user} 登录会话，租户 = 当前店铺；
 * 不接受 buyerId/tenantId 入参，越权由服务端解析兜底。</p>
 */
@RestController
@RequestMapping("/api/v1/mall/chat")
@Tag(name = "商城-客户会话", description = "买家与店铺（人工/AI）同一窗口对话")
@RequiredArgsConstructor
public class MallChatController {

    private final MallChatService chatService;

    @Operation(summary = "当前会话", description = "没有会话时 data 为 null，由首次发送创建")
    @GetMapping("/conversation")
    public ApiResponse<MallChatDtos.ConversationVO> conversation() {
        return ApiResponse.success(chatService.buyerConversation());
    }

    @Operation(summary = "会话未读数", description = "底部客服 Tab 角标")
    @GetMapping("/conversation/unread-count")
    public ApiResponse<Map<String, Long>> unreadCount() {
        return ApiResponse.success(Map.of("unreadCount", chatService.buyerUnread()));
    }

    @Operation(summary = "消息列表", description = "倒序分页；beforeId 用于向上翻页")
    @GetMapping("/conversation/messages")
    public ApiResponse<PageResult<MallChatDtos.MessageVO>> messages(
            @Parameter(description = "取比该 ID 更早的消息") @RequestParam(required = false) Long beforeId,
            @Parameter(description = "每页条数，最大 50") @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.success(chatService.buyerMessages(beforeId, pageSize));
    }

    @Operation(summary = "发送消息", description = "clientMsgId 幂等；发送后按 AI 应答节奏登记委托")
    @PostMapping("/conversation/messages")
    public ApiResponse<MallChatDtos.MessageVO> send(@RequestBody MallChatDtos.SendRequest request) {
        return ApiResponse.success(chatService.buyerSend(request));
    }

    @Operation(summary = "全部已读", description = "把店铺/AI 发来的消息标记为已读")
    @PutMapping("/conversation/read")
    public ApiResponse<Void> markRead() {
        chatService.buyerMarkRead();
        return ApiResponse.success("已读", null);
    }
}
