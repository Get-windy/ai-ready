package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.PartyGradeRelation;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * **其他类型**往来单位的等级关系服务（{@code biz_party_grade_relation}，混用表）。
 *
 * <p>2026-09-28 等级体系重构：客户等级关系已迁到
 * {@link PartyCustomerGradeService}（表 {@code biz_party_customer_grade}），
 * 本表只服务「其他」及未来新增类型，一切查询都必须带 {@code partyRole} 维度。
 *
 * <p>⚠️ 客户等级**不要再查本表** —— 3357 条客户关系已在 V11.542.0 全量迁走，这里查不到。
 */
public interface PartyGradeRelationService extends IService<PartyGradeRelation> {

    /** 指定类型下该往来单位当前生效的等级关系 */
    PartyGradeRelation getCurrentRelation(Long partyId, String partyRole);

    /** 指定类型下该往来单位的历史等级变更 */
    List<PartyGradeRelation> listHistoryRelations(Long partyId, String partyRole);

    /** 指定类型下当前生效的等级 id（无则 null） */
    Long getCurrentGradeId(Long partyId, String partyRole);

    /** 指定类型下当前生效的等级名称（无则 null） */
    String getCurrentGradeName(Long partyId, String partyRole);
}
