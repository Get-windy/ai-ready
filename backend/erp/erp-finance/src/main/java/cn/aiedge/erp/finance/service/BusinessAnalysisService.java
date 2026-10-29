package cn.aiedge.erp.finance.service;

import cn.aiedge.erp.finance.dto.BusinessAnalysisRowDTO;

import java.time.LocalDate;
import java.util.List;

/**
 * 经营分析按日期区间 + 粒度取数服务。
 */
public interface BusinessAnalysisService {

    /**
     * 按日期区间与日 / 周 / 月粒度聚合已过账凭证。
     *
     * @param startDate   开始日期（含）
     * @param endDate     结束日期（含）
     * @param granularity day / week / month，缺省 month
     * @return 按 periodStart 升序的期间行，无发生额的期间补 0
     * @throws IllegalArgumentException 参数非法（起止倒置、粒度不支持、day 区间超 366 天等）
     */
    List<BusinessAnalysisRowDTO> query(LocalDate startDate, LocalDate endDate, String granularity);
}
