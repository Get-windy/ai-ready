package cn.aiedge.datasource.service.impl;

import cn.aiedge.datasource.mapper.SlowQueryMapper;
import cn.aiedge.datasource.model.SlowQuery;
import cn.aiedge.datasource.service.SlowQueryService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 慢查询服务实现
 */
@Service
@RequiredArgsConstructor
public class SlowQueryServiceImpl implements SlowQueryService {

    private final SlowQueryMapper slowQueryMapper;

    @Override
    public List<SlowQuery> list(Long dataSourceId, Long tenantId, String keyword,
                                Long thresholdMs, LocalDateTime startTime, LocalDateTime endTime) {
        LambdaQueryWrapper<SlowQuery> wrapper = new LambdaQueryWrapper<SlowQuery>()
                .eq(dataSourceId != null, SlowQuery::getDataSourceId, dataSourceId)
                .eq(tenantId != null, SlowQuery::getTenantId, tenantId)
                .like(keyword != null && !keyword.isBlank(), SlowQuery::getQueryText, keyword)
                // 耗时阈值：null/≤0 表示「全部」不过滤，>0 为严格大于（与前端选项 >Nms 一致）
                .gt(thresholdMs != null && thresholdMs > 0, SlowQuery::getQueryTimeMs, thresholdMs)
                // 执行时间按业务列 query_time 过滤，不能用 create_time（后者是采集落库时刻，不是 SQL 真正执行时刻）
                .ge(startTime != null, SlowQuery::getQueryTime, startTime)
                // endTime 是「次日零点」（半开区间上界）⇒ 用 lt，见 AI_DEVELOPER_RULES.md §12.2
                .lt(endTime != null, SlowQuery::getQueryTime, endTime)
                .orderByDesc(SlowQuery::getQueryTime);
        return slowQueryMapper.selectList(wrapper);
    }

    @Override
    public List<SlowQuery> export(Long dataSourceId, Long tenantId, String keyword,
                                  Long thresholdMs, LocalDateTime startTime, LocalDateTime endTime) {
        return list(dataSourceId, tenantId, keyword, thresholdMs, startTime, endTime);
    }
}
