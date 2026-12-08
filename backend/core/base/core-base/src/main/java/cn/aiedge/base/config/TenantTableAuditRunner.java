package cn.aiedge.base.config;

import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 租户表启动审计。
 *
 * <p>租户隔离依赖 {@link MyBatisPlusConfig#IGNORE_TENANT_TABLES} 这份「无 tenant_id 表」黑名单。
 * 黑名单是手工维护的：新加一张没有 tenant_id 的表却忘了登记，拦截器会给 SELECT/INSERT
 * 注入不存在的 tenant_id 列，表现为「整事务 SQL 失败/静默回滚」，而且往往要等运行到那条查询才暴露。</p>
 *
 * <p>本审计在启动时把「MyBatis-Plus 已注册的全部实体表」与数据库真实列比对：
 * 没有 tenant_id、又不在忽略清单里的表会直接列出来。默认只告警（避免误判阻断启动），
 * 可用 {@code app.tenant.audit.fail-on-missing=true} 改为启动失败（建议在确认清单无误后开启）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TenantTableAuditRunner implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Value("${app.tenant.audit.enabled:true}")
    private boolean enabled;

    /** true = 发现缺列直接启动失败；false = 只打印 ERROR（默认，避免历史脏表误伤启动）。 */
    @Value("${app.tenant.audit.fail-on-missing:false}")
    private boolean failOnMissing;

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            return;
        }

        Set<String> existingTables;
        Set<String> tablesWithTenantId;
        try {
            existingTables = new HashSet<>(jdbcTemplate.queryForList(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema()",
                    String.class));
            tablesWithTenantId = new HashSet<>(jdbcTemplate.queryForList(
                    "SELECT table_name FROM information_schema.columns "
                            + "WHERE table_schema = current_schema() AND column_name = 'tenant_id'",
                    String.class));
        } catch (Exception e) {
            // 元数据不可读（非 PG、权限不足、启动早期等）不应阻断业务启动
            log.warn("[租户审计] 跳过：无法读取 information_schema（{}）", e.getMessage());
            return;
        }

        List<String> missingTenantColumn = new ArrayList<>();
        List<String> absentTables = new ArrayList<>();
        int checked = 0;

        for (TableInfo tableInfo : TableInfoHelper.getTableInfos()) {
            String table = normalize(tableInfo.getTableName());
            if (table == null || table.isEmpty()) {
                continue;
            }
            if (!existingTables.contains(table)) {
                absentTables.add(table);
                continue;
            }
            checked++;
            if (!tablesWithTenantId.contains(table) && !MyBatisPlusConfig.isTenantIgnoredTable(table)) {
                missingTenantColumn.add(table);
            }
        }

        if (!absentTables.isEmpty()) {
            log.warn("[租户审计] 以下实体表在数据库中不存在（未执行迁移 / 表名写错？）：{}", absentTables);
        }

        if (missingTenantColumn.isEmpty()) {
            log.info("[租户审计] 通过：{} 张已注册实体表的租户列配置一致", checked);
            return;
        }

        log.error("[租户审计] 以下实体表没有 tenant_id 列，且未登记到 "
                + "MyBatisPlusConfig.IGNORE_TENANT_TABLES：{}", missingTenantColumn);
        log.error("[租户审计] 后果：租户插件会注入 `tenant_id = ?`，这些表的查询/写入会 SQL 失败，"
                + "异常发生在事务里还会让整个事务静默回滚。请补列，或把表登记进忽略清单。");

        if (failOnMissing) {
            throw new IllegalStateException("[租户审计] 租户列配置不一致，见启动日志: " + missingTenantColumn);
        }
    }

    private String normalize(String tableName) {
        if (tableName == null) {
            return null;
        }
        String normalized = tableName.replace("\"", "").trim().toLowerCase(Locale.ROOT);
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }
}
