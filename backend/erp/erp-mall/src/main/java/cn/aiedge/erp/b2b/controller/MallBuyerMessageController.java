package cn.aiedge.erp.b2b.controller;

import cn.aiedge.erp.b2b.dto.ApiResponse;
import cn.aiedge.erp.b2b.dto.MallMessageVO;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.service.MallBuyerMessageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 商城买家消息（C 端「消息」Tab）。
 *
 * <p>身份不来自请求参数：买家 = 当前登录会话的 {@code shop_user.id}，租户 = 会话租户，
 * 由 {@link MallBuyerMessageService} 内部解析。因此本组端点**未**加入 Sa-Token 匿名白名单，
 * 未登录一律 401。</p>
 */
@RestController
@RequestMapping("/api/v1/mall/messages")
@Tag(name = "商城-买家消息", description = "买家消息列表、未读数、单条已读、全部已读")
@RequiredArgsConstructor
public class MallBuyerMessageController {

    private final MallBuyerMessageService mallBuyerMessageService;

    @Operation(summary = "消息列表", description = "分页获取当前买家的消息（按时间倒序），unreadOnly=true 时只返回未读")
    @GetMapping
    public ApiResponse<PageResult<MallMessageVO>> list(
            @Parameter(description = "页码，从 1 开始") @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页条数，最大 100") @RequestParam(defaultValue = "20") int pageSize,
            @Parameter(description = "是否只看未读") @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return ApiResponse.success(mallBuyerMessageService.listMessages(pageNum, pageSize, unreadOnly));
    }

    @Operation(summary = "未读消息数", description = "当前买家未读消息数；底部 Tab 角标数据源")
    @GetMapping("/unread-count")
    public ApiResponse<Map<String, Long>> unreadCount() {
        Map<String, Long> data = new LinkedHashMap<>();
        data.put("unreadCount", mallBuyerMessageService.unreadCount());
        return ApiResponse.success(data);
    }

    @Operation(summary = "单条已读", description = "把当前买家的一条消息标记为已读；非本人消息返回 404")
    @PutMapping("/{id}/read")
    public ApiResponse<Void> markRead(@Parameter(description = "消息 ID") @PathVariable Long id) {
        mallBuyerMessageService.markRead(id);
        return ApiResponse.success("已读", null);
    }

    @Operation(summary = "全部已读", description = "把当前买家的全部未读消息标记为已读，返回本次更新条数")
    @PutMapping("/read-all")
    public ApiResponse<Map<String, Integer>> markAllRead() {
        int updated = mallBuyerMessageService.markAllRead();
        Map<String, Integer> data = new LinkedHashMap<>();
        data.put("updated", updated);
        return ApiResponse.success("全部已读", data);
    }
}
