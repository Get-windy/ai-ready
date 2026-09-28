package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.PartySupplierGrade;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/** 供应商等级关系服务（{@code biz_party_supplier_grade}） */
public interface PartySupplierGradeService extends IService<PartySupplierGrade> {

    /** 供应商当前生效的等级关系 */
    PartySupplierGrade getCurrentRelation(Long partyId);

    /** 供应商的等级变更历史 */
    List<PartySupplierGrade> listHistoryRelations(Long partyId);

    Long getCurrentGradeId(Long partyId);

    /** 指定等级（手工调整，旧关系置为失效并记录 previousGradeId） */
    boolean setGrade(Long partyId, Long gradeId, Long operatorId, String reason);
}
