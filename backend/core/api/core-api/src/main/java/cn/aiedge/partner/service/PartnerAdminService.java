package cn.aiedge.partner.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.partner.dto.PartnerAdminDTO;
import cn.aiedge.partner.entity.Partner;
import cn.aiedge.partner.entity.PartnerReferralCode;
import cn.aiedge.partner.entity.PartnerRule;
import cn.aiedge.partner.entity.PartnerTenantBinding;
import cn.aiedge.partner.entity.PartnerUser;
import cn.aiedge.partner.mapper.PartnerMapper;
import cn.aiedge.partner.mapper.PartnerReferralCodeMapper;
import cn.aiedge.partner.mapper.PartnerRuleMapper;
import cn.aiedge.partner.mapper.PartnerTenantBindingMapper;
import cn.aiedge.partner.mapper.PartnerUserMapper;
import cn.aiedge.partner.security.PartnerContext;
import cn.aiedge.tenant.service.PlatformSettingService;
import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 平台侧伙伴管理：建档、账号、规则、推广码、绑定关系。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PartnerAdminService {

    private static final Set<String> ACCOUNT_ROLES = Set.of(
            PartnerUser.ROLE_OWNER, PartnerUser.ROLE_FINANCE, PartnerUser.ROLE_SALES);

    private final PartnerMapper partnerMapper;
    private final PartnerUserMapper partnerUserMapper;
    private final PartnerRuleMapper partnerRuleMapper;
    private final PartnerReferralCodeMapper referralCodeMapper;
    private final PartnerTenantBindingMapper bindingMapper;
    private final TenantMapper tenantMapper;
    private final PartnerBindingService bindingService;
    /** 平台默认口径（sys_platform_setting: partner.commission.base_mode） */
    private final PlatformSettingService platformSettingService;

    public Page<Partner> page(String keyword, Integer status, long pageNum, long pageSize) {
        LambdaQueryWrapper<Partner> wrapper = new LambdaQueryWrapper<Partner>()
                .and(keyword != null && !keyword.isBlank(), w -> w
                        .like(Partner::getPartnerName, keyword.trim())
                        .or().like(Partner::getPartnerCode, keyword.trim()))
                .eq(status != null, Partner::getCooperationStatus, status)
                .orderByDesc(Partner::getCreateTime)
                .orderByDesc(Partner::getId);
        return partnerMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
    }

    @Transactional(rollbackFor = Exception.class)
    public Partner create(PartnerAdminDTO.CreatePartner dto) {
        if (dto == null || dto.partnerName() == null || dto.partnerName().isBlank()) {
            throw BusinessException.badRequest("伙伴名称不能为空");
        }
        String code = dto.partnerCode() == null || dto.partnerCode().isBlank()
                ? "P" + System.currentTimeMillis() + String.format("%03d", ThreadLocalRandom.current().nextInt(1000))
                : dto.partnerCode().trim().toUpperCase();
        if (partnerMapper.selectByCode(code) != null) {
            throw BusinessException.badRequest("伙伴编码已存在：" + code);
        }

        Partner p = new Partner();
        p.setPartnerCode(code);
        p.setPartnerName(dto.partnerName().trim());
        p.setPartnerLevel(dto.partnerLevel() == null || dto.partnerLevel().isBlank()
                ? "B" : dto.partnerLevel().trim().toUpperCase());
        p.setCooperationStatus(Partner.STATUS_COOPERATING);
        p.setContactPerson(dto.contactPerson());
        p.setContactPhone(dto.contactPhone());
        p.setContactEmail(dto.contactEmail());
        p.setContractStart(dto.contractStart());
        p.setContractEnd(dto.contractEnd());
        p.setSettlementCycle(dto.settlementCycle() == null || dto.settlementCycle().isBlank()
                ? "MONTHLY" : dto.settlementCycle().trim().toUpperCase());
        p.setTaxRate(dto.taxRate() == null ? new BigDecimal("0.0600") : dto.taxRate());
        p.setMinSettlementAmount(dto.minSettlementAmount() == null ? 0L : dto.minSettlementAmount());
        p.setCommissionBaseMode(normalizeBaseMode(
                dto.commissionBaseMode() != null
                        ? dto.commissionBaseMode()
                        : platformSettingService.getString("partner.commission.base_mode", "INCLUSIVE")));
        p.setBankName(dto.bankName());
        p.setBankAccount(dto.bankAccount());
        p.setBankHolder(dto.bankHolder());
        p.setRemark(dto.remark());
        partnerMapper.insert(p);

        // 默认规则：首年 50%、续费 10%，即日生效
        PartnerRule rule = new PartnerRule();
        rule.setPartnerId(p.getId());
        rule.setFirstYearRate(new BigDecimal("0.5000"));
        rule.setRenewalRate(new BigDecimal("0.1000"));
        rule.setEffectiveFrom(LocalDate.now());
        rule.setStatus(1);
        rule.setRemark("默认规则");
        partnerRuleMapper.insert(rule);

        // 负责人账号（可选但通常必须，否则伙伴无法登录门户）
        if (dto.ownerUsername() != null && !dto.ownerUsername().isBlank()) {
            createAccountInternal(p.getId(), dto.ownerUsername(), dto.ownerPassword(),
                    dto.ownerDisplayName(), PartnerUser.ROLE_OWNER, dto.ownerPhone(), null);
        }

        log.info("伙伴已创建: id={}, code={}, name={}", p.getId(), p.getPartnerCode(), p.getPartnerName());
        return p;
    }

    @Transactional(rollbackFor = Exception.class)
    public Partner update(Long id, PartnerAdminDTO.UpdatePartner dto) {
        Partner p = requirePartner(id);
        if (dto.partnerName() != null) {
            p.setPartnerName(dto.partnerName().trim());
        }
        if (dto.partnerLevel() != null) {
            p.setPartnerLevel(dto.partnerLevel().trim().toUpperCase());
        }
        if (dto.cooperationStatus() != null) {
            if (dto.cooperationStatus() < 0 || dto.cooperationStatus() > 2) {
                throw BusinessException.badRequest("合作状态取值非法");
            }
            p.setCooperationStatus(dto.cooperationStatus());
        }
        if (dto.contactPerson() != null) p.setContactPerson(dto.contactPerson());
        if (dto.contactPhone() != null) p.setContactPhone(dto.contactPhone());
        if (dto.contactEmail() != null) p.setContactEmail(dto.contactEmail());
        if (dto.contractStart() != null) p.setContractStart(dto.contractStart());
        if (dto.contractEnd() != null) p.setContractEnd(dto.contractEnd());
        if (dto.settlementCycle() != null) p.setSettlementCycle(dto.settlementCycle().trim().toUpperCase());
        if (dto.taxRate() != null) p.setTaxRate(dto.taxRate());
        if (dto.minSettlementAmount() != null) p.setMinSettlementAmount(dto.minSettlementAmount());
        if (dto.commissionBaseMode() != null) p.setCommissionBaseMode(normalizeBaseMode(dto.commissionBaseMode()));
        if (dto.bankName() != null) p.setBankName(dto.bankName());
        if (dto.bankAccount() != null) p.setBankAccount(dto.bankAccount());
        if (dto.bankHolder() != null) p.setBankHolder(dto.bankHolder());
        if (dto.remark() != null) p.setRemark(dto.remark());
        partnerMapper.updateById(p);
        return p;
    }

    /**
     * 终止合作：伙伴状态置终止、账号停用、推广码失效；存量绑定与佣金保留审计。
     * 终止后不再产生新佣金（见 PartnerCommissionService）。
     */
    @Transactional(rollbackFor = Exception.class)
    public void terminate(Long id, String reason) {
        Partner p = requirePartner(id);
        p.setCooperationStatus(Partner.STATUS_TERMINATED);
        if (reason != null && !reason.isBlank()) {
            p.setRemark((p.getRemark() == null ? "" : p.getRemark() + "；") + reason);
        }
        partnerMapper.updateById(p);

        List<PartnerUser> users = partnerUserMapper.selectList(
                new LambdaQueryWrapper<PartnerUser>().eq(PartnerUser::getPartnerId, id));
        for (PartnerUser u : users) {
            u.setStatus(0);
            partnerUserMapper.updateById(u);
            // 已签发的伙伴 token 立即失效（否则停用后仍可继续查看历史数据）
            StpUtil.kickout(PartnerContext.loginId(u.getId()));
        }
        List<PartnerReferralCode> codes = referralCodeMapper.selectList(
                new LambdaQueryWrapper<PartnerReferralCode>().eq(PartnerReferralCode::getPartnerId, id));
        for (PartnerReferralCode c : codes) {
            c.setStatus(0);
            referralCodeMapper.updateById(c);
        }
        log.info("伙伴合作已终止: id={}, reason={}", id, reason);
    }

    @Transactional(rollbackFor = Exception.class)
    public PartnerUser createAccount(Long partnerId, PartnerAdminDTO.CreateAccount dto) {
        if (dto == null) {
            throw BusinessException.badRequest("账号信息不能为空");
        }
        return createAccountInternal(partnerId, dto.username(), dto.password(), dto.displayName(),
                dto.roleCode(), dto.phone(), dto.email());
    }

    private PartnerUser createAccountInternal(Long partnerId, String username, String password,
                                              String displayName, String roleCode,
                                              String phone, String email) {
        Partner partner = requirePartner(partnerId);
        if (username == null || username.isBlank()) {
            throw BusinessException.badRequest("伙伴账号用户名不能为空");
        }
        if (password == null || password.length() < 8) {
            throw BusinessException.badRequest("伙伴账号密码至少 8 位");
        }
        String uname = username.trim();
        if (partnerUserMapper.selectByUsername(uname) != null) {
            throw BusinessException.badRequest("伙伴账号用户名已存在：" + uname);
        }
        String role = roleCode == null || roleCode.isBlank()
                ? PartnerUser.ROLE_OWNER : roleCode.trim().toUpperCase();
        if (!ACCOUNT_ROLES.contains(role)) {
            throw BusinessException.badRequest("伙伴角色只支持 OWNER / FINANCE / SALES");
        }
        PartnerUser u = new PartnerUser();
        u.setPartnerId(partner.getId());
        u.setUsername(uname);
        u.setPassword(BCrypt.hashpw(password, BCrypt.gensalt()));
        u.setDisplayName(displayName == null || displayName.isBlank() ? uname : displayName);
        u.setPhone(phone);
        u.setEmail(email);
        u.setRoleCode(role);
        u.setStatus(1);
        partnerUserMapper.insert(u);
        return u;
    }

    public List<PartnerUser> listAccounts(Long partnerId) {
        return partnerUserMapper.selectList(new LambdaQueryWrapper<PartnerUser>()
                .eq(PartnerUser::getPartnerId, partnerId)
                .orderByAsc(PartnerUser::getCreateTime));
    }

    @Transactional(rollbackFor = Exception.class)
    public PartnerRule addRule(Long partnerId, PartnerAdminDTO.SaveRule dto) {
        requirePartner(partnerId);
        if (dto == null) {
            throw BusinessException.badRequest("规则不能为空");
        }
        BigDecimal first = dto.firstYearRate() == null ? new BigDecimal("0.5000") : dto.firstYearRate();
        BigDecimal renewal = dto.renewalRate() == null ? new BigDecimal("0.1000") : dto.renewalRate();
        if (first.signum() < 0 || first.compareTo(BigDecimal.ONE) > 0
                || renewal.signum() < 0 || renewal.compareTo(BigDecimal.ONE) > 0) {
            throw BusinessException.badRequest("佣金比例必须在 0~1 之间");
        }
        PartnerRule rule = new PartnerRule();
        rule.setPartnerId(partnerId);
        rule.setFirstYearRate(first);
        rule.setRenewalRate(renewal);
        rule.setEffectiveFrom(dto.effectiveFrom() == null ? LocalDate.now() : dto.effectiveFrom());
        rule.setEffectiveTo(dto.effectiveTo());
        rule.setStatus(1);
        rule.setRemark(dto.remark());
        partnerRuleMapper.insert(rule);
        return rule;
    }

    public List<PartnerRule> listRules(Long partnerId) {
        return partnerRuleMapper.selectList(new LambdaQueryWrapper<PartnerRule>()
                .eq(PartnerRule::getPartnerId, partnerId)
                .orderByDesc(PartnerRule::getEffectiveFrom)
                .orderByDesc(PartnerRule::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public PartnerReferralCode createReferralCode(Long partnerId, PartnerAdminDTO.CreateReferralCode dto) {
        Partner partner = requirePartner(partnerId);
        String code = dto == null || dto.code() == null || dto.code().isBlank()
                ? partner.getPartnerCode() + String.format("%04d", ThreadLocalRandom.current().nextInt(10000))
                : dto.code().trim();
        if (referralCodeMapper.selectByCode(code) != null) {
            throw BusinessException.badRequest("推广码已存在：" + code);
        }
        PartnerReferralCode entity = new PartnerReferralCode();
        entity.setPartnerId(partnerId);
        entity.setCode(code);
        entity.setName(dto == null ? null : dto.name());
        entity.setStatus(1);
        entity.setExpireTime(dto == null ? null : dto.expireTime());
        entity.setRemark(dto == null ? null : dto.remark());
        referralCodeMapper.insert(entity);
        return entity;
    }

    public List<PartnerReferralCode> listReferralCodes(Long partnerId) {
        return referralCodeMapper.selectList(new LambdaQueryWrapper<PartnerReferralCode>()
                .eq(partnerId != null, PartnerReferralCode::getPartnerId, partnerId)
                .orderByDesc(PartnerReferralCode::getCreateTime));
    }

    @Transactional(rollbackFor = Exception.class)
    public PartnerReferralCode updateReferralCodeStatus(Long codeId, Integer status) {
        PartnerReferralCode code = referralCodeMapper.selectById(codeId);
        if (code == null) {
            throw BusinessException.notFound("推广码不存在：" + codeId);
        }
        code.setStatus(status == null || status != 1 ? 0 : 1);
        referralCodeMapper.updateById(code);
        return code;
    }

    /**
     * 绑定关系列表（带租户名/编码与伙伴名，平台侧可见完整信息）。
     */
    public Map<String, Object> pageBindings(Long partnerId, String tenantKeyword,
                                             long pageNum, long pageSize) {
        // 绑定关系是伙伴域里数量级最小的表，先取全量、按租户关键字过滤后再分页，
        // 否则「先分页后过滤」会出现 total 与实际记录不一致（第 2 页可能为空）。
        List<PartnerTenantBinding> bindings = bindingMapper.selectList(
                new LambdaQueryWrapper<PartnerTenantBinding>()
                        .eq(partnerId != null, PartnerTenantBinding::getPartnerId, partnerId)
                        .orderByDesc(PartnerTenantBinding::getBoundTime)
                        .orderByDesc(PartnerTenantBinding::getId));

        List<Long> tenantIds = bindings.stream().map(PartnerTenantBinding::getTenantId).toList();
        Map<Long, SysTenant> tenants = new LinkedHashMap<>();
        if (!tenantIds.isEmpty()) {
            tenantMapper.selectBatchIds(tenantIds).forEach(t -> tenants.put(t.getId(), t));
        }
        Map<Long, String> partnerNames = new LinkedHashMap<>();
        if (!bindings.isEmpty()) {
            List<Long> partnerIds = bindings.stream()
                    .map(PartnerTenantBinding::getPartnerId).distinct().toList();
            partnerMapper.selectBatchIds(partnerIds)
                    .forEach(p -> partnerNames.put(p.getId(), p.getPartnerName()));
        }

        String kw = tenantKeyword == null ? null : tenantKeyword.trim().toLowerCase();
        List<Map<String, Object>> filtered = bindings.stream().map(b -> {
            SysTenant t = tenants.get(b.getTenantId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", b.getId());
            m.put("partnerId", b.getPartnerId());
            m.put("partnerName", partnerNames.get(b.getPartnerId()));
            m.put("tenantId", b.getTenantId());
            m.put("tenantName", t == null ? null : t.getTenantName());
            m.put("tenantCode", t == null ? null : t.getTenantCode());
            m.put("tenantLevel", t == null ? null : t.getLevel());
            m.put("tenantStatus", t == null ? null : t.getStatus());
            m.put("tenantExpireTime", t == null ? null : t.getExpireTime());
            m.put("source", b.getSource());
            m.put("boundTime", b.getBoundTime());
            m.put("locked", b.getLocked());
            m.put("remark", b.getRemark());
            return m;
        }).filter(m -> {
            if (kw == null || kw.isBlank()) {
                return true;
            }
            String name = m.get("tenantName") == null ? "" : m.get("tenantName").toString().toLowerCase();
            String code = m.get("tenantCode") == null ? "" : m.get("tenantCode").toString().toLowerCase();
            return name.contains(kw) || code.contains(kw);
        }).toList();

        long total = filtered.size();
        int from = (int) Math.min(Math.max(0, (pageNum - 1) * pageSize), total);
        int to = (int) Math.min(from + pageSize, total);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", filtered.subList(from, to));
        result.put("total", total);
        result.put("current", pageNum);
        result.put("size", pageSize);
        result.put("pages", pageSize <= 0 ? 0 : (total + pageSize - 1) / pageSize);
        return result;
    }

    public PartnerTenantBinding bind(PartnerAdminDTO.BindTenant dto, Long operatorId) {
        if (dto == null) {
            throw BusinessException.badRequest("绑定信息不能为空");
        }
        return bindingService.bindManual(dto.tenantId(), dto.partnerId(),
                Boolean.TRUE.equals(dto.force()), dto.remark(), operatorId);
    }

    /** 基数口径只接受两个值，其余一律回落到含税实收。 */
    public static String normalizeBaseMode(String mode) {
        return Partner.BASE_MODE_EXCLUSIVE.equalsIgnoreCase(mode == null ? "" : mode.trim())
                ? Partner.BASE_MODE_EXCLUSIVE : Partner.BASE_MODE_INCLUSIVE;
    }

    public Partner requirePartner(Long id) {
        Partner p = partnerMapper.selectById(id);
        if (p == null || Integer.valueOf(1).equals(p.getDeleted())) {
            throw BusinessException.notFound("伙伴不存在：" + id);
        }
        return p;
    }
}
