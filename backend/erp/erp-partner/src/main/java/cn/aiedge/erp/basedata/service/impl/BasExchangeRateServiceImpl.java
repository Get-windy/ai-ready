package cn.aiedge.erp.basedata.service.impl;

import cn.aiedge.erp.basedata.entity.BasExchangeRate;
import cn.aiedge.erp.basedata.mapper.BasExchangeRateMapper;
import cn.aiedge.erp.basedata.service.BasExchangeRateService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.time.LocalDate;

/**
 * 汇率档案服务实现。
 */
@Service
public class BasExchangeRateServiceImpl extends ServiceImpl<BasExchangeRateMapper, BasExchangeRate>
        implements BasExchangeRateService {

    @Override
    public BasExchangeRate getLatestRate(String fromCode, String toCode, String rateType, LocalDate date) {
        LocalDate queryDate = date == null ? LocalDate.now() : date;
        return this.getOne(
            new LambdaQueryWrapper<BasExchangeRate>()
                .eq(BasExchangeRate::getFromCode, fromCode)
                .eq(BasExchangeRate::getToCode, toCode)
                .eq(rateType != null && !rateType.isBlank(), BasExchangeRate::getRateType, rateType)
                .le(BasExchangeRate::getEffectiveDate, queryDate)
                .orderByDesc(BasExchangeRate::getEffectiveDate)
                .orderByDesc(BasExchangeRate::getId)
                .last("LIMIT 1")
        );
    }

    @Override
    public boolean checkExists(String fromCode, String toCode, String rateType, LocalDate effectiveDate, Long excludeId) {
        return this.count(
            new LambdaQueryWrapper<BasExchangeRate>()
                .eq(BasExchangeRate::getFromCode, fromCode)
                .eq(BasExchangeRate::getToCode, toCode)
                .eq(rateType != null && !rateType.isBlank(), BasExchangeRate::getRateType, rateType)
                .eq(effectiveDate != null, BasExchangeRate::getEffectiveDate, effectiveDate)
                .ne(excludeId != null, BasExchangeRate::getId, excludeId)
                .eq(BasExchangeRate::getDeleted, 0)
        ) > 0;
    }
}
