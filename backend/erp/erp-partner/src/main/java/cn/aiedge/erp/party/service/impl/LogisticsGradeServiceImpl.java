package cn.aiedge.erp.party.service.impl;

import cn.aiedge.erp.party.entity.LogisticsGrade;
import cn.aiedge.erp.party.service.LogisticsGradeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

@Service
public class LogisticsGradeServiceImpl
        extends ServiceImpl<cn.aiedge.erp.party.mapper.LogisticsGradeMapper, LogisticsGrade>
        implements LogisticsGradeService {

    @Override
    public List<LogisticsGrade> listActiveGrades() {
        return this.list(
            new LambdaQueryWrapper<LogisticsGrade>()
                .eq(LogisticsGrade::getStatus, 1)
                .eq(LogisticsGrade::getDeleted, 0)
                .orderByAsc(LogisticsGrade::getGradeLevel)
                .orderByAsc(LogisticsGrade::getSortOrder)
        );
    }

    @Override
    public LogisticsGrade getByGradeCode(String gradeCode) {
        return this.getOne(
            new LambdaQueryWrapper<LogisticsGrade>()
                .eq(LogisticsGrade::getGradeCode, gradeCode)
                .eq(LogisticsGrade::getDeleted, 0)
                .last("LIMIT 1")
        );
    }

    @Override
    public boolean checkGradeCodeExists(String gradeCode) {
        return this.count(
            new LambdaQueryWrapper<LogisticsGrade>()
                .eq(LogisticsGrade::getGradeCode, gradeCode)
                .eq(LogisticsGrade::getDeleted, 0)
        ) > 0;
    }

    @Override
    public boolean checkGradeCodeExists(String gradeCode, Long excludeId) {
        return this.count(
            new LambdaQueryWrapper<LogisticsGrade>()
                .eq(LogisticsGrade::getGradeCode, gradeCode)
                .ne(LogisticsGrade::getId, excludeId)
                .eq(LogisticsGrade::getDeleted, 0)
        ) > 0;
    }

    @Override
    public LogisticsGrade getGradeByScore(BigDecimal score) {
        if (score == null) {
            return null;
        }
        return this.getOne(
            new LambdaQueryWrapper<LogisticsGrade>()
                .eq(LogisticsGrade::getStatus, 1)
                .eq(LogisticsGrade::getDeleted, 0)
                .and(w -> w.isNull(LogisticsGrade::getMinScore).or().le(LogisticsGrade::getMinScore, score))
                .and(w -> w.isNull(LogisticsGrade::getMaxScore).or().ge(LogisticsGrade::getMaxScore, score))
                .orderByDesc(LogisticsGrade::getGradeLevel)
                .last("LIMIT 1")
        );
    }

    @Override
    public long countUsedByGradeId(Long gradeId) {
        Long used = baseMapper.countUsedByGradeId(gradeId);
        return used == null ? 0L : used;
    }
}
