package cn.aiedge.config;

import cn.aiedge.base.config.MyBatisPlusConfig;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * JPA 侧的租户上下文桥接。
 *
 * <p>本仓库的租户隔离主路径是 MyBatis 的 {@code AiReadyTenantLineInnerInterceptor}，
 * 但 expense / budget / fixed-asset 三个模块走 JPA，不经过那条拦截器。这里把同一个
 * 会话租户接到 Hibernate 的 {@link CurrentTenantIdentifierResolver} 上，配合实体上的
 * {@code @TenantId}，让 JPA 的派生查询、JPQL 查询和写入也按租户收敛。</p>
 *
 * <p><b>为什么复用 {@link MyBatisPlusConfig#getCurrentTenantIdValue()} 而不是另写一套</b>：
 * 两套隔离必须取同一个租户来源（会话租户 / 超管活动租户 / 登录临时租户），否则同一请求里
 * MyBatis 查 A 租户、JPA 查 B 租户，会以最难排查的方式串数据。</p>
 *
 * <p><b>取不到租户时回落到系统租户 {@value #SYSTEM_TENANT_ID}</b>：JPA 的 resolver 不允许返回
 * null（Hibernate 会直接抛 "Could not determine current tenant identifier"）。回落值只影响
 * 未认证的启动期/定时任务，且它仍然是一个具体租户，不会退化成“跨租户全表可见”。</p>
 *
 * <p>⚠️ {@code @TenantId} 不覆盖原生 SQL（nativeQuery）和按主键的批量 UPDATE/DELETE
 * 手写 SQL；本模块若有那类语句，仍需显式写 {@code tenant_id} 谓词。</p>
 */
@Configuration
public class JpaTenantConfig {

    /** 系统租户 / 平台租户：与迁移里 tenant_id 的兜底值保持一致。 */
    public static final String SYSTEM_TENANT_ID = "1";

    @Bean
    public HibernatePropertiesCustomizer jpaTenantIdentifierCustomizer() {
        return properties -> {
            CurrentTenantIdentifierResolver<String> resolver = new CurrentTenantIdentifierResolver<>() {
                @Override
                public String resolveCurrentTenantIdentifier() {
                    Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
                    return tenantId == null ? SYSTEM_TENANT_ID : String.valueOf(tenantId);
                }

                /**
                 * 租户在同一线程内可能从“未认证”切到“已认证”（登录请求），
                 * 因此不校验既有 Session 的租户一致性；Session 本身是请求级短生命周期。
                 */
                @Override
                public boolean validateExistingCurrentSessions() {
                    return false;
                }
            };
            // Hibernate 6 不再有 hibernate.multiTenancy 开关：注册 resolver +
            // 实体上的 @TenantId 即启用判别列（DISCRIMINATOR）多租户。
            properties.put(AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER, resolver);
        };
    }
}
