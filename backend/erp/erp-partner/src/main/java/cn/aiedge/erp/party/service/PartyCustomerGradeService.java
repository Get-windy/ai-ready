package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.PartyCustomerGrade;
import com.baomidou.mybatisplus.extension.service.IService;

import java.math.BigDecimal;
import java.util.List;

/**
 * 客户等级关系服务（{@code biz_party_customer_grade}）。
 *
 * <p>2026-09-28 由 {@code PartyGradeRelationService} 改名而来（表同步由
 * {@code biz_party_grade_relation} 迁到 {@code biz_party_customer_grade}）：
 * 等级体系按往来单位类型分开后，客户关系有了独立定义表 {@link cn.aiedge.erp.party.entity.CustomerGrade}，
 * 关系表也要指向它，不能再与「其他类型」混用同一张表。
 */
public interface PartyCustomerGradeService extends IService<PartyCustomerGrade> {

    /** 客户当前生效的等级关系（status=1、未删、取最新一条） */
    PartyCustomerGrade getCurrentRelation(Long partyId);

    /** 客户的全部等级变更历史 */
    List<PartyCustomerGrade> listHistoryRelations(Long partyId);

    boolean assignDefaultGrade(Long partyId);

    boolean manualSetGrade(Long partyId, Long gradeId, Long operatorId, String reason);

    boolean upgradeGrade(Long partyId, Long newGradeId);

    boolean downgradeGrade(Long partyId, Long newGradeId, String reason);

    boolean checkAndUpdateGrade(Long partyId);

    void batchCheckAndUpdateGrades();

    boolean updateTotalAmount(Long partyId, BigDecimal amount);

    boolean updateTotalOrders(Long partyId, Integer orders);

    Long getCurrentGradeId(Long partyId);

    String getCurrentGradeName(Long partyId);

    boolean canUpgrade(Long partyId);

    boolean shouldDowngrade(Long partyId);

    Long getNextGradeId(Long partyId);

    Integer getUpgradeProgress(Long partyId);

    BigDecimal getAmountToNextGrade(Long partyId);

    boolean extendGradeExpireTime(Long partyId, Integer days);

    boolean cancelManualAdjust(Long partyId);
}
