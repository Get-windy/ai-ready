package cn.aiedge.erp.basedata.service.impl;

import cn.aiedge.erp.basedata.entity.BasCostCenter;
import cn.aiedge.erp.basedata.mapper.BasCostCenterMapper;
import cn.aiedge.erp.basedata.service.BasCostCenterService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 成本中心档案服务实现。
 *
 * <p>树形结构在内存里组装（不用递归 CTE）：一次取全本租户节点后按 {@code parentId}
 * 建树，避免多租户拦截器对 CTE 注入错误别名的问题。
 */
@Service
public class BasCostCenterServiceImpl extends ServiceImpl<BasCostCenterMapper, BasCostCenter>
        implements BasCostCenterService {

    @Override
    public List<BasCostCenter> listTree(Integer status) {
        LambdaQueryWrapper<BasCostCenter> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(BasCostCenter::getStatus, status);
        }
        wrapper.orderByAsc(BasCostCenter::getSortOrder).orderByAsc(BasCostCenter::getId);
        List<BasCostCenter> all = this.list(wrapper);
        return buildTree(all, 0L);
    }

    @Override
    public boolean checkCodeExists(String code) {
        return this.count(
            new LambdaQueryWrapper<BasCostCenter>()
                .eq(BasCostCenter::getCode, code)
                .eq(BasCostCenter::getDeleted, 0)
        ) > 0;
    }

    @Override
    public boolean checkCodeExists(String code, Long excludeId) {
        return this.count(
            new LambdaQueryWrapper<BasCostCenter>()
                .eq(BasCostCenter::getCode, code)
                .ne(excludeId != null, BasCostCenter::getId, excludeId)
                .eq(BasCostCenter::getDeleted, 0)
        ) > 0;
    }

    @Override
    public long countChildren(Long id) {
        Long children = baseMapper.countChildren(id);
        return children == null ? 0L : children;
    }

    /** 递归组装：取指定父节点下的子节点（已按 sortOrder 排序），并挂上各自的子树。 */
    private List<BasCostCenter> buildTree(List<BasCostCenter> all, Long parentId) {
        return all.stream()
                .filter(node -> {
                    Long pid = node.getParentId() == null ? 0L : node.getParentId();
                    return pid.equals(parentId);
                })
                .peek(node -> node.setChildren(buildTree(all, node.getId())))
                .collect(Collectors.toList());
    }
}
