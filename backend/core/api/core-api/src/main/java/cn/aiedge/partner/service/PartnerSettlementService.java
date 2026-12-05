package cn.aiedge.partner.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.partner.entity.Partner;
import cn.aiedge.partner.entity.PartnerCommission;
import cn.aiedge.partner.entity.PartnerSettlement;
import cn.aiedge.partner.mapper.PartnerCommissionMapper;
import cn.aiedge.partner.mapper.PartnerMapper;
import cn.aiedge.partner.mapper.PartnerSettlementMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 伙伴结算：把「可结算」佣金归集为结算单，确认后付款。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PartnerSettlementService {

    private final PartnerMapper partnerMapper;
    private final PartnerCommissionMapper commissionMapper;
    private final PartnerSettlementMapper settlementMapper;

    @Transactional(rollbackFor = Exception.class)
    public PartnerSettlement create(Long partnerId, LocalDate periodStart, LocalDate periodEnd,
                                    String remark, Long operatorId) {
        if (partnerId == null || periodStart == null || periodEnd == null) {
            throw BusinessException.badRequest("伙伴与结算周期不能为空");
        }
        if (periodEnd.isBefore(periodStart)) {
            throw BusinessException.badRequest("结算周期结束日不能早于开始日");
        }
        Partner partner = partnerMapper.selectById(partnerId);
        if (partner == null || Integer.valueOf(1).equals(partner.getDeleted())) {
            throw BusinessException.notFound("伙伴不存在：" + partnerId);
        }

        LocalDateTime start = periodStart.atStartOfDay();
        LocalDateTime end = periodEnd.plusDays(1).atStartOfDay();
        List<PartnerCommission> commissions = commissionMapper.selectList(
                new LambdaQueryWrapper<PartnerCommission>()
                        .eq(PartnerCommission::getPartnerId, partnerId)
                        .eq(PartnerCommission::getStatus, PartnerCommission.STATUS_SETTLEABLE)
                        .isNull(PartnerCommission::getSettlementId)
                        .ge(PartnerCommission::getCreateTime, start)
                        .lt(PartnerCommission::getCreateTime, end));
        if (commissions.isEmpty()) {
            throw BusinessException.badRequest("该周期没有可结算佣金");
        }
        long total = commissions.stream()
                .mapToLong(c -> c.getCommissionAmount() == null ? 0L : c.getCommissionAmount())
                .sum();
        if (total <= 0) {
            throw BusinessException.badRequest("该周期佣金合计不大于 0，无需结算");
        }
        long min = partner.getMinSettlementAmount() == null ? 0L : partner.getMinSettlementAmount();
        if (min > 0 && total < min) {
            throw BusinessException.badRequest("未达到最低结算额：当前 " + total + " 分，最低 " + min + " 分");
        }

        PartnerSettlement settlement = new PartnerSettlement();
        settlement.setSettlementNo("PS" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        settlement.setPartnerId(partnerId);
        settlement.setPeriodStart(periodStart);
        settlement.setPeriodEnd(periodEnd);
        settlement.setTotalAmount(total);
        settlement.setCommissionCount(commissions.size());
        settlement.setStatus(PartnerSettlement.STATUS_PENDING);
        settlement.setInvoiceStatus("NONE");
        settlement.setRemark(remark);
        settlementMapper.insert(settlement);

        LocalDateTime now = LocalDateTime.now();
        for (PartnerCommission c : commissions) {
            c.setStatus(PartnerCommission.STATUS_SETTLED);
            c.setSettlementId(settlement.getId());
            c.setSettledTime(now);
            commissionMapper.updateById(c);
        }

        log.info("伙伴结算单已创建: partnerId={}, no={}, period={}~{}", partnerId,
                settlement.getSettlementNo(), periodStart, periodEnd);
        return settlement;
    }

    @Transactional(rollbackFor = Exception.class)
    public void confirm(Long settlementId) {
        PartnerSettlement s = require(settlementId);
        if (s.getStatus() == null || s.getStatus() != PartnerSettlement.STATUS_PENDING) {
            throw BusinessException.badRequest("只有待确认的结算单可以确认");
        }
        s.setStatus(PartnerSettlement.STATUS_CONFIRMED);
        settlementMapper.updateById(s);
    }

    @Transactional(rollbackFor = Exception.class)
    public void pay(Long settlementId) {
        PartnerSettlement s = require(settlementId);
        if (s.getStatus() == null || s.getStatus() != PartnerSettlement.STATUS_CONFIRMED) {
            throw BusinessException.badRequest("只有已确认的结算单可以付款");
        }
        s.setStatus(PartnerSettlement.STATUS_PAID);
        s.setPaymentTime(LocalDateTime.now());
        settlementMapper.updateById(s);
    }

    /** 已付款结算单合计（分）。门户工作台用，避免按页累加受单页上限影响。 */
    public long sumPaid(Long partnerId) {
        List<PartnerSettlement> list = settlementMapper.selectList(
                new LambdaQueryWrapper<PartnerSettlement>()
                        .eq(PartnerSettlement::getPartnerId, partnerId)
                        .eq(PartnerSettlement::getStatus, PartnerSettlement.STATUS_PAID));
        return list.stream().mapToLong(s -> s.getTotalAmount() == null ? 0L : s.getTotalAmount()).sum();
    }

    public Page<PartnerSettlement> page(Long partnerId, Integer status, long pageNum, long pageSize) {
        return settlementMapper.selectPage(new Page<>(pageNum, pageSize),
                new LambdaQueryWrapper<PartnerSettlement>()
                        .eq(partnerId != null, PartnerSettlement::getPartnerId, partnerId)
                        .eq(status != null, PartnerSettlement::getStatus, status)
                        .orderByDesc(PartnerSettlement::getCreateTime)
                        .orderByDesc(PartnerSettlement::getId));
    }

    private PartnerSettlement require(Long id) {
        PartnerSettlement s = settlementMapper.selectById(id);
        if (s == null) {
            throw BusinessException.notFound("结算单不存在：" + id);
        }
        return s;
    }
}
