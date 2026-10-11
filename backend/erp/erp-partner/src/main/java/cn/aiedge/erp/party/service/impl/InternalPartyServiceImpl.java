package cn.aiedge.erp.party.service.impl;

import cn.aiedge.base.org.OrgBriefProvider;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.aiedge.erp.party.service.InternalPartyService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 内部往来单位服务实现（B7-3）。
 *
 * <p>「按法人幂等生成一条虚拟往来单位」——身份走既有 {@code biz_party.roles} 的多重身份机制
 * （{@code CUSTOMER,SUPPLIER}），不新造角色体系；唯一性由部分唯一索引
 * {@code uk_biz_party_internal_org} 兜底。</p>
 *
 * <p>组织信息经 core-base 的 {@link OrgBriefProvider} 契约取得（可选注入）：
 * 实现不存在时按「取不到组织信息」处理并显式失败 —— 生成内部单位是写路径，
 * 宁可失败也不能造一条名字/编码不明的往来单位。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InternalPartyServiceImpl implements InternalPartyService {

    /** 内部单位编码前缀：与手工建档的往来单位天然区分，便于排查与引用保护。 */
    static final String CODE_PREFIX = "INT-";

    /**
     * 内部单位角色：**既是客户又是供应商**。
     * 与 {@code MdCustomerController} 的多重身份口径一致（逗号分隔，大写）。
     */
    static final String ROLES = "CUSTOMER,SUPPLIER";

    /** 主类型取「客户」：权威身份在 {@code roles}，本列只作默认展示与检索口径。 */
    static final int PARTY_TYPE_CUSTOMER = 1;

    private final PartyMapper partyMapper;

    /** 可选注入：core-api 未提供实现时不硬失败（同 LegalEntityProvider 范式）。 */
    private final ObjectProvider<OrgBriefProvider> orgBriefProvider;

    @Override
    public Party getInternalParty(Long legalEntityOrgId) {
        if (legalEntityOrgId == null) {
            return null;
        }
        return partyMapper.selectOne(new LambdaQueryWrapper<Party>()
                .eq(Party::getIsInternal, 1)
                .eq(Party::getInternalOrgId, legalEntityOrgId)
                .last("LIMIT 1"));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Party ensureInternalParty(Long legalEntityOrgId) {
        if (legalEntityOrgId == null) {
            throw BusinessException.badRequest("法人组织ID不能为空");
        }
        Party existing = getInternalParty(legalEntityOrgId);
        if (existing != null) {
            return existing;
        }

        OrgBriefProvider provider = orgBriefProvider.getIfAvailable();
        OrgBriefProvider.OrgBrief org = provider != null ? provider.findById(legalEntityOrgId) : null;
        if (org == null) {
            throw BusinessException.badRequest("法人组织不存在或无法读取：" + legalEntityOrgId);
        }

        Party party = new Party();
        party.setPartyCode(CODE_PREFIX + org.code());
        party.setPartyName(org.name() + "（内部往来）");
        party.setPartyType(PARTY_TYPE_CUSTOMER);
        party.setRoles(ROLES);
        party.setIsInternal(1);
        party.setInternalOrgId(legalEntityOrgId);
        try {
            partyMapper.insert(party);
        } catch (DuplicateKeyException e) {
            // 并发下另一条线程刚插入 ⇒ 回读已存在的那条（幂等，不把并发当失败）
            Party concurrent = getInternalParty(legalEntityOrgId);
            if (concurrent != null) {
                return concurrent;
            }
            throw e;
        }
        log.info("已生成内部往来单位: legalEntityOrgId={}, partyCode={}, partyId={}",
                legalEntityOrgId, party.getPartyCode(), party.getId());
        return party;
    }
}
