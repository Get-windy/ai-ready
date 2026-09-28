package cn.aiedge.erp.party.service.impl;

import cn.aiedge.erp.party.entity.SupplierGrade;
import cn.aiedge.erp.party.service.SupplierGradeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

@Service
public class SupplierGradeServiceImpl
        extends ServiceImpl<cn.aiedge.erp.party.mapper.SupplierGradeMapper, SupplierGrade>
        implements SupplierGradeService {

    @Override
    public List<SupplierGrade> listActiveGrades() {
        return this.list(
            new LambdaQueryWrapper<SupplierGrade>()
                .eq(SupplierGrade::getStatus, 1)
                .eq(SupplierGrade::getDeleted, 0)
                .orderByAsc(SupplierGrade::getGradeLevel)
                .orderByAsc(SupplierGrade::getSortOrder)
        );
    }

    @Override
    public SupplierGrade getByGradeCode(String gradeCode) {
        return this.getOne(
            new LambdaQueryWrapper<SupplierGrade>()
                .eq(SupplierGrade::getGradeCode, gradeCode)
                .eq(SupplierGrade::getDeleted, 0)
                .last("LIMIT 1")
        );
    }

    @Override
    public boolean checkGradeCodeExists(String gradeCode) {
        return this.count(
            new LambdaQueryWrapper<SupplierGrade>()
                .eq(SupplierGrade::getGradeCode, gradeCode)
                .eq(SupplierGrade::getDeleted, 0)
        ) > 0;
    }

    @Override
    public boolean checkGradeCodeExists(String gradeCode, Long excludeId) {
        return this.count(
            new LambdaQueryWrapper<SupplierGrade>()
                .eq(SupplierGrade::getGradeCode, gradeCode)
                .ne(SupplierGrade::getId, excludeId)
                .eq(SupplierGrade::getDeleted, 0)
        ) > 0;
    }

    @Override
    public SupplierGrade getGradeByScore(BigDecimal score) {
        if (score == null) {
            return null;
        }
        return this.getOne(
            new LambdaQueryWrapper<SupplierGrade>()
                .eq(SupplierGrade::getStatus, 1)
                .eq(SupplierGrade::getDeleted, 0)
                .and(w -> w.isNull(SupplierGrade::getMinScore).or().le(SupplierGrade::getMinScore, score))
                .and(w -> w.isNull(SupplierGrade::getMaxScore).or().ge(SupplierGrade::getMaxScore, score))
                .orderByDesc(SupplierGrade::getGradeLevel)
                .last("LIMIT 1")
        );
    }

    @Override
    public long countUsedByGradeId(Long gradeId) {
        Long used = baseMapper.countUsedByGradeId(gradeId);
        return used == null ? 0L : used;
    }
}
