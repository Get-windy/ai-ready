package cn.aiedge.partner.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.partner.dto.PartnerAdminDTO;
import cn.aiedge.partner.entity.Partner;
import cn.aiedge.partner.entity.PartnerAssessment;
import cn.aiedge.partner.entity.PartnerCommission;
import cn.aiedge.partner.entity.PartnerReferralCode;
import cn.aiedge.partner.entity.PartnerRule;
import cn.aiedge.partner.entity.PartnerSettlement;
import cn.aiedge.partner.entity.PartnerTenantBinding;
import cn.aiedge.partner.entity.PartnerUser;
import cn.aiedge.partner.service.PartnerAdminService;
import cn.aiedge.partner.service.PartnerAssessmentService;
import cn.aiedge.partner.service.PartnerCommissionService;
import cn.aiedge.partner.service.PartnerSettlementService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 平台侧伙伴管理（pc-admin → 推广伙伴）。
 */
@Tag(name = "推广伙伴管理", description = "伙伴建档、账号、规则、绑定、佣金审核、结算、考核")
@RestController
@RequestMapping("/api/partner/admin")
@RequiredArgsConstructor
public class PartnerAdminController {

    private final PartnerAdminService adminService;
    private final PartnerCommissionService commissionService;
    private final PartnerSettlementService settlementService;
    private final PartnerAssessmentService assessmentService;

    // ── 伙伴主档 ──────────────────────────────────────────

    @Operation(summary = "伙伴列表")
    @SaCheckPermission("partner:view")
    @GetMapping("/partners")
    public Result<Page<Partner>> partners(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(adminService.page(keyword, status, pageNum, pageSize));
    }

    @Operation(summary = "新建伙伴（可同时创建负责人账号）")
    @SaCheckPermission("partner:create")
    @PostMapping("/partners")
    public Result<Partner> create(@RequestBody PartnerAdminDTO.CreatePartner dto) {
        return Result.ok("伙伴已创建", adminService.create(dto));
    }

    @Operation(summary = "编辑伙伴")
    @SaCheckPermission("partner:edit")
    @PutMapping("/partners/{id}")
    public Result<Partner> update(@PathVariable Long id, @RequestBody PartnerAdminDTO.UpdatePartner dto) {
        return Result.ok("已保存", adminService.update(id, dto));
    }

    @Operation(summary = "终止合作")
    @SaCheckPermission("partner:terminate")
    @PostMapping("/partners/{id}/terminate")
    public Result<Void> terminate(@PathVariable Long id,
                                  @RequestBody(required = false) Map<String, String> body) {
        adminService.terminate(id, body == null ? null : body.get("reason"));
        return Result.ok("已终止合作", null);
    }

    // ── 伙伴账号 ──────────────────────────────────────────

    @Operation(summary = "伙伴账号列表")
    @SaCheckPermission("partner:view")
    @GetMapping("/partners/{id}/accounts")
    public Result<List<PartnerUser>> accounts(@PathVariable Long id) {
        return Result.ok(adminService.listAccounts(id));
    }

    @Operation(summary = "创建伙伴账号")
    @SaCheckPermission("partner:account")
    @PostMapping("/partners/{id}/accounts")
    public Result<PartnerUser> createAccount(@PathVariable Long id,
                                             @RequestBody PartnerAdminDTO.CreateAccount dto) {
        return Result.ok("账号已创建", adminService.createAccount(id, dto));
    }

    // ── 佣金规则 ──────────────────────────────────────────

    @Operation(summary = "伙伴佣金规则")
    @SaCheckPermission("partner:view")
    @GetMapping("/partners/{id}/rules")
    public Result<List<PartnerRule>> rules(@PathVariable Long id) {
        return Result.ok(adminService.listRules(id));
    }

    @Operation(summary = "新增佣金规则（按生效日期取最新）")
    @SaCheckPermission("partner:rule")
    @PostMapping("/partners/{id}/rules")
    public Result<PartnerRule> addRule(@PathVariable Long id,
                                       @RequestBody PartnerAdminDTO.SaveRule dto) {
        return Result.ok("规则已保存", adminService.addRule(id, dto));
    }

    // ── 推广码 ────────────────────────────────────────────

    @Operation(summary = "推广码列表")
    @SaCheckPermission("partner:view")
    @GetMapping("/partners/{id}/referral-codes")
    public Result<List<PartnerReferralCode>> referralCodes(@PathVariable Long id) {
        return Result.ok(adminService.listReferralCodes(id));
    }

    @Operation(summary = "生成推广码")
    @SaCheckPermission("partner:edit")
    @PostMapping("/partners/{id}/referral-codes")
    public Result<PartnerReferralCode> createReferralCode(
            @PathVariable Long id, @RequestBody(required = false) PartnerAdminDTO.CreateReferralCode dto) {
        return Result.ok("推广码已生成", adminService.createReferralCode(id, dto));
    }

    @Operation(summary = "启用/停用推广码")
    @SaCheckPermission("partner:edit")
    @PutMapping("/referral-codes/{id}/status")
    public Result<PartnerReferralCode> updateReferralCodeStatus(
            @PathVariable Long id, @RequestBody Map<String, Object> body) {
        Integer status = body.get("status") == null ? null
                : Integer.valueOf(String.valueOf(body.get("status")));
        return Result.ok(adminService.updateReferralCodeStatus(id, status));
    }

    // ── 归属绑定 ──────────────────────────────────────────

    @Operation(summary = "租户归属列表")
    @SaCheckPermission("partner:view")
    @GetMapping("/bindings")
    public Result<Map<String, Object>> bindings(
            @RequestParam(required = false) Long partnerId,
            @RequestParam(required = false) String tenantKeyword,
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(adminService.pageBindings(partnerId, tenantKeyword, pageNum, pageSize));
    }

    @Operation(summary = "手工绑定/改绑租户")
    @SaCheckPermission("partner:bind")
    @PostMapping("/bindings")
    public Result<PartnerTenantBinding> bind(@RequestBody PartnerAdminDTO.BindTenant dto) {
        return Result.ok("绑定成功", adminService.bind(dto, StpUtil.getLoginIdAsLong()));
    }

    // ── 佣金 ──────────────────────────────────────────────

    @Operation(summary = "佣金台账")
    @SaCheckPermission("partner:view")
    @GetMapping("/commissions")
    public Result<Page<PartnerCommission>> commissions(
            @RequestParam(required = false) Long partnerId,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(commissionService.page(partnerId, status, type, pageNum, pageSize));
    }

    @Operation(summary = "佣金审核")
    @SaCheckPermission("partner:commission:audit")
    @PostMapping("/commissions/{id}/audit")
    public Result<PartnerCommission> audit(@PathVariable Long id,
                                           @RequestBody Map<String, Object> body) {
        boolean approved = body.get("approved") == null
                || Boolean.parseBoolean(String.valueOf(body.get("approved")));
        String remark = body.get("remark") == null ? null : String.valueOf(body.get("remark"));
        return Result.ok("审核完成", commissionService.audit(id, approved, remark));
    }

    // ── 结算 ──────────────────────────────────────────────

    @Operation(summary = "结算单列表")
    @SaCheckPermission("partner:view")
    @GetMapping("/settlements")
    public Result<Page<PartnerSettlement>> settlements(
            @RequestParam(required = false) Long partnerId,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(settlementService.page(partnerId, status, pageNum, pageSize));
    }

    @Operation(summary = "生成结算单")
    @SaCheckPermission("partner:settlement:create")
    @PostMapping("/settlements")
    public Result<PartnerSettlement> createSettlement(@RequestBody Map<String, Object> body) {
        Long partnerId = Long.valueOf(String.valueOf(body.get("partnerId")));
        LocalDate start = LocalDate.parse(String.valueOf(body.get("periodStart")));
        LocalDate end = LocalDate.parse(String.valueOf(body.get("periodEnd")));
        String remark = body.get("remark") == null ? null : String.valueOf(body.get("remark"));
        return Result.ok("结算单已生成", settlementService.create(
                partnerId, start, end, remark, StpUtil.getLoginIdAsLong()));
    }

    @Operation(summary = "确认结算单")
    @SaCheckPermission("partner:settlement:confirm")
    @PostMapping("/settlements/{id}/confirm")
    public Result<Void> confirmSettlement(@PathVariable Long id) {
        settlementService.confirm(id);
        return Result.ok("已确认", null);
    }

    @Operation(summary = "结算单付款")
    @SaCheckPermission("partner:settlement:pay")
    @PostMapping("/settlements/{id}/pay")
    public Result<Void> paySettlement(@PathVariable Long id) {
        settlementService.pay(id);
        return Result.ok("已付款", null);
    }

    // ── 考核 ──────────────────────────────────────────────

    @Operation(summary = "考核列表")
    @SaCheckPermission("partner:view")
    @GetMapping("/assessments")
    public Result<Page<PartnerAssessment>> assessments(
            @RequestParam(required = false) Long partnerId,
            @RequestParam(required = false) String period,
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize) {
        return Result.ok(assessmentService.page(partnerId, period, pageNum, pageSize));
    }

    @Operation(summary = "新建/更新考核目标并重算")
    @SaCheckPermission("partner:assessment:manage")
    @PostMapping("/assessments")
    public Result<PartnerAssessment> saveAssessment(@RequestBody PartnerAssessment body) {
        return Result.ok("已保存", assessmentService.save(body));
    }

    @Operation(summary = "重算考核实际值")
    @SaCheckPermission("partner:assessment:manage")
    @PostMapping("/assessments/{id}/refresh")
    public Result<PartnerAssessment> refreshAssessment(@PathVariable Long id) {
        return Result.ok(assessmentService.refresh(id));
    }
}
