package cn.aiedge.erp.pricing.engine;

import cn.aiedge.erp.pricing.entity.PricingRuleLog;
import cn.aiedge.erp.pricing.mapper.PricingRuleLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 规则命中审计落库（B-1）。独立事务（REQUIRES_NEW）：取价主链路是只读事务，
 * 审计写必须在自己的读写事务里完成，且失败不得影响取价（调用方 try/catch）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PricingRuleLogRecorder {

    private final PricingRuleLogMapper logMapper;

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void record(PricingRuleLog logRow) {
        logMapper.insert(logRow);
    }
}
