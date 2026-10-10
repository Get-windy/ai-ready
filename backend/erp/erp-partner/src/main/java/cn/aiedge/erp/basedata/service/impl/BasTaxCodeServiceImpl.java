package cn.aiedge.erp.basedata.service.impl;

import cn.aiedge.erp.basedata.entity.BasTaxCode;
import cn.aiedge.erp.basedata.mapper.BasTaxCodeMapper;
import cn.aiedge.erp.basedata.service.BasTaxCodeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * 税码档案服务实现。
 */
@Service
public class BasTaxCodeServiceImpl extends ServiceImpl<BasTaxCodeMapper, BasTaxCode>
        implements BasTaxCodeService {

    @Override
    public boolean checkCodeExists(String code) {
        return this.count(
            new LambdaQueryWrapper<BasTaxCode>()
                .eq(BasTaxCode::getCode, code)
                .eq(BasTaxCode::getDeleted, 0)
        ) > 0;
    }

    @Override
    public boolean checkCodeExists(String code, Long excludeId) {
        return this.count(
            new LambdaQueryWrapper<BasTaxCode>()
                .eq(BasTaxCode::getCode, code)
                .ne(excludeId != null, BasTaxCode::getId, excludeId)
                .eq(BasTaxCode::getDeleted, 0)
        ) > 0;
    }
}
