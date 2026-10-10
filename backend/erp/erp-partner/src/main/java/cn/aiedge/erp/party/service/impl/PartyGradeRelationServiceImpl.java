package cn.aiedge.erp.party.service.impl;

import cn.aiedge.erp.party.entity.PartyGradeRelation;
import cn.aiedge.erp.party.service.PartyGradeRelationService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 「其他类型」往来单位等级关系服务实现（{@code biz_party_grade_relation}，混用表）。
 *
 * <p>重构前这里承载的是**客户**等级关系的全部升降级逻辑（19 个方法），
 * 2026-09-28 随等级体系按类型拆分整体搬到
 * {@link PartyCustomerGradeServiceImpl}（表 {@code biz_party_customer_grade}）；
 * 混用表只剩「其他」类型，故本类只保留按 {@code partyRole} 维度的读取。
 */
@Slf4j
@Service
public class PartyGradeRelationServiceImpl
        extends ServiceImpl<cn.aiedge.erp.party.mapper.PartyGradeRelationMapper, PartyGradeRelation>
        implements PartyGradeRelationService {

    @Override
    public PartyGradeRelation getCurrentRelation(Long partyId, String partyRole) {
        return this.getOne(
            new LambdaQueryWrapper<PartyGradeRelation>()
                .eq(PartyGradeRelation::getPartyId, partyId)
                .eq(PartyGradeRelation::getPartyRole, partyRole)
                .eq(PartyGradeRelation::getStatus, 1)
                .eq(PartyGradeRelation::getDeleted, 0)
                .orderByDesc(PartyGradeRelation::getCreateTime).orderByDesc(PartyGradeRelation::getId)
                .last("LIMIT 1")
        );
    }

    @Override
    public List<PartyGradeRelation> listHistoryRelations(Long partyId, String partyRole) {
        return this.list(
            new LambdaQueryWrapper<PartyGradeRelation>()
                .eq(PartyGradeRelation::getPartyId, partyId)
                .eq(PartyGradeRelation::getPartyRole, partyRole)
                .eq(PartyGradeRelation::getDeleted, 0)
                .orderByDesc(PartyGradeRelation::getCreateTime).orderByDesc(PartyGradeRelation::getId)
        );
    }

    @Override
    public Long getCurrentGradeId(Long partyId, String partyRole) {
        PartyGradeRelation relation = getCurrentRelation(partyId, partyRole);
        return relation != null ? relation.getGradeId() : null;
    }

    @Override
    public String getCurrentGradeName(Long partyId, String partyRole) {
        PartyGradeRelation relation = getCurrentRelation(partyId, partyRole);
        return relation != null ? relation.getGradeName() : null;
    }
}
