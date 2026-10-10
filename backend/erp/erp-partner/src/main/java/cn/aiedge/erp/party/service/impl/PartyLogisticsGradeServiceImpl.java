package cn.aiedge.erp.party.service.impl;

import cn.aiedge.erp.party.entity.LogisticsGrade;
import cn.aiedge.erp.party.entity.PartyLogisticsGrade;
import cn.aiedge.erp.party.service.LogisticsGradeService;
import cn.aiedge.erp.party.service.PartyLogisticsGradeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PartyLogisticsGradeServiceImpl
        extends ServiceImpl<cn.aiedge.erp.party.mapper.PartyLogisticsGradeMapper, PartyLogisticsGrade>
        implements PartyLogisticsGradeService {

    private final LogisticsGradeService logisticsGradeService;

    @Override
    public PartyLogisticsGrade getCurrentRelation(Long partyId) {
        return this.getOne(
            new LambdaQueryWrapper<PartyLogisticsGrade>()
                .eq(PartyLogisticsGrade::getPartyId, partyId)
                .eq(PartyLogisticsGrade::getStatus, 1)
                .eq(PartyLogisticsGrade::getDeleted, 0)
                .orderByDesc(PartyLogisticsGrade::getCreateTime).orderByDesc(PartyLogisticsGrade::getId)
                .last("LIMIT 1")
        );
    }

    @Override
    public List<PartyLogisticsGrade> listHistoryRelations(Long partyId) {
        return this.list(
            new LambdaQueryWrapper<PartyLogisticsGrade>()
                .eq(PartyLogisticsGrade::getPartyId, partyId)
                .eq(PartyLogisticsGrade::getDeleted, 0)
                .orderByDesc(PartyLogisticsGrade::getCreateTime).orderByDesc(PartyLogisticsGrade::getId)
        );
    }

    @Override
    public Long getCurrentGradeId(Long partyId) {
        PartyLogisticsGrade relation = getCurrentRelation(partyId);
        return relation != null ? relation.getGradeId() : null;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean setGrade(Long partyId, Long gradeId, Long operatorId, String reason) {
        LogisticsGrade grade = logisticsGradeService.getById(gradeId);
        if (grade == null) {
            return false;
        }

        PartyLogisticsGrade current = getCurrentRelation(partyId);
        Long previousGradeId = current != null ? current.getGradeId() : null;
        if (current != null) {
            current.setStatus(0);
            this.updateById(current);
        }

        PartyLogisticsGrade relation = new PartyLogisticsGrade();
        relation.setPartyId(partyId);
        relation.setGradeId(gradeId);
        relation.setGradeCode(grade.getGradeCode());
        relation.setGradeName(grade.getGradeName());
        relation.setPreviousGradeId(previousGradeId);
        relation.setManualAdjust(true);
        relation.setAdjustBy(operatorId);
        relation.setAdjustReason(reason);
        relation.setObtainTime(LocalDateTime.now());
        relation.setTotalAmount(BigDecimal.ZERO);
        relation.setTotalOrders(0);
        relation.setPermanent(true);
        relation.setStatus(1);

        return this.save(relation);
    }
}
