package cn.aiedge.erp.basedata.service;

import cn.aiedge.erp.basedata.entity.BasExchangeRate;
import com.baomidou.mybatisplus.extension.service.IService;

import java.time.LocalDate;

/**
 * 汇率档案服务（{@code bas_exchange_rate}）。
 */
public interface BasExchangeRateService extends IService<BasExchangeRate> {

    /**
     * 取指定日期生效的最近一条汇率（{@code effective_date <= date} 中日期最大者）。
     *
     * @param fromCode 源币种编码
     * @param toCode   目标币种编码
     * @param rateType 汇率类型（SPOT / BUY / SELL）
     * @param date     指定日期；为空时按当前日期
     * @return 命中的汇率记录；无匹配返回 null
     */
    BasExchangeRate getLatestRate(String fromCode, String toCode, String rateType, LocalDate date);

    /** 同一「源币种 × 目标币种 × 类型 × 生效日期」是否已存在（更新时排除自身） */
    boolean checkExists(String fromCode, String toCode, String rateType, LocalDate effectiveDate, Long excludeId);
}
