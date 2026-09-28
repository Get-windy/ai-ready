package cn.aiedge.erp.party.service.impl;

import cn.aiedge.erp.party.entity.PartyGrade;
import cn.aiedge.erp.party.service.PartyGradeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class PartyGradeServiceImpl
        extends ServiceImpl<cn.aiedge.erp.party.mapper.PartyGradeMapper, PartyGrade>
        implements PartyGradeService {

    @Override
    public List<PartyGrade> listActiveGrades(String gradeScope) {
        return this.list(
            new LambdaQueryWrapper<PartyGrade>()
                .eq(PartyGrade::getGradeScope, gradeScope)
                .eq(PartyGrade::getStatus, 1)
                .eq(PartyGrade::getDeleted, 0)
                .orderByAsc(PartyGrade::getGradeLevel)
                .orderByAsc(PartyGrade::getSortOrder)
        );
    }

    @Override
    public PartyGrade getByGradeCode(String gradeScope, String gradeCode) {
        return this.getOne(
            new LambdaQueryWrapper<PartyGrade>()
                .eq(PartyGrade::getGradeScope, gradeScope)
                .eq(PartyGrade::getGradeCode, gradeCode)
                .eq(PartyGrade::getDeleted, 0)
                .last("LIMIT 1")
        );
    }

    @Override
    public boolean checkGradeCodeExists(String gradeScope, String gradeCode) {
        return this.count(
            new LambdaQueryWrapper<PartyGrade>()
                .eq(PartyGrade::getGradeScope, gradeScope)
                .eq(PartyGrade::getGradeCode, gradeCode)
                .eq(PartyGrade::getDeleted, 0)
        ) > 0;
    }

    @Override
    public boolean checkGradeCodeExists(String gradeScope, String gradeCode, Long excludeId) {
        return this.count(
            new LambdaQueryWrapper<PartyGrade>()
                .eq(PartyGrade::getGradeScope, gradeScope)
                .eq(PartyGrade::getGradeCode, gradeCode)
                .ne(PartyGrade::getId, excludeId)
                .eq(PartyGrade::getDeleted, 0)
        ) > 0;
    }

    @Override
    public long countUsedByGradeId(String gradeScope, Long gradeId) {
        Long used = baseMapper.countUsedByGradeId(gradeScope, gradeId);
        return used == null ? 0L : used;
    }
}
