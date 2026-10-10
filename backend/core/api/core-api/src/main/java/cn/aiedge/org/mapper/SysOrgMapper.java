package cn.aiedge.org.mapper;

import cn.aiedge.org.entity.SysOrg;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 组织主数据 Mapper（{@code sys_org}）。
 *
 * <p>表带 {@code tenant_id} ⇒ 手写 @Select 也会被租户拦截器补上 tenant 条件
 * （与 {@code BasCostCenterMapper#countChildren} 同口径），因此这里不手写 tenant 条件，
 * 避免「两处口径漂移」。</p>
 */
@Mapper
public interface SysOrgMapper extends BaseMapper<SysOrg> {

    /**
     * 直接子组织（删除前的引用保护 / 法人归属级联维护）。
     *
     * <p>只取直接子节点即可：级联时逐层递归，每层都命中本方法。</p>
     */
    @Select("SELECT * FROM sys_org WHERE parent_id = #{parentId} AND deleted = 0 "
            + "ORDER BY sort_no ASC, id ASC")
    List<SysOrg> selectChildren(@Param("parentId") Long parentId);

    /** 直接子组织数（删除前的引用保护）。 */
    @Select("SELECT COUNT(*) FROM sys_org WHERE parent_id = #{id} AND deleted = 0")
    Long countChildren(@Param("id") Long id);
}
