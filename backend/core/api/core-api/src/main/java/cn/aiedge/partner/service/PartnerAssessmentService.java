package cn.aiedge.partner.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.partner.entity.Partner;
import cn.aiedge.partner.entity.PartnerAssessment;
import cn.aiedge.partner.entity.PartnerTenantBinding;
import cn.aiedge.partner.mapper.PartnerAssessmentMapper;
import cn.aiedge.partner.mapper.PartnerMapper;
import cn.aiedge.partner.mapper.PartnerTenantBindingMapper;
import cn.aiedge.tenant.mapper.TenantPlanOrderMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 伙伴季度考核：目标由平台设定，实际值按绑定租户与实收自动汇总。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PartnerAssessmentService {

    private final PartnerMapper partnerMapper;
    private final PartnerAssessmentMapper assessmentMapper;
    private final PartnerTenantBindingMapper bindingMapper;
    private final TenantMapper tenantMapper;
    private final TenantPlanOrderMapper planOrderMapper;

    public Page<PartnerAssessment> page(Long partnerId, String period, long pageNum, long pageSize) {
        return assessmentMapper.selectPage(new Page<>(pageNum, pageSize),
                new LambdaQueryWrapper<PartnerAssessment>()
                        .eq(partnerId != null, PartnerAssessment::getPartnerId, partnerId)
                        .eq(period != null && !period.isBlank(), PartnerAssessment::getPeriod, period)
                        .orderByDesc(PartnerAssessment::getPeriodStart)
                        .orderByDesc(PartnerAssessment::getId));
    }

    /**
     * 新建 / 更新考核目标。同一伙伴同一周期只保留一条。
     */
    @Transactional(rollbackFor = Exception.class)
    public PartnerAssessment save(PartnerAssessment input) {
        if (input == null || input.getPartnerId() == null) {
            throw BusinessException.badRequest("伙伴不能为空");
        }
        if (input.getPeriod() == null || input.getPeriod().isBlank()
                || input.getPeriodStart() == null || input.getPeriodEnd() == null) {
            throw BusinessException.badRequest("考核周期与起止日期不能为空");
        }
        Partner partner = partnerMapper.selectById(input.getPartnerId());
        if (partner == null || Integer.valueOf(1).equals(partner.getDeleted())) {
            throw BusinessException.notFound("伙伴不存在：" + input.getPartnerId());
        }

        PartnerAssessment existing = assessmentMapper.selectOne(
                new LambdaQueryWrapper<PartnerAssessment>()
                        .eq(PartnerAssessment::getPartnerId, input.getPartnerId())
                        .eq(PartnerAssessment::getPeriod, input.getPeriod())
                        .last("LIMIT 1"));
        PartnerAssessment target = existing == null ? new PartnerAssessment() : existing;
        target.setPartnerId(input.getPartnerId());
        target.setPeriod(input.getPeriod());
        target.setPeriodStart(input.getPeriodStart());
        target.setPeriodEnd(input.getPeriodEnd());
        target.setTargetTenants(input.getTargetTenants() == null ? 0 : input.getTargetTenants());
        target.setTargetRevenue(input.getTargetRevenue() == null ? 0L : input.getTargetRevenue());
        target.setRemark(input.getRemark());
        if (existing == null) {
            target.setActualTenants(0);
            target.setActualRevenue(0L);
            target.setScore(BigDecimal.ZERO);
            target.setResult(PartnerAssessment.RESULT_PENDING);
            assessmentMapper.insert(target);
        } else {
            assessmentMapper.updateById(target);
        }
        return refresh(target.getId());
    }

    /** 按绑定租户与已支付档位订单重算实际值、得分与结论。 */
    @Transactional(rollbackFor = Exception.class)
    public PartnerAssessment refresh(Long assessmentId) {
        PartnerAssessment a = assessmentMapper.selectById(assessmentId);
        if (a == null) {
            throw BusinessException.notFound("考核记录不存在：" + assessmentId);
        }

        List<Long> tenantIds = bindingMapper.selectList(
                        new LambdaQueryWrapper<PartnerTenantBinding>()
                                .eq(PartnerTenantBinding::getPartnerId, a.getPartnerId()))
                .stream().map(PartnerTenantBinding::getTenantId).distinct().collect(Collectors.toList());

        LocalDateTime start = a.getPeriodStart().atStartOfDay();
        LocalDateTime end = a.getPeriodEnd().plusDays(1).atStartOfDay();

        int actualTenants = 0;
        long actualRevenue = 0L;
        if (!tenantIds.isEmpty()) {
            List<SysTenant> tenants = tenantMapper.selectBatchIds(tenantIds);
            actualTenants = (int) tenants.stream()
                    .filter(t -> t.getCreateTime() != null
                            && !t.getCreateTime().isBefore(start)
                            && t.getCreateTime().isBefore(end))
                    .count();
            for (Long tenantId : tenantIds) {
                Long amount = planOrderMapper.sumPaidPlanAmountIgnoreTenant(tenantId, start, end);
                actualRevenue += amount == null ? 0L : amount;
            }
        }

        a.setActualTenants(actualTenants);
        a.setActualRevenue(actualRevenue);
        a.setScore(calculateScore(a.getTargetTenants(), actualTenants,
                a.getTargetRevenue(), actualRevenue));
        a.setResult(decide(a.getScore(), a.getTargetTenants(), a.getTargetRevenue()));
        assessmentMapper.updateById(a);
        return a;
    }

    private static BigDecimal calculateScore(Integer targetTenants, int actualTenants,
                                             Long targetRevenue, long actualRevenue) {
        boolean hasTenantTarget = targetTenants != null && targetTenants > 0;
        boolean hasRevenueTarget = targetRevenue != null && targetRevenue > 0;
        if (!hasTenantTarget && !hasRevenueTarget) {
            return BigDecimal.ZERO;
        }
        BigDecimal score = BigDecimal.ZERO;
        if (hasTenantTarget) {
            BigDecimal ratio = BigDecimal.valueOf(actualTenants)
                    .divide(BigDecimal.valueOf(targetTenants), 4, RoundingMode.HALF_UP);
            score = score.add(ratio.multiply(BigDecimal.valueOf(50)));
        }
        if (hasRevenueTarget) {
            BigDecimal ratio = BigDecimal.valueOf(actualRevenue)
                    .divide(BigDecimal.valueOf(targetRevenue), 4, RoundingMode.HALF_UP);
            score = score.add(ratio.multiply(BigDecimal.valueOf(50)));
        }
        if (!hasTenantTarget || !hasRevenueTarget) {
            // 只有一个目标时按该目标折算到百分制
            score = score.multiply(BigDecimal.valueOf(2));
        }
        return score.min(BigDecimal.valueOf(150)).setScale(2, RoundingMode.HALF_UP);
    }

    private static String decide(BigDecimal score, Integer targetTenants, Long targetRevenue) {
        boolean hasTarget = (targetTenants != null && targetTenants > 0)
                || (targetRevenue != null && targetRevenue > 0);
        if (!hasTarget) {
            return PartnerAssessment.RESULT_PENDING;
        }
        if (score.compareTo(BigDecimal.valueOf(100)) >= 0) {
            return PartnerAssessment.RESULT_PASS;
        }
        if (score.compareTo(BigDecimal.valueOf(70)) >= 0) {
            return PartnerAssessment.RESULT_WATCH;
        }
        return PartnerAssessment.RESULT_TERMINATE;
    }
}
