package cn.aiedge.erp.pricing.service;

import cn.aiedge.erp.pricing.dto.PricingRuleSaveRequest;
import cn.aiedge.erp.pricing.dto.PricingRuleView;
import cn.aiedge.erp.pricing.entity.PricingRule;
import com.baomidou.mybatisplus.core.metadata.IPage;

import java.util.List;

/**
 * 定价规则维护（B-1）。规则变更后立即失效缓存，使下次取价即时生效。
 *
 * <p>租户 id 由调用方（控制器）从会话解析后显式传入，便于单测与调度场景复用。</p>
 */
public interface PricingRuleService {

    IPage<PricingRule> page(Long tenantId, String keyword, String bizType, Integer status,
                            int pageNum, int pageSize);

    /**
     * 批量查询规则完整视图（规则头 + 适用范围 + 条件行）。
     *
     * <p>列表页「适用范围 / 条件」两列需要子表数据，分页端点只返回规则头；本方法按 id 批量
     * 组装子表（一次 IN 查询），供前端编辑回显与列表展示，避免逐行 N+1。</p>
     *
     * @param ids 规则 id 列表；为空返回空列表
     */
    List<PricingRuleView> details(Long tenantId, List<Long> ids);

    /** 新增（id 为空）或修改规则，并整体替换其范围/条件；返回规则 id。 */
    Long save(Long tenantId, PricingRuleSaveRequest request);

    /** 逻辑删除规则及其范围/条件。 */
    void delete(Long tenantId, Long id);

    /**
     * 冲突预检：与已有规则「范围重叠且动作不同」时给出<b>警告但不阻断</b>保存。
     *
     * @return 警告文案列表；无冲突返回空列表
     */
    List<String> checkConflict(Long tenantId, PricingRuleSaveRequest request);
}
