package cn.aiedge.tenant.mapper;

import cn.aiedge.tenant.model.ProfessionalService;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ProfessionalServiceMapper extends BaseMapper<ProfessionalService> {

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_professional_service WHERE deleted = 0 AND status = 1 "
            + "ORDER BY sort_order ASC, id ASC")
    List<ProfessionalService> selectActiveIgnoreTenant();

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_professional_service WHERE deleted = 0 "
            + "ORDER BY sort_order ASC, id ASC")
    List<ProfessionalService> selectAllIgnoreTenant();

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_professional_service WHERE id = #{id} AND deleted = 0")
    ProfessionalService selectByIdIgnoreTenant(@Param("id") Long id);
}
