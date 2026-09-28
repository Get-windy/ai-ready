package cn.aiedge.base.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 租户管理员（租户超管）角色配置。
 *
 * <p><b>为什么要有这个类</b>（2026-09-28 用户裁定）：超管身份**只认角色，不认标记**。
 * 此前租户超管判定看的是 {@code sys_user.is_tenant_admin} 这个用户字段，于是同一个身份
 * 被表达了两遍（字段一份、{@code TENANT_ADMIN} 角色一份），且字段那份是权威的 ——
 * 后果是「在角色页把 TENANT_ADMIN 摘掉并不降权」，管理员会误以为已经收权。
 * 现在判定统一走这里：**持有配置里的任一角色码 = 租户超管**。
 * 与平台超管 {@link SuperAdminConfig} 同一模式（平台侧本来就是按角色判的）。</p>
 *
 * <p>{@code sys_user.is_tenant_admin} 字段**保留但不再权威**（历史数据/审计用），
 * 见 {@code SysUser#isTenantAdmin} 的注释。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "system.tenant-admin")
public class TenantAdminConfig {

    /**
     * 租户管理员角色编码集合。
     *
     * <p>默认只有随租户开通复制的那一个 {@code TENANT_ADMIN}；
     * 若以后要多个角色都算租户超管，改配置即可（不必改代码）。</p>
     */
    private Set<String> roleCodes = Set.of("TENANT_ADMIN");

    /**
     * 判断指定角色编码是否为租户管理员角色
     */
    public boolean isTenantAdminRole(String roleCode) {
        return roleCodes != null && roleCode != null && roleCodes.contains(roleCode);
    }

    /**
     * 判断角色编码集合中是否包含租户管理员角色
     */
    public boolean hasTenantAdminRole(Collection<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty() || this.roleCodes == null) {
            return false;
        }
        return roleCodes.stream().anyMatch(this.roleCodes::contains);
    }

    /**
     * 判断角色编码列表中是否包含租户管理员角色
     */
    public boolean hasTenantAdminRole(List<String> roleCodes) {
        return hasTenantAdminRole((Collection<String>) roleCodes);
    }
}
