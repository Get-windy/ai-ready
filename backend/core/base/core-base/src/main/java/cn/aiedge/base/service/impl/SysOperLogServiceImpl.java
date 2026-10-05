package cn.aiedge.base.service.impl;

import cn.aiedge.base.entity.SysOperLog;
import cn.aiedge.base.mapper.SysOperLogMapper;
import cn.aiedge.base.service.SysOperLogService;
import cn.aiedge.common.exception.BusinessException;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;

/**
 * 操作日志服务实现
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class SysOperLogServiceImpl extends ServiceImpl<SysOperLogMapper, SysOperLog> implements SysOperLogService {

    // 默认租户ID
    private static final Long DEFAULT_TENANT_ID = 1L;

    @Override
    public Long recordLog(SysOperLog log) {
        if (log.getTenantId() == null) {
            log.setTenantId(DEFAULT_TENANT_ID);
        }
        if (log.getOperTime() == null) {
            log.setOperTime(LocalDateTime.now());
        }
        save(log);
        return log.getId();
    }

    @Override
    @Async
    public void recordLogAsync(SysOperLog log) {
        recordLog(log);
    }

    @Override
    public Page<SysOperLog> pageLogs(Page<SysOperLog> page, Long tenantId, Long userId,
                                      String module, Integer status,
                                      LocalDateTime startTime, LocalDateTime endTime) {
        LambdaQueryWrapper<SysOperLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysOperLog::getTenantId, tenantId);
        
        if (userId != null) {
            wrapper.eq(SysOperLog::getUserId, userId);
        }
        if (module != null && !module.isEmpty()) {
            wrapper.eq(SysOperLog::getModule, module);
        }
        if (status != null) {
            wrapper.eq(SysOperLog::getStatus, status);
        }
        if (startTime != null) {
            wrapper.ge(SysOperLog::getOperTime, startTime);
        }
        if (endTime != null) {
            wrapper.le(SysOperLog::getOperTime, endTime);
        }
        
        wrapper.orderByDesc(SysOperLog::getOperTime);
        
        return page(page, wrapper);
    }

    @Override
    public List<SysOperLog> getRecentLogs(Long userId, int limit) {
        return baseMapper.selectRecentLogsByUserId(userId, limit);
    }

    @Override
    public List<Map<String, Object>> getModuleStats(Long tenantId, LocalDateTime startTime, LocalDateTime endTime) {
        List<SysOperLog> logs = list(new LambdaQueryWrapper<SysOperLog>()
            .eq(SysOperLog::getTenantId, tenantId)
            .ge(startTime != null, SysOperLog::getOperTime, startTime)
            .le(endTime != null, SysOperLog::getOperTime, endTime));
        
        Map<String, Long> stats = new HashMap<>();
        for (SysOperLog log : logs) {
            String module = log.getModule() != null ? log.getModule() : "unknown";
            stats.merge(module, 1L, Long::sum);
        }
        
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Long> entry : stats.entrySet()) {
            Map<String, Object> item = new HashMap<>();
            item.put("module", entry.getKey());
            item.put("count", entry.getValue());
            result.add(item);
        }
        
        result.sort((a, b) -> Long.compare((Long) b.get("count"), (Long) a.get("count")));
        return result;
    }

    @Override
    public List<Map<String, Object>> getUserStats(Long tenantId, LocalDateTime startTime, LocalDateTime endTime, int limit) {
        List<SysOperLog> logs = list(new LambdaQueryWrapper<SysOperLog>()
            .eq(SysOperLog::getTenantId, tenantId)
            .ge(startTime != null, SysOperLog::getOperTime, startTime)
            .le(endTime != null, SysOperLog::getOperTime, endTime));
        
        Map<Long, Long> stats = new HashMap<>();
        Map<Long, String> userNames = new HashMap<>();
        
        for (SysOperLog log : logs) {
            Long userId = log.getUserId();
            stats.merge(userId, 1L, Long::sum);
            if (log.getUsername() != null) {
                userNames.putIfAbsent(userId, log.getUsername());
            }
        }
        
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<Long, Long> entry : stats.entrySet()) {
            Map<String, Object> item = new HashMap<>();
            item.put("userId", entry.getKey());
            item.put("username", userNames.getOrDefault(entry.getKey(), "unknown"));
            item.put("count", entry.getValue());
            result.add(item);
        }
        
        result.sort((a, b) -> Long.compare((Long) b.get("count"), (Long) a.get("count")));
        if (result.size() > limit) {
            result = result.subList(0, limit);
        }
        
        return result;
    }

    // ==================== 防删除保护 ====================
    // 审计日志不可删除，防止篡改审计记录
    // 仅可通过 cleanLogs() 进行受控的定时清理

    /**
     * 操作日志的最短保留天数。
     *
     * <p>⚠️ 2026-10-05 用户裁定：由 180 天降回 30 天（原话「又不是考古」）。
     * 这是一次**有意识的取舍**，不是遗漏 —— 等保三级对审计记录要求留存不少于 6 个月，
     * 代价是 {@code sys_oper_log} 的可追溯期缩短到 30 天。该表里除普通操作日志外，
     * 还含 {@code PermissionAuditAspect} 写入的**权限变更**留痕；若日后要过等保测评，
     * 这里需要回到 180 天，或改为「权限变更只落 sys_audit_log（仍 180 天）、
     * 普通操作日志才走 30 天」。
     *
     * <p>清理只能删「比这个还旧」的记录，任何请求更短保留期的调用一律拒绝。
     */
    private static final int MIN_RETENTION_DAYS = 30;

    @Override
    public boolean removeById(Serializable id) {
        throw BusinessException.badRequest("审计日志不可删除");
    }

    @Override
    public boolean removeByIds(Collection<?> list) {
        throw BusinessException.badRequest("审计日志不可删除");
    }

    @Override
    public boolean remove(Wrapper<SysOperLog> queryWrapper) {
        throw BusinessException.badRequest("审计日志不可删除");
    }

    @Override
    public boolean removeById(Serializable id, boolean useFill) {
        throw BusinessException.badRequest("审计日志不可删除");
    }

    @Override
    public boolean removeByIds(Collection<?> list, boolean useFill) {
        throw BusinessException.badRequest("审计日志不可删除");
    }

    public boolean remove(Wrapper<SysOperLog> queryWrapper, boolean useFill) {
        throw BusinessException.badRequest("审计日志不可删除");
    }

    public boolean removeById(Function<? super Function<String, Object>, ? extends Serializable> idFunc) {
        throw BusinessException.badRequest("审计日志不可删除");
    }

    public boolean removeById(Function<? super Function<String, Object>, ? extends Serializable> idFunc, boolean useFill) {
        throw BusinessException.badRequest("审计日志不可删除");
    }

    // ==================== 可控清理 ====================

    @Override
    public int cleanLogs(int days) {
        // 2026-10-01（审计 B6）曾把下限由 30 天提到 180 天（等保留存≥6个月）；
        // 2026-10-05 用户裁定降回 30 天 —— 取舍与代价见 MIN_RETENTION_DAYS 的注释。
        // 下限本身仍然保留：它拦的是 days=0（等价于清空整表）这类误操作，
        // 「允许清到 30 天」不等于「允许随意删」。
        if (days < MIN_RETENTION_DAYS) {
            throw BusinessException.badRequest("操作日志保留天数不能少于 " + MIN_RETENTION_DAYS + " 天");
        }
        LocalDateTime threshold = LocalDateTime.now().minusDays(days);
        int deleted = baseMapper.cleanLogsBeforeDate(threshold.toString());
        log.info("清理历史审计日志: days={}, threshold={}, deleted={}", days, threshold, deleted);
        return deleted;
    }

    @Override
    public List<SysOperLog> exportLogs(Long tenantId, Long userId, String module,
                                        LocalDateTime startTime, LocalDateTime endTime) {
        LambdaQueryWrapper<SysOperLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysOperLog::getTenantId, tenantId);
        
        if (userId != null) {
            wrapper.eq(SysOperLog::getUserId, userId);
        }
        if (module != null && !module.isEmpty()) {
            wrapper.eq(SysOperLog::getModule, module);
        }
        if (startTime != null) {
            wrapper.ge(SysOperLog::getOperTime, startTime);
        }
        if (endTime != null) {
            wrapper.le(SysOperLog::getOperTime, endTime);
        }
        
        wrapper.orderByDesc(SysOperLog::getOperTime);
        
        return list(wrapper);
    }
}
