package cn.aiedge.base.mapper;

import cn.aiedge.base.entity.SysRoleBillType;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 角色-单据类型权限 Mapper
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface SysRoleBillTypeMapper extends BaseMapper<SysRoleBillType> {

    /**
     * 按角色读取单据类型授权（**跨租户**：忽略租户隔离）。
     *
     * <p>只用于**平台侧**的租户生命周期流程（如
     * {@code TenantRoleInitializer#copyBillTypes} 读系统租户的模板角色）——
     * 那时候会话租户是平台(1)、目标角色在客户租户(N)，普通查询会被租户拦截器
     * 收敛到会话租户上，一行都读不到 ⇒ 复制出来为空。
     * 业务查询请照常走 {@code LambdaQueryWrapper} 让隔离自动生效。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM sys_role_bill_type WHERE role_id = #{roleId}")
    List<SysRoleBillType> selectByRoleIdIgnoreTenant(@Param("roleId") Long roleId);
}
