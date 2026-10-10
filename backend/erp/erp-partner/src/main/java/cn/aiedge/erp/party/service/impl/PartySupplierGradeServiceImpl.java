package cn.aiedge.erp.party.service.impl;

import cn.aiedge.erp.party.entity.PartySupplierGrade;
import cn.aiedge.erp.party.entity.SupplierGrade;
import cn.aiedge.erp.party.service.PartySupplierGradeService;
import cn.aiedge.erp.party.service.SupplierGradeService;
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
public class PartySupplierGradeServiceImpl
        extends ServiceImpl<cn.aiedge.erp.party.mapper.PartySupplierGradeMapper, PartySupplierGrade>
        implements PartySupplierGradeService {

    private final SupplierGradeService supplierGradeService;

    @Override
    public PartySupplierGrade getCurrentRelation(Long partyId) {
        return this.getOne(
            new LambdaQueryWrapper<PartySupplierGrade>()
                .eq(PartySupplierGrade::getPartyId, partyId)
                .eq(PartySupplierGrade::getStatus, 1)
                .eq(PartySupplierGrade::getDeleted, 0)
                .orderByDesc(PartySupplierGrade::getCreateTime).orderByDesc(PartySupplierGrade::getId)
                .last("LIMIT 1")
        );
    }

    @Override
    public List<PartySupplierGrade> listHistoryRelations(Long partyId) {
        return this.list(
            new LambdaQueryWrapper<PartySupplierGrade>()
                .eq(PartySupplierGrade::getPartyId, partyId)
                .eq(PartySupplierGrade::getDeleted, 0)
                .orderByDesc(PartySupplierGrade::getCreateTime).orderByDesc(PartySupplierGrade::getId)
        );
    }

    @Override
    public Long getCurrentGradeId(Long partyId) {
        PartySupplierGrade relation = getCurrentRelation(partyId);
        return relation != null ? relation.getGradeId() : null;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean setGrade(Long partyId, Long gradeId, Long operatorId, String reason) {
        SupplierGrade grade = supplierGradeService.getById(gradeId);
        if (grade == null) {
            return false;
        }

        PartySupplierGrade current = getCurrentRelation(partyId);
        Long previousGradeId = current != null ? current.getGradeId() : null;
        if (current != null) {
            current.setStatus(0);
            this.updateById(current);
        }

        PartySupplierGrade relation = new PartySupplierGrade();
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
