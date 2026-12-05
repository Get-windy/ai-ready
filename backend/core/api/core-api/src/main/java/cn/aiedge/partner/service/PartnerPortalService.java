package cn.aiedge.partner.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.partner.entity.Partner;
import cn.aiedge.partner.entity.PartnerAssessment;
import cn.aiedge.partner.entity.PartnerCommission;
import cn.aiedge.partner.entity.PartnerReferralCode;
import cn.aiedge.partner.entity.PartnerTenantBinding;
import cn.aiedge.partner.mapper.PartnerAssessmentMapper;
import cn.aiedge.partner.mapper.PartnerMapper;
import cn.aiedge.partner.mapper.PartnerReferralCodeMapper;
import cn.aiedge.partner.mapper.PartnerTenantBindingMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 伙伴门户只读数据域：只返回该伙伴名下租户（名称脱敏）与自己的佣金/结算/考核。
 *
 * <p>绝不返回客户进销存、财务、员工、订单等业务数据 —— 本类只碰伙伴域表 +
 * {@code sys_tenant} 的少量非业务字段。</p>
 */
@Service
@RequiredArgsConstructor
public class PartnerPortalService {

    private final PartnerMapper partnerMapper;
    private final PartnerTenantBindingMapper bindingMapper;
    private final PartnerReferralCodeMapper referralCodeMapper;
    private final PartnerAssessmentMapper assessmentMapper;
    private final TenantMapper tenantMapper;
    private final PartnerCommissionService commissionService;
    private final PartnerSettlementService settlementService;
    private final PartnerAdminService adminService;

    @Value("${partner.referral.base-url:https://ai-ready.cn/tenant-register}")
    private String referralBaseUrl;

    public Map<String, Object> dashboard(Long partnerId) {
        Partner partner = requirePartner(partnerId);
        List<PartnerTenantBinding> bindings = bindingMapper.selectList(
                new LambdaQueryWrapper<PartnerTenantBinding>()
                        .eq(PartnerTenantBinding::getPartnerId, partnerId));

        LocalDateTime monthStart = LocalDate.now().withDayOfMonth(1).atStartOfDay();
        LocalDateTime yearStart = LocalDate.now().withDayOfYear(1).atStartOfDay();
        LocalDateTime now = LocalDateTime.now();

        long newThisMonth = bindings.stream()
                .filter(b -> b.getBoundTime() != null && !b.getBoundTime().isBefore(monthStart))
                .count();
        long firstYear = commissionService.sumByType(partnerId, PartnerCommission.TYPE_FIRST_YEAR, yearStart, now);
        long renewal = commissionService.sumByType(partnerId, PartnerCommission.TYPE_RENEWAL, yearStart, now);
        long unsettled = commissionService.sumUnsettled(partnerId);
        long paid = settlementService.sumPaid(partnerId);

        PartnerAssessment assessment = assessmentMapper.selectOne(
                new LambdaQueryWrapper<PartnerAssessment>()
                        .eq(PartnerAssessment::getPartnerId, partnerId)
                        .orderByDesc(PartnerAssessment::getPeriodStart)
                        .last("LIMIT 1"));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partnerId", partner.getId());
        body.put("partnerName", partner.getPartnerName());
        body.put("partnerLevel", partner.getPartnerLevel());
        body.put("contractEnd", partner.getContractEnd());
        body.put("settlementCycle", partner.getSettlementCycle());
        body.put("tenantCount", bindings.size());
        body.put("newTenantsThisMonth", newThisMonth);
        body.put("firstYearCommissionThisYear", firstYear);
        body.put("renewalCommissionThisYear", renewal);
        body.put("unsettledCommission", unsettled);
        body.put("paidCommission", paid);
        body.put("latestAssessment", assessment);
        return body;
    }

    /**
     * 我的客户：租户名称脱敏、只给档位/到期/付款状态/归属时间，不给任何业务数据。
     */
    public Map<String, Object> tenants(Long partnerId, String keyword, long pageNum, long pageSize) {
        List<PartnerTenantBinding> bindings = bindingMapper.selectList(
                new LambdaQueryWrapper<PartnerTenantBinding>()
                        .eq(PartnerTenantBinding::getPartnerId, partnerId)
                        .orderByDesc(PartnerTenantBinding::getBoundTime));
        if (bindings.isEmpty()) {
            return pageResult(List.of(), 0, pageNum, pageSize);
        }
        Map<Long, SysTenant> tenantMap = tenantMapper.selectBatchIds(
                        bindings.stream().map(PartnerTenantBinding::getTenantId).toList())
                .stream().collect(Collectors.toMap(SysTenant::getId, t -> t, (a, b) -> a));

        String kw = keyword == null ? null : keyword.trim().toLowerCase();
        List<Map<String, Object>> all = bindings.stream().map(b -> {
            SysTenant t = tenantMap.get(b.getTenantId());
            if (t == null) {
                return null;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tenantId", t.getId());
            m.put("tenantName", maskName(t.getTenantName()));
            m.put("tenantCode", maskCode(t.getTenantCode()));
            m.put("level", t.getLevel());
            m.put("status", t.getStatus());
            m.put("expireTime", t.getExpireTime());
            m.put("trialEndTime", t.getTrialEndTime());
            m.put("source", b.getSource());
            m.put("boundTime", b.getBoundTime());
            return m;
        }).filter(Objects::nonNull)
                .filter(m -> {
                    if (kw == null || kw.isBlank()) {
                        return true;
                    }
                    String name = m.get("tenantName") == null ? "" : m.get("tenantName").toString().toLowerCase();
                    String code = m.get("tenantCode") == null ? "" : m.get("tenantCode").toString().toLowerCase();
                    return name.contains(kw) || code.contains(kw);
                }).toList();

        int from = (int) Math.min((pageNum - 1) * pageSize, all.size());
        int to = (int) Math.min(from + pageSize, all.size());
        return pageResult(all.subList(from, to), all.size(), pageNum, pageSize);
    }

    public Map<String, Object> commissions(Long partnerId, Integer status, String type,
                                           long pageNum, long pageSize) {
        var page = commissionService.page(partnerId, status, type, pageNum, pageSize);
        List<Map<String, Object>> records = page.getRecords().stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.getId());
            m.put("tenantName", maskName(c.getTenantName()));
            m.put("orderNo", c.getOrderNo());
            m.put("commissionType", c.getCommissionType());
            m.put("baseAmount", c.getBaseAmount());
            m.put("baseMode", c.getBaseMode());
            m.put("rate", c.getRate());
            m.put("commissionAmount", c.getCommissionAmount());
            m.put("status", c.getStatus());
            m.put("settlementId", c.getSettlementId());
            m.put("createTime", c.getCreateTime());
            m.put("remark", c.getRemark());
            return m;
        }).toList();
        Map<String, Object> result = pageResult(records, page.getTotal(), pageNum, pageSize);
        result.put("summary", Map.of(
                "unsettled", commissionService.sumUnsettled(partnerId)));
        return result;
    }

    public Map<String, Object> settlements(Long partnerId, Integer status, long pageNum, long pageSize) {
        var page = settlementService.page(partnerId, status, pageNum, pageSize);
        return pageResult(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    public Map<String, Object> assessments(Long partnerId, long pageNum, long pageSize) {
        var page = adminAssessments(partnerId, pageNum, pageSize);
        return pageResult(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    private com.baomidou.mybatisplus.extension.plugins.pagination.Page<PartnerAssessment>
            adminAssessments(Long partnerId, long pageNum, long pageSize) {
        return assessmentMapper.selectPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(pageNum, pageSize),
                new LambdaQueryWrapper<PartnerAssessment>()
                        .eq(PartnerAssessment::getPartnerId, partnerId)
                        .orderByDesc(PartnerAssessment::getPeriodStart)
                        .orderByDesc(PartnerAssessment::getId));
    }

    public Map<String, Object> materials(Long partnerId) {
        Partner partner = requirePartner(partnerId);
        List<PartnerReferralCode> codes = referralCodeMapper.selectList(
                new LambdaQueryWrapper<PartnerReferralCode>()
                        .eq(PartnerReferralCode::getPartnerId, partnerId)
                        .orderByDesc(PartnerReferralCode::getCreateTime));
        List<Map<String, Object>> links = codes.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.getId());
            m.put("code", c.getCode());
            m.put("name", c.getName());
            m.put("status", c.getStatus());
            m.put("expireTime", c.getExpireTime());
            m.put("url", buildReferralUrl(c.getCode()));
            return m;
        }).toList();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partnerCode", partner.getPartnerCode());
        body.put("partnerName", partner.getPartnerName());
        body.put("referralBaseUrl", referralBaseUrl);
        body.put("codes", links);
        return body;
    }

    /** 伙伴负责人可自助生成一个专属推广码。 */
    public PartnerReferralCode createReferralCode(Long partnerId, String name) {
        String code = "P" + partnerId + System.currentTimeMillis() % 1_000_000;
        return adminService.createReferralCode(partnerId, new cn.aiedge.partner.dto.PartnerAdminDTO.CreateReferralCode(
                code, name == null || name.isBlank() ? "专属推广码" : name, null, null));
    }

    private String buildReferralUrl(String code) {
        String base = referralBaseUrl == null || referralBaseUrl.isBlank()
                ? "https://ai-ready.cn/tenant-register" : referralBaseUrl.trim();
        return base + (base.contains("?") ? "&" : "?") + "ref=" + code;
    }

    private Partner requirePartner(Long partnerId) {
        Partner p = partnerMapper.selectById(partnerId);
        if (p == null || Integer.valueOf(1).equals(p.getDeleted())) {
            throw cn.aiedge.common.exception.BusinessException.notFound("伙伴不存在");
        }
        return p;
    }

    private static Map<String, Object> pageResult(List<?> records, long total, long pageNum, long pageSize) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", records);
        result.put("total", total);
        result.put("current", pageNum);
        result.put("size", pageSize);
        result.put("pages", pageSize <= 0 ? 0 : (total + pageSize - 1) / pageSize);
        return result;
    }

    /** 租户名称脱敏：首字 + *** + 末字；过短则整体打码。 */
    static String maskName(String name) {
        if (name == null || name.isBlank()) {
            return "***";
        }
        String s = name.trim();
        if (s.length() <= 2) {
            return s.charAt(0) + "**";
        }
        return s.charAt(0) + "***" + s.charAt(s.length() - 1);
    }

    /** 租户编码脱敏：保留前 2 位。 */
    static String maskCode(String code) {
        if (code == null || code.isBlank()) {
            return "***";
        }
        String s = code.trim();
        return s.length() <= 2 ? s.charAt(0) + "***" : s.substring(0, 2) + "***";
    }
}
