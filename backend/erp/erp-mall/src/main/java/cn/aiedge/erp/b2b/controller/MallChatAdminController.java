package cn.aiedge.erp.b2b.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.b2b.dto.MallChatDtos;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.service.MallChatService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 客服工作台（管理端）：查看客户会话、人工回复、配置 AI 应答节奏。
 *
 * <p>人工与 AI 的回复落同一条消息流；人工一旦回复，AI 尚未完成的委托会被关闭。</p>
 */
@RestController
@RequestMapping("/api/erp/mall/chat")
@Tag(name = "商城-客服工作台", description = "客户会话列表、对话、人工回复与 AI 应答规则")
@RequiredArgsConstructor
public class MallChatAdminController {

    private final MallChatService chatService;

    @SaCheckPermission("mall:chat:list")
    @Operation(summary = "会话列表", description = "按最后消息时间倒序；unreadOnly 只看有未读的")
    @GetMapping("/conversations")
    public Result<PageResult<MallChatDtos.ConversationVO>> conversations(
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return Result.ok(chatService.staffConversations(pageNum, pageSize, keyword, unreadOnly));
    }

    @SaCheckPermission("mall:chat:list")
    @Operation(summary = "客服未读总数", description = "工作台角标")
    @GetMapping("/unread-count")
    public Result<Map<String, Object>> unreadCount() {
        return Result.ok(Map.of("unreadCount", chatService.staffUnreadTotal()));
    }

    @SaCheckPermission("mall:chat:list")
    @Operation(summary = "会话消息", description = "倒序分页；beforeId 用于向上翻页")
    @GetMapping("/conversations/{id}/messages")
    public Result<PageResult<MallChatDtos.MessageVO>> messages(
            @Parameter(description = "会话 ID") @PathVariable Long id,
            @RequestParam(required = false) Long beforeId,
            @RequestParam(defaultValue = "30") int pageSize) {
        return Result.ok(chatService.staffMessages(id, beforeId, pageSize));
    }

    @SaCheckPermission("mall:chat:reply")
    @Operation(summary = "人工回复", description = "落同一条消息流，并关闭该会话中 AI 尚未完成的委托")
    @PostMapping("/conversations/{id}/messages")
    public Result<MallChatDtos.MessageVO> reply(@PathVariable Long id,
                                                @RequestBody MallChatDtos.SendRequest request) {
        return Result.ok(chatService.staffSend(id, request));
    }

    @SaCheckPermission("mall:chat:reply")
    @Operation(summary = "标记已读", description = "把买家发来的消息标记为已读")
    @PutMapping("/conversations/{id}/read")
    public Result<Void> markRead(@PathVariable Long id) {
        chatService.staffMarkRead(id);
        return Result.ok();
    }

    @SaCheckPermission("mall:chat:rule")
    @Operation(summary = "读取 AI 应答规则")
    @GetMapping("/rule")
    public Result<MallChatDtos.RuleRequest> rule() {
        return Result.ok(chatService.staffRule());
    }

    @SaCheckPermission("mall:chat:rule")
    @Operation(summary = "保存 AI 应答规则", description = "上班/下班延迟、人工等待、下班提示语")
    @PutMapping("/rule")
    public Result<Void> saveRule(@RequestBody MallChatDtos.RuleRequest request) {
        chatService.saveRule(request);
        return Result.ok();
    }
}
