package cn.aiedge.org.service.impl;

import cn.aiedge.base.org.LegalEntityProvider;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.org.service.SysOrgService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * {@link LegalEntityProvider} 的 core-api 实现（B7-3）。
 *
 * <p>把「组织 → 法人」解析委托给 B7-1 的 {@link SysOrgService#resolveLegalEntityId(Long)}，
 * 使写路径（erp-finance）通过 core-base 的契约复用同一份口径，**不重复实现法人归属规则**。</p>
 *
 * <p>组织不存在时返回 {@code null}（而不是抛异常）：本类的消费方是记账写路径，
 * 一张凭证不应因为归属组织缺失而整单失败 —— 红线是「不瞎造」，不是「硬失败」。</p>
 *
 * @author AI-Ready Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SysOrgLegalEntityProvider implements LegalEntityProvider {

    private final SysOrgService sysOrgService;

    @Override
    public Long resolveLegalEntityId(Long orgId) {
        if (orgId == null) {
            return null;
        }
        try {
            return sysOrgService.resolveLegalEntityId(orgId);
        } catch (BusinessException e) {
            // 组织不存在（或已被删）⇒ 归属未知，留空，不阻断记账。
            log.debug("解析组织法人失败，按未归属处理: orgId={}, msg={}", orgId, e.getMessage());
            return null;
        }
    }
}
