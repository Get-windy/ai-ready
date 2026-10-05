package cn.aiedge.base.log.config;

import cn.aiedge.base.log.aspect.OperationLogAspect;
import cn.aiedge.base.service.SysOperLogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * 日志模块配置类
 * 配置日志相关的组件和服务
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Configuration
@EnableAsync
public class LogConfig {

    /**
     * 配置操作日志切面
     *
     * @param sysOperLogService  操作日志服务
     * @param objectMapper       JSON对象映射器
     * @param operationLogProperties 自动留痕配置（排除清单 / 敏感字段）
     * @return 操作日志切面实例
     */
    @Bean
    @ConditionalOnMissingBean(OperationLogAspect.class)
    public OperationLogAspect operationLogAspect(SysOperLogService sysOperLogService, ObjectMapper objectMapper,
                                                 OperationLogProperties operationLogProperties) {
        return new OperationLogAspect(sysOperLogService, objectMapper, operationLogProperties);
    }

    /**
     * 日志清理任务预留
     * 取消注释并添加 @Scheduled(cron = "0 0 2 * * ?") 启用定时清理
     */
}