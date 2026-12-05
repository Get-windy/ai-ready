package cn.aiedge.partner.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.partner.entity.PartnerReferralCode;
import cn.aiedge.partner.entity.PartnerUser;
import cn.aiedge.partner.security.PartnerContext;
import cn.aiedge.partner.service.PartnerPortalService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 伙伴门户数据接口。所有查询强制收敛到「当前伙伴」，只暴露其名下租户的订阅与佣金。
 */
@Tag(name = "推广伙伴门户", description = "工作台、我的客户、佣金、结算、考核、推广素材")
@RestController
@RequestMapping("/api/partner/portal")
@RequiredArgsConstructor
public class PartnerPortalController {

    private final PartnerPortalService portalService;

    private Long partnerId() {
        return PartnerContext.requirePartnerId();
    }

    @Operation(summary = "工作台")
    @SaCheckLogin
    @GetMapping("/dashboard")
    public Result<Map<String, Object>> dashboard() {
        return Result.ok(portalService.dashboard(partnerId()));
    }

    @Operation(summary = "我的客户（名称脱敏）")
    @SaCheckLogin
    @GetMapping("/tenants")
    public Result<Map<String, Object>> tenants(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(portalService.tenants(partnerId(), keyword, pageNum, pageSize));
    }

    @Operation(summary = "佣金明细")
    @SaCheckLogin
    @GetMapping("/commissions")
    public Result<Map<String, Object>> commissions(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(portalService.commissions(partnerId(), status, type, pageNum, pageSize));
    }

    @Operation(summary = "结算单")
    @SaCheckLogin
    @GetMapping("/settlements")
    public Result<Map<String, Object>> settlements(
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(portalService.settlements(partnerId(), status, pageNum, pageSize));
    }

    @Operation(summary = "考核结果")
    @SaCheckLogin
    @GetMapping("/assessments")
    public Result<Map<String, Object>> assessments(
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(portalService.assessments(partnerId(), pageNum, pageSize));
    }

    @Operation(summary = "推广素材与专属链接")
    @SaCheckLogin
    @GetMapping("/materials")
    public Result<Map<String, Object>> materials() {
        return Result.ok(portalService.materials(partnerId()));
    }

    public record CreateCodeRequest(String name) {
    }

    @Operation(summary = "生成专属推广码（负责人/财务）")
    @SaCheckLogin
    @PostMapping("/referral-codes")
    public Result<PartnerReferralCode> createReferralCode(@RequestBody(required = false) CreateCodeRequest body) {
        String role = PartnerContext.currentRole();
        if (!PartnerUser.ROLE_OWNER.equals(role) && !PartnerUser.ROLE_FINANCE.equals(role)) {
            throw BusinessException.forbidden("只有伙伴负责人或财务可以生成推广码");
        }
        return Result.ok(portalService.createReferralCode(partnerId(),
                body == null ? null : body.name()));
    }
}
