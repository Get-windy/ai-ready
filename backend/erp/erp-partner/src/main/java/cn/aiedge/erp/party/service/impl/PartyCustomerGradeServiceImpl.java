package cn.aiedge.erp.party.service.impl;

import cn.aiedge.erp.party.entity.CustomerGrade;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.entity.PartyCustomerGrade;
import cn.aiedge.erp.party.service.CustomerGradeService;
import cn.aiedge.erp.party.service.PartyCustomerGradeService;
import cn.aiedge.erp.party.service.PartyService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 客户等级关系服务实现（{@code biz_party_customer_grade}）。
 *
 * <p>逻辑与改名前的 {@code PartyGradeRelationServiceImpl} 一致，只是表由
 * {@code biz_party_grade_relation} 换成 {@code biz_party_customer_grade}（V11.542.0 迁移）。
 */
@Slf4j
@Service
public class PartyCustomerGradeServiceImpl
        extends ServiceImpl<cn.aiedge.erp.party.mapper.PartyCustomerGradeMapper, PartyCustomerGrade>
        implements PartyCustomerGradeService {

    @Autowired
    private CustomerGradeService customerGradeService;

    @Autowired
    private PartyService partyService;

    @Override
    public PartyCustomerGrade getCurrentRelation(Long partyId) {
        return this.getOne(
            new LambdaQueryWrapper<PartyCustomerGrade>()
                .eq(PartyCustomerGrade::getPartyId, partyId)
                .eq(PartyCustomerGrade::getStatus, 1)
                .eq(PartyCustomerGrade::getDeleted, 0)
                .orderByDesc(PartyCustomerGrade::getCreateTime).orderByDesc(PartyCustomerGrade::getId)
                .last("LIMIT 1")
        );
    }

    @Override
    public List<PartyCustomerGrade> listHistoryRelations(Long partyId) {
        return this.list(
            new LambdaQueryWrapper<PartyCustomerGrade>()
                .eq(PartyCustomerGrade::getPartyId, partyId)
                .eq(PartyCustomerGrade::getDeleted, 0)
                .orderByDesc(PartyCustomerGrade::getCreateTime).orderByDesc(PartyCustomerGrade::getId)
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean assignDefaultGrade(Long partyId) {
        CustomerGrade defaultGrade = customerGradeService.getDefaultGrade();
        if (defaultGrade == null) {
            return false;
        }

        PartyCustomerGrade relation = new PartyCustomerGrade();
        relation.setPartyId(partyId);
        relation.setGradeId(defaultGrade.getId());
        relation.setGradeCode(defaultGrade.getGradeCode());
        relation.setGradeName(defaultGrade.getGradeName());
        relation.setTotalAmount(BigDecimal.ZERO);
        relation.setTotalOrders(0);
        relation.setObtainTime(LocalDateTime.now());
        relation.setPermanent(true);
        relation.setStatus(1);

        return this.save(relation);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean manualSetGrade(Long partyId, Long gradeId, Long operatorId, String reason) {
        CustomerGrade grade = customerGradeService.getById(gradeId);
        if (grade == null) {
            return false;
        }

        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        Long previousGradeId = currentRelation != null ? currentRelation.getGradeId() : null;

        if (currentRelation != null) {
            currentRelation.setStatus(0);
            this.updateById(currentRelation);
        }

        PartyCustomerGrade newRelation = new PartyCustomerGrade();
        newRelation.setPartyId(partyId);
        newRelation.setGradeId(gradeId);
        newRelation.setGradeCode(grade.getGradeCode());
        newRelation.setGradeName(grade.getGradeName());
        newRelation.setPreviousGradeId(previousGradeId);
        newRelation.setManualAdjust(true);
        newRelation.setAdjustBy(operatorId);
        newRelation.setAdjustReason(reason);
        newRelation.setObtainTime(LocalDateTime.now());
        newRelation.setPermanent(true);
        newRelation.setStatus(1);

        return this.save(newRelation);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean upgradeGrade(Long partyId, Long newGradeId) {
        CustomerGrade newGrade = customerGradeService.getById(newGradeId);
        if (newGrade == null) {
            return false;
        }

        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        Long previousGradeId = currentRelation != null ? currentRelation.getGradeId() : null;

        if (currentRelation != null) {
            currentRelation.setStatus(0);
            this.updateById(currentRelation);
        }

        PartyCustomerGrade newRelation = new PartyCustomerGrade();
        newRelation.setPartyId(partyId);
        newRelation.setGradeId(newGradeId);
        newRelation.setGradeCode(newGrade.getGradeCode());
        newRelation.setGradeName(newGrade.getGradeName());
        newRelation.setPreviousGradeId(previousGradeId);
        newRelation.setUpgradeTime(LocalDateTime.now());
        newRelation.setObtainTime(LocalDateTime.now());
        newRelation.setPermanent(true);
        newRelation.setStatus(1);

        return this.save(newRelation);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean downgradeGrade(Long partyId, Long newGradeId, String reason) {
        CustomerGrade newGrade = customerGradeService.getById(newGradeId);
        if (newGrade == null) {
            return false;
        }

        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        Long previousGradeId = currentRelation != null ? currentRelation.getGradeId() : null;

        if (currentRelation != null) {
            currentRelation.setStatus(0);
            this.updateById(currentRelation);
        }

        PartyCustomerGrade newRelation = new PartyCustomerGrade();
        newRelation.setPartyId(partyId);
        newRelation.setGradeId(newGradeId);
        newRelation.setGradeCode(newGrade.getGradeCode());
        newRelation.setGradeName(newGrade.getGradeName());
        newRelation.setPreviousGradeId(previousGradeId);
        newRelation.setDowngradeTime(LocalDateTime.now());
        newRelation.setDowngradeReason(reason);
        newRelation.setObtainTime(LocalDateTime.now());
        newRelation.setPermanent(true);
        newRelation.setStatus(1);

        return this.save(newRelation);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean checkAndUpdateGrade(Long partyId) {
        Party party = partyService.getById(partyId);
        if (party == null) {
            return false;
        }

        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        BigDecimal totalAmount = currentRelation != null ? currentRelation.getTotalAmount() : BigDecimal.ZERO;

        CustomerGrade targetGrade = customerGradeService.getGradeByAmount(totalAmount);
        if (targetGrade == null) {
            return false;
        }

        Long currentGradeId = currentRelation != null ? currentRelation.getGradeId() : null;
        if (targetGrade.getId().equals(currentGradeId)) {
            return true;
        }

        if (currentGradeId == null) {
            return upgradeGrade(partyId, targetGrade.getId());
        }

        CustomerGrade currentGrade = customerGradeService.getById(currentGradeId);
        if (currentGrade == null) {
            return false;
        }

        if (targetGrade.getGradeLevel() > currentGrade.getGradeLevel()) {
            return upgradeGrade(partyId, targetGrade.getId());
        } else if (targetGrade.getGradeLevel() < currentGrade.getGradeLevel()) {
            return downgradeGrade(partyId, targetGrade.getId(), "消费金额不满足当前等级要求");
        }

        return true;
    }

    @Override
    public void batchCheckAndUpdateGrades() {
        List<PartyCustomerGrade> relations = this.list(
            new LambdaQueryWrapper<PartyCustomerGrade>()
                .eq(PartyCustomerGrade::getStatus, 1)
                .eq(PartyCustomerGrade::getDeleted, 0)
        );

        for (PartyCustomerGrade relation : relations) {
            try {
                checkAndUpdateGrade(relation.getPartyId());
            } catch (Exception e) {
                log.error("批量检查更新等级失败, partyId={}", relation.getPartyId(), e);
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateTotalAmount(Long partyId, BigDecimal amount) {
        PartyCustomerGrade relation = getCurrentRelation(partyId);
        if (relation == null) {
            return false;
        }

        BigDecimal base = relation.getTotalAmount() != null ? relation.getTotalAmount() : BigDecimal.ZERO;
        relation.setTotalAmount(base.add(amount));
        return this.updateById(relation);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateTotalOrders(Long partyId, Integer orders) {
        PartyCustomerGrade relation = getCurrentRelation(partyId);
        if (relation == null) {
            return false;
        }

        int base = relation.getTotalOrders() != null ? relation.getTotalOrders() : 0;
        relation.setTotalOrders(base + orders);
        return this.updateById(relation);
    }

    @Override
    public Long getCurrentGradeId(Long partyId) {
        PartyCustomerGrade relation = getCurrentRelation(partyId);
        return relation != null ? relation.getGradeId() : null;
    }

    @Override
    public String getCurrentGradeName(Long partyId) {
        PartyCustomerGrade relation = getCurrentRelation(partyId);
        return relation != null ? relation.getGradeName() : null;
    }

    @Override
    public boolean canUpgrade(Long partyId) {
        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        if (currentRelation == null) {
            return false;
        }

        CustomerGrade nextGrade = customerGradeService.getNextGrade(currentRelation.getGradeId());
        if (nextGrade == null) {
            return false;
        }

        return currentRelation.getTotalAmount().compareTo(nextGrade.getMinAmount()) >= 0;
    }

    @Override
    public boolean shouldDowngrade(Long partyId) {
        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        if (currentRelation == null) {
            return false;
        }

        CustomerGrade currentGrade = customerGradeService.getById(currentRelation.getGradeId());
        if (currentGrade == null || currentGrade.getMaxAmount() == null) {
            return false;
        }

        return currentRelation.getTotalAmount().compareTo(currentGrade.getMaxAmount()) < 0;
    }

    @Override
    public Long getNextGradeId(Long partyId) {
        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        if (currentRelation == null) {
            return null;
        }

        CustomerGrade nextGrade = customerGradeService.getNextGrade(currentRelation.getGradeId());
        return nextGrade != null ? nextGrade.getId() : null;
    }

    @Override
    public Integer getUpgradeProgress(Long partyId) {
        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        if (currentRelation == null) {
            return 0;
        }

        CustomerGrade nextGrade = customerGradeService.getNextGrade(currentRelation.getGradeId());
        if (nextGrade == null || nextGrade.getMinAmount() == null) {
            return 100;
        }

        BigDecimal currentAmount = currentRelation.getTotalAmount();
        BigDecimal targetAmount = nextGrade.getMinAmount();

        if (currentAmount.compareTo(targetAmount) >= 0) {
            return 100;
        }

        return currentAmount.multiply(BigDecimal.valueOf(100))
            .divide(targetAmount, 0, RoundingMode.HALF_UP)
            .intValue();
    }

    @Override
    public BigDecimal getAmountToNextGrade(Long partyId) {
        PartyCustomerGrade currentRelation = getCurrentRelation(partyId);
        if (currentRelation == null) {
            return BigDecimal.ZERO;
        }

        return customerGradeService.calculateAmountToNextGrade(
            currentRelation.getGradeId(),
            currentRelation.getTotalAmount()
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean extendGradeExpireTime(Long partyId, Integer days) {
        PartyCustomerGrade relation = getCurrentRelation(partyId);
        if (relation == null) {
            return false;
        }

        LocalDateTime currentExpireTime = relation.getExpireTime();
        if (currentExpireTime == null) {
            currentExpireTime = LocalDateTime.now();
        }

        relation.setExpireTime(currentExpireTime.plusDays(days));
        return this.updateById(relation);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean cancelManualAdjust(Long partyId) {
        PartyCustomerGrade relation = getCurrentRelation(partyId);
        if (relation == null || !Boolean.TRUE.equals(relation.getManualAdjust())) {
            return false;
        }

        relation.setManualAdjust(false);
        relation.setAdjustBy(null);
        relation.setAdjustReason(null);
        return this.updateById(relation);
    }
}
