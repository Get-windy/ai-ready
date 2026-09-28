package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.PartyGrade;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 「其他类型」往来单位等级定义服务（{@code biz_party_grade}，混用表）。
 *
 * <p>一切读写都必须带 {@code gradeScope}（值域同 {@code party.roles}）——
 * 同一张表里混着多种类型，不带 scope 就会串类型。
 */
public interface PartyGradeService extends IService<PartyGrade> {

    /** 某类型下启用中的等级 */
    List<PartyGrade> listActiveGrades(String gradeScope);

    /** 某类型下按编码查（未删） */
    PartyGrade getByGradeCode(String gradeScope, String gradeCode);

    boolean checkGradeCodeExists(String gradeScope, String gradeCode);

    boolean checkGradeCodeExists(String gradeScope, String gradeCode, Long excludeId);

    /** 某类型下正在使用该等级的关系行数（删除前的引用保护） */
    long countUsedByGradeId(String gradeScope, Long gradeId);
}
