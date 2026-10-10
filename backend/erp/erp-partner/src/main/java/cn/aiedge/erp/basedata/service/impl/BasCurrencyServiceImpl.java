package cn.aiedge.erp.basedata.service.impl;

import cn.aiedge.erp.basedata.entity.BasCurrency;
import cn.aiedge.erp.basedata.mapper.BasCurrencyMapper;
import cn.aiedge.erp.basedata.service.BasCurrencyService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 币种档案服务实现。
 */
@Service
public class BasCurrencyServiceImpl extends ServiceImpl<BasCurrencyMapper, BasCurrency>
        implements BasCurrencyService {

    @Override
    public List<BasCurrency> listActive() {
        return this.list(
            new LambdaQueryWrapper<BasCurrency>()
                .eq(BasCurrency::getStatus, 1)
                .eq(BasCurrency::getDeleted, 0)
                .orderByAsc(BasCurrency::getSortOrder)
                .orderByAsc(BasCurrency::getId)
        );
    }

    @Override
    public boolean checkCodeExists(String code) {
        return this.count(
            new LambdaQueryWrapper<BasCurrency>()
                .eq(BasCurrency::getCode, code)
                .eq(BasCurrency::getDeleted, 0)
        ) > 0;
    }

    @Override
    public boolean checkCodeExists(String code, Long excludeId) {
        return this.count(
            new LambdaQueryWrapper<BasCurrency>()
                .eq(BasCurrency::getCode, code)
                .ne(excludeId != null, BasCurrency::getId, excludeId)
                .eq(BasCurrency::getDeleted, 0)
        ) > 0;
    }

    @Override
    public long countUsedByCode(String code) {
        Long used = baseMapper.countUsedByCode(code);
        return used == null ? 0L : used;
    }
}
