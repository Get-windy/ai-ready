package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.LogisticsGrade;
import com.baomidou.mybatisplus.extension.service.IService;

import java.math.BigDecimal;
import java.util.List;

/** 物流等级定义服务（{@code biz_logistics_grade}） */
public interface LogisticsGradeService extends IService<LogisticsGrade> {

    List<LogisticsGrade> listActiveGrades();

    LogisticsGrade getByGradeCode(String gradeCode);

    boolean checkGradeCodeExists(String gradeCode);

    boolean checkGradeCodeExists(String gradeCode, Long excludeId);

    /** 按综合评分命中等级 */
    LogisticsGrade getGradeByScore(BigDecimal score);

    long countUsedByGradeId(Long gradeId);
}
