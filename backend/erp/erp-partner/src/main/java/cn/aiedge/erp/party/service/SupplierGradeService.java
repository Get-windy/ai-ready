package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.SupplierGrade;
import com.baomidou.mybatisplus.extension.service.IService;

import java.math.BigDecimal;
import java.util.List;

/** 供应商等级定义服务（{@code biz_supplier_grade}） */
public interface SupplierGradeService extends IService<SupplierGrade> {

    /** 启用中的等级（按级别升序） */
    List<SupplierGrade> listActiveGrades();

    /** 按编码查（未删） */
    SupplierGrade getByGradeCode(String gradeCode);

    boolean checkGradeCodeExists(String gradeCode);

    boolean checkGradeCodeExists(String gradeCode, Long excludeId);

    /** 按综合评分命中等级（min_score <= score <= max_score，取级别最高的一条） */
    SupplierGrade getGradeByScore(BigDecimal score);

    /** 正在使用该等级的关系行数（删除前的引用保护） */
    long countUsedByGradeId(Long gradeId);
}
