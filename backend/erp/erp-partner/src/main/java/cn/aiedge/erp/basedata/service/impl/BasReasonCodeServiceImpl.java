package cn.aiedge.erp.basedata.service.impl;

import cn.aiedge.erp.basedata.entity.BasReasonCode;
import cn.aiedge.erp.basedata.mapper.BasReasonCodeMapper;
import cn.aiedge.erp.basedata.service.BasReasonCodeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * 原因码档案服务实现。
 */
@Service
public class BasReasonCodeServiceImpl extends ServiceImpl<BasReasonCodeMapper, BasReasonCode>
        implements BasReasonCodeService {

    @Override
    public boolean checkCodeExists(String code) {
        return this.count(
            new LambdaQueryWrapper<BasReasonCode>()
                .eq(BasReasonCode::getCode, code)
                .eq(BasReasonCode::getDeleted, 0)
        ) > 0;
    }

    @Override
    public boolean checkCodeExists(String code, Long excludeId) {
        return this.count(
            new LambdaQueryWrapper<BasReasonCode>()
                .eq(BasReasonCode::getCode, code)
                .ne(excludeId != null, BasReasonCode::getId, excludeId)
                .eq(BasReasonCode::getDeleted, 0)
        ) > 0;
    }
}
