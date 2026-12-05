package cn.aiedge.partner.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.partner.entity.Partner;
import cn.aiedge.partner.entity.PartnerCommission;
import cn.aiedge.partner.entity.PartnerRule;
import cn.aiedge.partner.entity.PartnerTenantBinding;
import cn.aiedge.partner.mapper.PartnerCommissionMapper;
import cn.aiedge.partner.mapper.PartnerMapper;
import cn.aiedge.partner.mapper.PartnerRuleMapper;
import cn.aiedge.partner.mapper.PartnerTenantBindingMapper;
import cn.aiedge.tenant.model.TenantPlanOrder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 伙伴佣金台账：按实际到账生成，退款自动冲回。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PartnerCommissionService {

    private static final BigDecimal DEFAULT_FIRST_YEAR_RATE = new BigDecimal("0.5000");
    private static final BigDecimal DEFAULT_RENEWAL_RATE = new BigDecimal("0.1000");

    private final PartnerMapper partnerMapper;
    private final PartnerRuleMapper partnerRuleMapper;
    private final PartnerTenantBindingMapper bindingMapper;
    private final PartnerCommissionMapper commissionMapper;
    private final TenantMapper tenantMapper;

    /**
     * 档位订单确认收款后生成佣金（幂等）。
     *
     * <p>只对 {@code PLAN} 订单、金额大于 0 的实收生成；SEAT（追加席位）与 GRANT（平台赠送）
     * 首版不分佣。退款由 {@link #reverseForOrder(Long, String)} 冲回。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void recordPlanOrderPaid(TenantPlanOrder order) {
        if (order == null || order.getId() == null
                || !"PLAN".equalsIgnoreCase(order.getOrderType())
                || !Integer.valueOf(1).equals(order.getStatus())
                || order.getPrice() == null || order.getPrice() <= 0) {
            return;
        }
        // 首版只对「档位租金」分佣：订单价里可能含年中追加的操作员席位，
        // 用 basePrice（档位基础价）作为计费基数；老数据无 basePrice 时回退整单价。
        long grossBase = order.getBasePrice() != null && order.getBasePrice() > 0
                ? order.getBasePrice() : order.getPrice();
        if (grossBase <= 0) {
            return;
        }

        PartnerTenantBinding binding = bindingMapper.selectByTenantId(order.getTenantId());
        if (binding == null) {
            return;
        }
        Partner partner = partnerMapper.selectById(binding.getPartnerId());
        if (partner == null || Integer.valueOf(1).equals(partner.getDeleted())) {
            return;
        }
        if (!Integer.valueOf(Partner.STATUS_COOPERATING).equals(partner.getCooperationStatus())) {
            // 合作终止/观察期：不再产生新佣金（含续费），与合同口径一致
            log.info("伙伴非合作状态，跳过佣金: partnerId={}, orderNo={}, status={}",
                    partner.getId(), order.getOrderNo(), partner.getCooperationStatus());
            return;
        }

        LocalDate bizDate = order.getConfirmedTime() == null
                ? LocalDate.now() : order.getConfirmedTime().toLocalDate();
        if (partner.getContractEnd() != null && partner.getContractEnd().isBefore(bizDate)) {
            log.info("伙伴合同已到期，跳过佣金: partnerId={}, orderNo={}, contractEnd={}",
                    partner.getId(), order.getOrderNo(), partner.getContractEnd());
            return;
        }

        List<PartnerCommission> existing = commissionMapper.selectByOrderId(order.getId());
        if (!existing.isEmpty()) {
            return;
        }

        boolean firstYear = Integer.valueOf(1).equals(order.getFirstYear());
        PartnerRule rule = partnerRuleMapper.selectEffective(partner.getId(), bizDate);
        BigDecimal rate = rule == null
                ? (firstYear ? DEFAULT_FIRST_YEAR_RATE : DEFAULT_RENEWAL_RATE)
                : (firstYear ? rule.getFirstYearRate() : rule.getRenewalRate());
        if (rate == null) {
            rate = firstYear ? DEFAULT_FIRST_YEAR_RATE : DEFAULT_RENEWAL_RATE;
        }

        // 平台按伙伴合同选择基数口径：含税实收 / 不含税实收（含税 ÷ (1 + 税率)）。
        String baseMode = PartnerAdminService.normalizeBaseMode(partner.getCommissionBaseMode());
        long baseAmount = grossBase;
        if (Partner.BASE_MODE_EXCLUSIVE.equals(baseMode)) {
            BigDecimal taxRate = partner.getTaxRate();
            if (taxRate == null || taxRate.compareTo(BigDecimal.ZERO) <= 0) {
                taxRate = new BigDecimal("0.0600");
            }
            baseAmount = BigDecimal.valueOf(grossBase)
                    .divide(BigDecimal.ONE.add(taxRate), 0, RoundingMode.HALF_UP)
                    .longValue();
        }

        long amount = BigDecimal.valueOf(baseAmount)
                .multiply(rate)
                .setScale(0, RoundingMode.HALF_UP)
                .longValue();

        SysTenant tenant = tenantMapper.selectById(order.getTenantId());

        PartnerCommission c = new PartnerCommission();
        c.setPartnerId(partner.getId());
        c.setTenantId(order.getTenantId());
        c.setTenantName(tenant == null ? null : tenant.getTenantName());
        c.setOrderId(order.getId());
        c.setOrderNo(order.getOrderNo());
        c.setCommissionType(firstYear ? PartnerCommission.TYPE_FIRST_YEAR : PartnerCommission.TYPE_RENEWAL);
        c.setBaseAmount(baseAmount);
        c.setBaseMode(baseMode);
        c.setRate(rate);
        c.setCommissionAmount(amount);
        c.setStatus(PartnerCommission.STATUS_PENDING);
        c.setRemark(firstYear ? "首年档位租金" : "续费档位租金");
        commissionMapper.insert(c);

        log.info("伙伴佣金已生成: partnerId={}, tenantId={}, orderNo={}, type={}, base={}, rate={}, amount={}",
                partner.getId(), order.getTenantId(), order.getOrderNo(), c.getCommissionType(),
                c.getBaseAmount(), rate, amount);
    }

    /**
     * 退款冲回。
     *
     * <p>未结算（待审核/可结算）的置「已冲回」；已结算的追加一条负数冲抵行，
     * 在下一期结算中抵扣 —— 已付出的钱无法回滚，只能用负项轧差。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void reverseForOrder(Long orderId, String reason) {
        if (orderId == null) {
            return;
        }
        List<PartnerCommission> commissions = commissionMapper.selectByOrderId(orderId);
        if (commissions.isEmpty()) {
            return;
        }
        Long reversalExists = commissionMapper.selectCount(new LambdaQueryWrapper<PartnerCommission>()
                .eq(PartnerCommission::getOrderId, orderId)
                .eq(PartnerCommission::getCommissionType, PartnerCommission.TYPE_REVERSAL));
        if (reversalExists != null && reversalExists > 0) {
            return;
        }

        for (PartnerCommission c : commissions) {
            if (c.getStatus() != null
                    && (c.getStatus() == PartnerCommission.STATUS_REVERSED
                        || c.getStatus() == PartnerCommission.STATUS_REJECTED)) {
                continue;
            }
            boolean settled = c.getStatus() != null && c.getStatus() == PartnerCommission.STATUS_SETTLED;
            if (settled) {
                PartnerCommission reversal = new PartnerCommission();
                reversal.setPartnerId(c.getPartnerId());
                reversal.setTenantId(c.getTenantId());
                reversal.setTenantName(c.getTenantName());
                reversal.setOrderId(c.getOrderId());
                reversal.setOrderNo(c.getOrderNo());
                reversal.setCommissionType(PartnerCommission.TYPE_REVERSAL);
                reversal.setBaseAmount(c.getBaseAmount());
                reversal.setBaseMode(c.getBaseMode());
                reversal.setRate(c.getRate());
                reversal.setCommissionAmount(c.getCommissionAmount() == null
                        ? 0L : -c.getCommissionAmount());
                reversal.setStatus(PartnerCommission.STATUS_SETTLEABLE);
                reversal.setRemark(reason == null || reason.isBlank() ? "退款冲回" : reason);
                commissionMapper.insert(reversal);
            }
            c.setStatus(PartnerCommission.STATUS_REVERSED);
            c.setRemark((c.getRemark() == null ? "" : c.getRemark() + "；")
                    + (reason == null || reason.isBlank() ? "退款冲回" : reason));
            commissionMapper.updateById(c);
        }
        log.info("伙伴佣金已冲回: orderId={}", orderId);
    }

    /** 平台佣金审核：通过 → 可结算；驳回 → 已驳回。 */
    @Transactional(rollbackFor = Exception.class)
    public PartnerCommission audit(Long commissionId, boolean approved, String remark) {
        PartnerCommission c = commissionMapper.selectById(commissionId);
        if (c == null) {
            throw BusinessException.notFound("佣金记录不存在：" + commissionId);
        }
        if (c.getStatus() == null || c.getStatus() != PartnerCommission.STATUS_PENDING) {
            throw BusinessException.badRequest("只有待审核的佣金可以审核");
        }
        c.setStatus(approved ? PartnerCommission.STATUS_SETTLEABLE : PartnerCommission.STATUS_REJECTED);
        if (remark != null && !remark.isBlank()) {
            c.setRemark((c.getRemark() == null ? "" : c.getRemark() + "；") + remark);
        }
        commissionMapper.updateById(c);
        return c;
    }

    public Page<PartnerCommission> page(Long partnerId, Integer status, String commissionType,
                                        long pageNum, long pageSize) {
        LambdaQueryWrapper<PartnerCommission> wrapper = new LambdaQueryWrapper<PartnerCommission>()
                .eq(partnerId != null, PartnerCommission::getPartnerId, partnerId)
                .eq(status != null, PartnerCommission::getStatus, status)
                .eq(commissionType != null && !commissionType.isBlank(),
                        PartnerCommission::getCommissionType, commissionType)
                .orderByDesc(PartnerCommission::getCreateTime)
                .orderByDesc(PartnerCommission::getId);
        return commissionMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
    }

    /** 伙伴的佣金汇总（门户工作台）。 */
    public long sumByType(Long partnerId, String type, LocalDateTime from, LocalDateTime to) {
        List<PartnerCommission> list = commissionMapper.selectList(
                new LambdaQueryWrapper<PartnerCommission>()
                        .eq(PartnerCommission::getPartnerId, partnerId)
                        .eq(PartnerCommission::getCommissionType, type)
                        // 已冲回的原佣金不能再计入收入；负数冲回行属于 REVERSAL，不会进本条统计
                        .notIn(PartnerCommission::getStatus,
                                PartnerCommission.STATUS_REVERSED, PartnerCommission.STATUS_REJECTED)
                        .ge(from != null, PartnerCommission::getCreateTime, from)
                        .lt(to != null, PartnerCommission::getCreateTime, to));
        return list.stream()
                .mapToLong(c -> c.getCommissionAmount() == null ? 0L : c.getCommissionAmount())
                .sum();
    }

    public long sumUnsettled(Long partnerId) {
        Long value = commissionMapper.sumUnsettled(partnerId);
        return value == null ? 0L : value;
    }
}
