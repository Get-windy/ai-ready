package cn.aiedge.crosstenant.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.crosstenant.dto.ServiceCaseDtos;
import cn.aiedge.crosstenant.service.ServiceCaseService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 客户服务协同案件：把一个客户问题沿供应链聚合成一条线程。
 *
 * <p>客户 F → 经销商 A → 分销 B → 厂家 C。每一跳邀请都要求双方已有协同管道同意；
 * 参与者看到同一个案件线程，上游可据此改进产品，下游可获得生产端支持。</p>
 */
@RestController
@RequestMapping("/api/service-cases")
@Tag(name = "客户服务协同", description = "跨租户聚合客户问题（供应链上通下达）")
@RequiredArgsConstructor
public class ServiceCaseController {

    private final ServiceCaseService serviceCaseService;

    @SaCheckPermission("party:link:view")
    @Operation(summary = "发起案件")
    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody ServiceCaseDtos.CreateRequest request) {
        return Result.ok(serviceCaseService.create(request));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "邀请关联方加入", description = "要求与对方已有协同管道同意")
    @PostMapping("/{id}/participants")
    public Result<Void> invite(@PathVariable Long id,
                               @RequestBody ServiceCaseDtos.InviteRequest request) {
        serviceCaseService.invite(id, request);
        return Result.ok();
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "我参与的案件")
    @GetMapping
    public Result<List<Map<String, Object>>> list() {
        return Result.ok(serviceCaseService.list());
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "案件线程消息")
    @GetMapping("/{id}/messages")
    public Result<List<Map<String, Object>>> messages(
            @PathVariable Long id,
            @RequestParam(required = false) Long beforeId,
            @RequestParam(defaultValue = "50") Integer limit) {
        return Result.ok(serviceCaseService.messages(id, beforeId, limit));
    }

    @SaCheckPermission("party:link:view")
    @Operation(summary = "在案件里发言", description = "可带附件；平台不预定义处理流程")
    @PostMapping("/{id}/messages")
    public Result<Map<String, Object>> send(@PathVariable Long id,
                                            @RequestBody ServiceCaseDtos.MessageRequest request) {
        return Result.ok(serviceCaseService.send(id, request));
    }
}
