package cn.aiedge.partner.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.partner.entity.Partner;
import cn.aiedge.partner.entity.PartnerReferralCode;
import cn.aiedge.partner.entity.PartnerTenantBinding;
import cn.aiedge.partner.mapper.PartnerMapper;
import cn.aiedge.partner.mapper.PartnerReferralCodeMapper;
import cn.aiedge.partner.mapper.PartnerTenantBindingMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 租户归属绑定：一个租户同时只能归属一个伙伴。
 *
 * <p>来源优先级：注册推广码/链接自动绑定；平台可在注册后 30 天内手工改绑（强制改绑需显式确认）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PartnerBindingService {

    /** 注册后允许无条件改绑的天数 */
    private static final long MANUAL_REBIND_DAYS = 30;

    private final PartnerMapper partnerMapper;
    private final PartnerTenantBindingMapper bindingMapper;
    private final PartnerReferralCodeMapper referralCodeMapper;
    private final TenantMapper tenantMapper;

    /** 租户审批通过后按注册时留存的推广码建立归属。 */
    @Transactional(rollbackFor = Exception.class)
    public void bindFromReferral(Long tenantId, String referralCode) {
        if (referralCode == null || referralCode.isBlank()) {
            return;
        }
        PartnerReferralCode code = referralCodeMapper.selectByCode(referralCode.trim());
        if (code == null || code.getStatus() == null || code.getStatus() != 1) {
            log.warn("租户注册推广码无效，跳过绑定: tenantId={}, code={}", tenantId, referralCode);
            return;
        }
        if (code.getExpireTime() != null && code.getExpireTime().isBefore(LocalDateTime.now())) {
            log.warn("租户注册推广码已过期，跳过绑定: tenantId={}, code={}", tenantId, referralCode);
            return;
        }
        Partner partner = partnerMapper.selectById(code.getPartnerId());
        if (partner == null || Integer.valueOf(1).equals(partner.getDeleted())
                || !Integer.valueOf(Partner.STATUS_COOPERATING).equals(partner.getCooperationStatus())) {
            log.warn("推广码所属伙伴不可合作，跳过绑定: tenantId={}, code={}, partnerId={}",
                    tenantId, referralCode, code.getPartnerId());
            return;
        }
        bind(tenantId, partner.getId(), PartnerTenantBinding.SOURCE_CODE, false, "注册推广码：" + referralCode);
    }

    /**
     * 平台手工绑定/改绑。
     *
     * @param force true = 允许覆盖已有归属（平台显式确认）
     */
    @Transactional(rollbackFor = Exception.class)
    public PartnerTenantBinding bindManual(Long tenantId, Long partnerId, boolean force,
                                           String remark, Long operatorId) {
        if (tenantId == null || partnerId == null) {
            throw BusinessException.badRequest("租户与伙伴不能为空");
        }
        Partner partner = partnerMapper.selectById(partnerId);
        if (partner == null || Integer.valueOf(1).equals(partner.getDeleted())) {
            throw BusinessException.notFound("伙伴不存在：" + partnerId);
        }
        if (!Integer.valueOf(Partner.STATUS_COOPERATING).equals(partner.getCooperationStatus())) {
            throw BusinessException.badRequest("该伙伴已终止合作或处于观察期，不能绑定新租户");
        }
        return bind(tenantId, partnerId, PartnerTenantBinding.SOURCE_MANUAL, force, remark);
    }

    private PartnerTenantBinding bind(Long tenantId, Long partnerId, String source,
                                      boolean force, String remark) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || Integer.valueOf(1).equals(tenant.getDeleted())) {
            throw BusinessException.notFound("租户不存在：" + tenantId);
        }
        PartnerTenantBinding existing = bindingMapper.selectByTenantId(tenantId);
        if (existing != null) {
            if (existing.getPartnerId().equals(partnerId)) {
                return existing;
            }
            LocalDateTime tenantCreated = tenant.getCreateTime();
            boolean withinWindow = tenantCreated != null
                    && tenantCreated.plusDays(MANUAL_REBIND_DAYS).isAfter(LocalDateTime.now());
            if (!force && !withinWindow) {
                throw BusinessException.badRequest(
                        "租户已归属其他伙伴且超过 " + MANUAL_REBIND_DAYS + " 天改绑窗口，如需变更请显式强制改绑");
            }
            bindingMapper.deleteById(existing.getId());
            log.info("租户归属改绑: tenantId={}, {} -> {}, force={}",
                    tenantId, existing.getPartnerId(), partnerId, force);
        }

        PartnerTenantBinding binding = new PartnerTenantBinding();
        binding.setPartnerId(partnerId);
        binding.setTenantId(tenantId);
        binding.setSource(source == null ? PartnerTenantBinding.SOURCE_MANUAL : source);
        binding.setBoundTime(LocalDateTime.now());
        binding.setLocked(1);
        binding.setRemark(remark);
        bindingMapper.insert(binding);

        log.info("租户归属伙伴: tenantId={}, partnerId={}, source={}", tenantId, partnerId, binding.getSource());
        return binding;
    }

    public PartnerTenantBinding getByTenantId(Long tenantId) {
        return bindingMapper.selectByTenantId(tenantId);
    }

    public List<PartnerTenantBinding> listByPartner(Long partnerId) {
        return bindingMapper.selectList(new LambdaQueryWrapper<PartnerTenantBinding>()
                .eq(PartnerTenantBinding::getPartnerId, partnerId)
                .orderByDesc(PartnerTenantBinding::getBoundTime));
    }

    /** 批量取租户名称（伙伴门户展示用；名称在 Portal 层脱敏）。 */
    public Map<Long, String> tenantNames(List<Long> tenantIds) {
        if (tenantIds == null || tenantIds.isEmpty()) {
            return Map.of();
        }
        return tenantMapper.selectBatchIds(tenantIds).stream()
                .collect(Collectors.toMap(SysTenant::getId,
                        t -> t.getTenantName() == null ? "" : t.getTenantName(), (a, b) -> a));
    }
}
