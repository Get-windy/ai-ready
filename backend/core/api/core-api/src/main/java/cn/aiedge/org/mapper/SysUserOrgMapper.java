package cn.aiedge.org.mapper;

import cn.aiedge.org.entity.SysUserOrg;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 用户组织授权 Mapper（{@code sys_user_org}）。
 *
 * <p>表带 {@code tenant_id} ⇒ 手写 @Select 也会被租户拦截器补上 tenant 条件；
 * 因此这里不手写 tenant 条件（红线：绝不跨租户）。</p>
 */
@Mapper
public interface SysUserOrgMapper extends BaseMapper<SysUserOrg> {

    /**
     * 某组织已绑定的用户数（删除组织前的引用保护）。
     */
    @Select("SELECT COUNT(*) FROM sys_user_org WHERE org_id = #{orgId} AND deleted = 0")
    Long countUsersByOrgId(@Param("orgId") Long orgId);
}
