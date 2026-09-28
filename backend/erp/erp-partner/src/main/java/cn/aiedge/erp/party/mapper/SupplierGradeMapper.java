package cn.aiedge.erp.party.mapper;

import cn.aiedge.erp.party.entity.SupplierGrade;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SupplierGradeMapper extends BaseMapper<SupplierGrade> {

    /** 正在使用该等级的关系行数（删除前的引用保护） */
    @Select("SELECT COUNT(*) FROM biz_party_supplier_grade WHERE grade_id = #{gradeId} AND deleted = 0")
    Long countUsedByGradeId(@Param("gradeId") Long gradeId);
}
