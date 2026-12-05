package cn.aiedge.tenant.mapper;

import cn.aiedge.tenant.model.SysTenantPackage;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SysTenantPackageMapper extends BaseMapper<SysTenantPackage> {

    /** 套餐目录是平台资产（tenant_id=0），租户会话下必须显式忽略租户插件。 */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_tenant_package WHERE deleted = 0 AND status = 1 "
            + "ORDER BY sort_order ASC, id ASC")
    List<SysTenantPackage> selectActiveIgnoreTenant();

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_tenant_package WHERE package_code = #{code} AND deleted = 0")
    SysTenantPackage selectByCodeIgnoreTenant(@Param("code") String code);
}
