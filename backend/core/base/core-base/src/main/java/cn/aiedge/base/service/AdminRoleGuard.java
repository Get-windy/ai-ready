package cn.aiedge.base.service;

import cn.aiedge.base.config.SuperAdminConfig;
import cn.aiedge.base.config.TenantAdminConfig;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.common.exception.BusinessException;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 预置管理员角色（平台超管 / 租户超管）的**唯一性与不可撤销**守卫。
 *
 * <p>用户口径（2026-09-28）：「平台一个、每个租户一个，只有超管本人能把它转让给
 * 已有超管权限的人；**唯一的那一个是不可撤销的**，其他人拿到的只是权限，可撤销可修改。」</p>
 *
 * <p>因此本类拦两件事（都发生在「给用户改角色」的写入路径上）：</p>
 * <ol>
 *   <li><b>不可撤销</b>：持有预置管理员的用户，其角色集合里不能少了这个角色
 *       （否则一次误操作就能把平台/租户锁死）。</li>
 *   <li><b>唯一持有</b>：预置管理员角色已经有人持有时，不允许再授予第二个人。
 *       换人的正确姿势是**转让**（先摘后授、同一事务），当前版本未开发该流程，
 *       报错文案里保留了它的位置 —— 见 {@code assertSingleHolder} 的注释。</li>
 * </ol>
 *
 * <p>与鉴权链用的是**同一处配置**（{@link SuperAdminConfig} / {@link TenantAdminConfig}），
 * 避免"能改的人进不去、进不去的人能改"的口径错位。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminRoleGuard {

    private final SysRoleMapper sysRoleMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final cn.aiedge.base.mapper.SysUserMapper sysUserMapper;
    private final SuperAdminConfig superAdminConfig;
    private final TenantAdminConfig tenantAdminConfig;

    /**
     * 该用户是否平台超管（**判据只有角色**，不读 {@code sys_user.is_super_admin} 字段）。
     *
     * <p>2026-09-28 用户裁定「都应该是角色，不是标记」后，这里是全仓唯一的平台超管判据，
     * 各服务（用户删除/停用守卫、批量校验等）都调它 —— 避免"能删的人进不去、进不去的人能删"。</p>
     */
    public boolean isPlatformSuperAdmin(Long userId) {
        if (userId == null) {
            return false;
        }
        return superAdminConfig.hasSuperAdminRole(sysUserMapper.selectRoleCodesByUserId(userId));
    }

    /** 该用户是否租户超管（判据只有角色，见 {@link TenantAdminConfig}）。 */
    public boolean isTenantAdmin(Long userId) {
        if (userId == null) {
            return false;
        }
        return tenantAdminConfig.hasTenantAdminRole(sysUserMapper.selectRoleCodesByUserId(userId));
    }

    /**
     * 当前持有平台超管角色的用户 id 集合（批量校验用，避免逐人查）。
     *
     * <p>实现：先按配置的角色码找到角色行，再取这些角色的持有者并集 —— 查询次数 =
     * 平台超管角色数（通常 1~3 个），与待校验的用户数无关。</p>
     */
    public Set<Long> platformSuperAdminHolderIds() {
        Set<Long> holders = new LinkedHashSet<>();
        for (SysRole role : listProtectedRoles()) {
            if (!superAdminConfig.isSuperAdminRole(role.getRoleCode())) {
                continue;
            }
            List<Long> userIds = sysUserRoleMapper.selectUserIdsByRoleId(role.getId());
            if (userIds != null) {
                holders.addAll(userIds);
            }
        }
        return holders;
    }

    /**
     * 角色分配前的统一校验（三条写入路径都应调用）。
     *
     * @param userId     被调整的用户
     * @param newRoleIds 调整后的**完整**角色集合（这些接口都是全量覆盖语义）
     */
    public void assertAdminRoleChange(Long userId, Collection<Long> newRoleIds) {
        List<SysRole> protectedRoles = listProtectedRoles();
        if (protectedRoles.isEmpty() || userId == null) {
            return;
        }
        assertNotRevoking(userId, newRoleIds, protectedRoles);
        assertSingleHolder(userId, newRoleIds, protectedRoles);
    }

    /**
     * 不可撤销：该用户当前持有的预置管理员角色，必须仍在新的角色集合里。
     *
     * <p>「转让」流程若将来落地，实现方式应是**同一事务内**先摘后授，
     * 并在摘除前调用本方法之外的分支（或显式带转让标记）—— 不要为了省事把本校验删掉。</p>
     */
    public void assertNotRevoking(Long userId, Collection<Long> newRoleIds, List<SysRole> protectedRoles) {
        Set<Long> current = new LinkedHashSet<>(sysUserRoleMapper.selectRoleIdsByUserId(userId));
        if (current.isEmpty()) {
            return;
        }
        Set<Long> next = newRoleIds == null ? Set.of() : new LinkedHashSet<>(newRoleIds);
        for (SysRole role : protectedRoles) {
            if (current.contains(role.getId()) && !next.contains(role.getId())) {
                log.warn("拒绝撤销预置管理员角色: userId={}, roleCode={}", userId, role.getRoleCode());
                throw BusinessException.forbidden(
                        "「" + role.getRoleName() + "」是唯一且不可撤销的预置管理员角色，"
                                + "不能直接摘除；如需更换，请使用「管理员转让」（当前版本未开放）");
            }
        }
    }

    /**
     * 唯一持有：预置管理员角色已经有人持有，就不能再授予第二个人。
     *
     * <p><b>转让（未开发，保留扩展位）</b>：正确实现应是在同一事务里
     * 「把角色从旧持有者摘掉 + 挂到新持有者」，且新持有者必须已经拥有超管级权限
     * （即用户选的 (a) 方案的"可撤复制角色"）。届时调用方跳过本方法即可，
     * {@link #assertNotRevoking} 仍然有效。</p>
     */
    public void assertSingleHolder(Long userId, Collection<Long> newRoleIds, List<SysRole> protectedRoles) {
        if (newRoleIds == null || newRoleIds.isEmpty()) {
            return;
        }
        for (SysRole role : protectedRoles) {
            if (!newRoleIds.contains(role.getId())) {
                continue;
            }
            List<Long> holders = sysUserRoleMapper.selectUserIdsByRoleId(role.getId());
            for (Long holder : holders) {
                if (!holder.equals(userId)) {
                    log.warn("拒绝把预置管理员角色授予第二个人: roleCode={}, 现有持有者={}, 目标={}",
                            role.getRoleCode(), holder, userId);
                    throw BusinessException.badRequest(
                            "「" + role.getRoleName() + "」是唯一的预置管理员角色，当前已由其它账号持有；"
                                    + "更换需通过「管理员转让」（当前版本未开放）");
                }
            }
        }
    }

    /**
     * 当前配置下"预置管理员角色"都有哪些（平台超管 + 租户超管两族的角色码）。
     */
    public List<SysRole> listProtectedRoles() {
        Set<String> codes = new LinkedHashSet<>();
        if (superAdminConfig.getRoleCodes() != null) {
            codes.addAll(superAdminConfig.getRoleCodes());
        }
        if (tenantAdminConfig.getRoleCodes() != null) {
            codes.addAll(tenantAdminConfig.getRoleCodes());
        }
        if (codes.isEmpty()) {
            return new ArrayList<>();
        }
        return sysRoleMapper.selectList(new LambdaQueryWrapper<SysRole>()
                .in(SysRole::getRoleCode, codes)
                .eq(SysRole::getDeleted, 0));
    }
}
