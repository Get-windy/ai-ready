package cn.aiedge.org.service.impl;

import cn.aiedge.base.org.OrgBriefProvider;
import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.service.SysOrgService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * {@link OrgBriefProvider} 的 core-api 实现（B7-3 法人间内部交易）。
 *
 * <p>把「取组织简要信息」委托给 B7-1 的 {@link SysOrgService}，使 {@code erp-partner}
 * 生成内部往来单位时能拿到组织编码/名称，**不重复实现组织读取逻辑**，也不让业务模块
 * 直接依赖 core-api（会成环，见接口注释）。</p>
 *
 * <p>组织不存在时返回 {@code null}（而不是抛异常）：消费方据此按「取不到组织信息」处理。</p>
 *
 * @author AI-Ready Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SysOrgBriefProvider implements OrgBriefProvider {

    private final SysOrgService sysOrgService;

    @Override
    public OrgBrief findById(Long orgId) {
        if (orgId == null) {
            return null;
        }
        SysOrg org = sysOrgService.getById(orgId);
        if (org == null) {
            return null;
        }
        return new OrgBrief(org.getId(), org.getTenantId(), org.getCode(), org.getName(),
                org.getOrgType(), org.getLegalEntityId());
    }
}
