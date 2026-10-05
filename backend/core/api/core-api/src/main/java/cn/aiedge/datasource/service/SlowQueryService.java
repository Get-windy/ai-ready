package cn.aiedge.datasource.service;

import cn.aiedge.datasource.model.SlowQuery;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 慢查询服务接口
 */
public interface SlowQueryService {

    /**
     * 查询慢查询列表（条件全部下推到 SQL）。
     *
     * @param thresholdMs 耗时阈值（毫秒）：null/≤0 表示不过滤，否则严格大于
     * @param startTime   执行时间起（含）；按业务列 query_time 过滤，非 create_time
     * @param endTime     执行时间止（含）
     */
    List<SlowQuery> list(Long dataSourceId, Long tenantId, String keyword,
                         Long thresholdMs, LocalDateTime startTime, LocalDateTime endTime);

    List<SlowQuery> export(Long dataSourceId, Long tenantId, String keyword,
                           Long thresholdMs, LocalDateTime startTime, LocalDateTime endTime);
}
