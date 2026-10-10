package cn.aiedge.erp.basedata.mapper;

import cn.aiedge.erp.basedata.entity.BasCostCenter;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 成本中心档案 Mapper（{@code bas_cost_center}）。
 */
@Mapper
public interface BasCostCenterMapper extends BaseMapper<BasCostCenter> {

    /**
     * 引用保护：该成本中心的直接子节点数（删除前校验）。
     *
     * <p>只查直接子节点即可 —— 树形结构下只要有子节点就不允许删除父节点，
     * 子节点自身再被删除时同样会命中本检查。
     */
    @Select("SELECT COUNT(*) FROM bas_cost_center WHERE parent_id = #{id} AND deleted = 0")
    Long countChildren(@Param("id") Long id);
}
