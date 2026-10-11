package cn.aiedge.org.mapper;

import cn.aiedge.org.entity.SysRoleOrg;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 角色 ↔ 组织/法人授权 Mapper（{@code sys_role_org}，B7-3）。
 */
@Mapper
public interface SysRoleOrgMapper extends BaseMapper<SysRoleOrg> {
}
