package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.PartyLogisticsGrade;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/** 物流等级关系服务（{@code biz_party_logistics_grade}） */
public interface PartyLogisticsGradeService extends IService<PartyLogisticsGrade> {

    /** 物流公司当前生效的等级关系 */
    PartyLogisticsGrade getCurrentRelation(Long partyId);

    /** 物流公司的等级变更历史 */
    List<PartyLogisticsGrade> listHistoryRelations(Long partyId);

    Long getCurrentGradeId(Long partyId);

    /** 指定等级（手工调整，旧关系置为失效并记录 previousGradeId） */
    boolean setGrade(Long partyId, Long gradeId, Long operatorId, String reason);
}
