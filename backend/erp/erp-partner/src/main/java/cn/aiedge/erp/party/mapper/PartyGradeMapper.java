package cn.aiedge.erp.party.mapper;

import cn.aiedge.erp.party.entity.PartyGrade;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PartyGradeMapper extends BaseMapper<PartyGrade> {

    /** 正在使用该等级的关系行数（按 scope + 等级 id 统计，删除前的引用保护） */
    @Select("SELECT COUNT(*) FROM biz_party_grade_relation "
            + "WHERE grade_id = #{gradeId} AND party_role = #{gradeScope} AND deleted = 0")
    Long countUsedByGradeId(@Param("gradeScope") String gradeScope, @Param("gradeId") Long gradeId);
}
