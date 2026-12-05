package cn.aiedge.tenant.mapper;

import cn.aiedge.tenant.model.TenantPlanOrder;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TenantPlanOrderMapper extends BaseMapper<TenantPlanOrder> {

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM tenant_plan_order WHERE deleted = 0 AND status = 0 ORDER BY create_time DESC")
    List<TenantPlanOrder> selectPendingIgnoreTenant();

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM tenant_plan_order WHERE id = #{id} AND deleted = 0")
    TenantPlanOrder selectByIdIgnoreTenant(@Param("id") Long id);
}
