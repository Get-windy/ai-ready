package cn.aiedge.tenant.mapper;

import cn.aiedge.tenant.model.TenantServiceOrder;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TenantServiceOrderMapper extends BaseMapper<TenantServiceOrder> {

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM tenant_service_order WHERE id = #{id} AND deleted = 0")
    TenantServiceOrder selectByIdIgnoreTenant(@Param("id") Long id);

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM tenant_service_order WHERE status = 0 AND deleted = 0 "
            + "ORDER BY create_time DESC")
    List<TenantServiceOrder> selectPendingIgnoreTenant();
}
