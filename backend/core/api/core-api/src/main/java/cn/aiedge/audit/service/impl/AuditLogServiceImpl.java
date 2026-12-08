package cn.aiedge.audit.service.impl;

import cn.aiedge.audit.mapper.AuditLogMapper;
import cn.aiedge.audit.model.AuditLog;
import cn.aiedge.audit.service.AuditLogService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuditLogServiceImpl implements AuditLogService {

    private final AuditLogMapper auditLogMapper;

    @Override
    public Long record(AuditLog auditLog) {
        if (auditLog.getId() == null) {
            auditLog.setId(cn.hutool.core.util.IdUtil.getSnowflakeNextId());
        }
        if (auditLog.getOperTime() == null) {
            auditLog.setOperTime(LocalDateTime.now());
        }
        if (auditLog.getCreateTime() == null) {
            auditLog.setCreateTime(LocalDateTime.now());
        }
        auditLogMapper.insert(auditLog);
        log.debug("记录审计日志: id={}, type={}, action={}", auditLog.getId(), auditLog.getAuditType(), auditLog.getAction());
        return auditLog.getId();
    }

    @Override
    @Async
    public void recordAsync(AuditLog auditLog) {
        record(auditLog);
    }

    @Override
    public Map<String, Object> query(Long tenantId, String auditType, String module,
                                       Long userId, LocalDateTime startTime, LocalDateTime endTime,
                                       int page, int pageSize) {
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<AuditLog>()
                .eq(tenantId != null, AuditLog::getTenantId, tenantId)
                .eq(auditType != null && !auditType.isEmpty(), AuditLog::getAuditType, auditType)
                .eq(module != null && !module.isEmpty(), AuditLog::getModule, module)
                .eq(userId != null, AuditLog::getUserId, userId)
                .ge(startTime != null, AuditLog::getOperTime, startTime)
                .le(endTime != null, AuditLog::getOperTime, endTime)
                .orderByDesc(AuditLog::getOperTime);

        Page<AuditLog> p = auditLogMapper.selectPage(new Page<>(page, pageSize), wrapper);

        Map<String, Object> result = new HashMap<>();
        result.put("total", p.getTotal());
        result.put("page", (int) p.getCurrent());
        result.put("pageSize", (int) p.getSize());
        result.put("records", p.getRecords());
        return result;
    }

    @Override
    public AuditLog getDetail(Long logId) {
        return auditLogMapper.selectById(logId);
    }

    @Override
    public List<AuditLog> getUserHistory(Long userId, int limit) {
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<AuditLog>()
                .eq(AuditLog::getUserId, userId)
                .orderByDesc(AuditLog::getOperTime)
                .last("LIMIT " + limit);
        return auditLogMapper.selectList(wrapper);
    }

    @Override
    public List<AuditLog> getObjectHistory(String targetType, String targetId) {
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<AuditLog>()
                .eq(AuditLog::getTargetType, targetType)
                .eq(AuditLog::getTargetId, targetId)
                .orderByDesc(AuditLog::getOperTime);
        return auditLogMapper.selectList(wrapper);
    }

    @Override
    public Map<String, Object> getStatistics(Long tenantId, LocalDateTime startTime, LocalDateTime endTime) {
        // 统计走 SQL 聚合：原先 selectList 把时间范围内的全部日志读进内存再做 5 次 stream 分组，
        // 审计表增长后单次查询即可打满 JVM 堆。
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", countAuditLogs(tenantId, startTime, endTime, null));
        stats.put("successCount", countAuditLogs(tenantId, startTime, endTime, "SUCCESS"));
        stats.put("failureCount", countAuditLogs(tenantId, startTime, endTime, "FAILURE"));
        stats.put("typeStats", groupCount("audit_type", tenantId, startTime, endTime));
        stats.put("moduleStats", groupCount("module", tenantId, startTime, endTime));

        Map<String, Long> rawUserStats = groupCount("user_id", tenantId, startTime, endTime);
        Map<Long, Long> userStats = new LinkedHashMap<>();
        rawUserStats.forEach((key, value) -> {
            try {
                userStats.put(Long.valueOf(key), value);
            } catch (NumberFormatException ignored) {
                // user_id 为 NULL 的分组不对应具体用户，跳过
            }
        });
        stats.put("userStats", userStats);
        return stats;
    }

    private long countAuditLogs(Long tenantId, LocalDateTime startTime, LocalDateTime endTime, String result) {
        QueryWrapper<AuditLog> wrapper = statisticsWrapper(tenantId, startTime, endTime);
        if (result != null) {
            wrapper.eq("result", result);
        }
        Long count = auditLogMapper.selectCount(wrapper);
        return count == null ? 0L : count;
    }

    private Map<String, Long> groupCount(String column, Long tenantId,
                                         LocalDateTime startTime, LocalDateTime endTime) {
        QueryWrapper<AuditLog> wrapper = statisticsWrapper(tenantId, startTime, endTime);
        wrapper.select(column + " AS k", "COUNT(*) AS c").groupBy(column);
        Map<String, Long> result = new LinkedHashMap<>();
        for (Map<String, Object> row : auditLogMapper.selectMaps(wrapper)) {
            Object key = valueIgnoreCase(row, "k");
            Object count = valueIgnoreCase(row, "c");
            result.put(key == null ? "unknown" : String.valueOf(key),
                    count == null ? 0L : ((Number) count).longValue());
        }
        return result;
    }

    private QueryWrapper<AuditLog> statisticsWrapper(Long tenantId,
                                                     LocalDateTime startTime, LocalDateTime endTime) {
        QueryWrapper<AuditLog> wrapper = new QueryWrapper<>();
        wrapper.eq(tenantId != null, "tenant_id", tenantId);
        wrapper.ge(startTime != null, "oper_time", startTime);
        wrapper.le(endTime != null, "oper_time", endTime);
        return wrapper;
    }

    private Object valueIgnoreCase(Map<String, Object> row, String key) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    @Override
    public List<AuditLog> exportLogs(Long tenantId, LocalDateTime startTime, LocalDateTime endTime) {
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<AuditLog>()
                .eq(tenantId != null, AuditLog::getTenantId, tenantId)
                .ge(startTime != null, AuditLog::getOperTime, startTime)
                .le(endTime != null, AuditLog::getOperTime, endTime)
                .orderByDesc(AuditLog::getOperTime);
        return auditLogMapper.selectList(wrapper);
    }

    /**
     * 审计日志最短保留天数（等保三级：审计记录留存不少于 6 个月）。
     *
     * <p><b>2026-10-01（审计 B6）</b>：本方法原先**完全没有下限校验** ——
     * {@code DELETE /api/audit/clean?days=0} 就能把整张审计表清空，
     * 而审计日志恰恰是"谁改了金额、谁授了权"的唯一证据。清理的目的是控体积，
     * 不是让痕迹消失，所以下限必须落在合规线上。</p>
     */
    private static final int MIN_RETENTION_DAYS = 180;

    @Override
    public int cleanLogs(int days) {
        if (days < MIN_RETENTION_DAYS) {
            throw cn.aiedge.common.exception.BusinessException.badRequest(
                    "审计日志保留天数不能少于 " + MIN_RETENTION_DAYS + " 天（等保要求留存≥6个月）");
        }
        LocalDateTime threshold = LocalDateTime.now().minusDays(days);
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<AuditLog>()
                .lt(AuditLog::getOperTime, threshold);
        Long count = auditLogMapper.selectCount(wrapper);
        auditLogMapper.delete(wrapper);
        log.info("清理审计日志: 删除 {} 条", count);
        return count != null ? count.intValue() : 0;
    }
}
