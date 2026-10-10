package cn.aiedge.erp.basedata.service;

import cn.aiedge.erp.basedata.entity.BasCostCenter;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 成本中心档案服务（{@code bas_cost_center}）。
 */
public interface BasCostCenterService extends IService<BasCostCenter> {

    /**
     * 树形列表。
     *
     * @param status 状态过滤（1 启用 / 0 停用）；为 null 时不过滤
     * @return 顶层节点列表，子节点挂在 {@code children} 上
     */
    List<BasCostCenter> listTree(Integer status);

    /** 编码是否已存在（新增校验） */
    boolean checkCodeExists(String code);

    /** 编码是否已存在（更新校验，排除自身） */
    boolean checkCodeExists(String code, Long excludeId);

    /** 直接子节点数（删除前的引用保护） */
    long countChildren(Long id);
}
