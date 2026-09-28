package cn.aiedge.base.service.impl;

import cn.aiedge.base.entity.RoleInheritance;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.RoleInheritanceMapper;
import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysRolePermissionMapper;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.security.UnifiedPermissionCacheService;
import cn.aiedge.base.service.RoleInheritanceService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 角色继承关系服务实现类。
 *
 * <p>对标 Odoo {@code res.groups.implied_ids}：子角色（{@code child_role_id}）**继承**
 * 父角色（{@code parent_role_id}）的全部权限，是「组之间有结构」的那一半。</p>
 *
 * <p><b>2026-09-27 补齐环检测</b>：此前只拦了「继承自身」，A→B 再加 B→A 就会成环，
 * 而 {@link #getAllRolePermissionsWithInheritance} 是**无防护的递归**，
 * 一旦成环即 {@code StackOverflowError}。成环的触发成本很低（界面上两次勾选），
 * 所以必须在写入侧拦，而不仅仅是靠调用方自觉。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class RoleInheritanceServiceImpl extends ServiceImpl<RoleInheritanceMapper, RoleInheritance>
        implements RoleInheritanceService {

    /** 继承链深度上限：防御历史脏数据（环检测加之前配出来的环）造成无限递归 */
    private static final int MAX_INHERITANCE_DEPTH = 32;

    private final SysRoleMapper sysRoleMapper;
    private final SysRolePermissionMapper sysRolePermissionMapper;
    private final SysUserMapper sysUserMapper;
    private final UnifiedPermissionCacheService permissionCacheService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setRoleInheritance(Long parentRoleId, Long childRoleId, Integer inheritanceType) {
        // 参数校验
        if (parentRoleId == null || childRoleId == null) {
            throw new IllegalArgumentException("角色ID不能为空");
        }

        if (parentRoleId.equals(childRoleId)) {
            throw new IllegalArgumentException("不能设置角色继承自身");
        }

        // 检查角色是否存在
        SysRole parentRole = sysRoleMapper.selectById(parentRoleId);
        SysRole childRole = sysRoleMapper.selectById(childRoleId);
        if (parentRole == null || childRole == null) {
            throw new RuntimeException("角色不存在");
        }

        // 环检测：子角色继承父角色 ⇒ 若父角色已经（直接或间接）继承子角色，新边会成环
        if (wouldCreateCycle(parentRoleId, childRoleId)) {
            throw new IllegalArgumentException(
                    "角色继承会成环：父角色「" + parentRole.getRoleName()
                            + "」已经（直接或间接）继承子角色「" + childRole.getRoleName() + "」");
        }

        // 检查是否已经存在继承关系
        LambdaQueryWrapper<RoleInheritance> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(RoleInheritance::getParentRoleId, parentRoleId)
               .eq(RoleInheritance::getChildRoleId, childRoleId);
        RoleInheritance existing = getOne(wrapper);

        if (existing != null) {
            // 更新现有关系
            existing.setInheritanceType(inheritanceType);
            updateById(existing);
        } else {
            // 创建新的继承关系
            RoleInheritance inheritance = new RoleInheritance();
            inheritance.setParentRoleId(parentRoleId);
            inheritance.setChildRoleId(childRoleId);
            inheritance.setTenantId(parentRole.getTenantId()); // 使用父角色的租户ID
            inheritance.setInheritanceType(inheritanceType != null ? inheritanceType : 1); // 默认完全继承
            inheritance.setCreateBy(StpUtil.getLoginIdAsLong());
            inheritance.setCreateTime(LocalDateTime.now());
            save(inheritance);
        }

        log.info("设置角色继承关系成功: parentRoleId={}, childRoleId={}, inheritanceType={}",
                 parentRoleId, childRoleId, inheritanceType);

        // 继承关系变了，相关用户的有效权限随之变化 ⇒ 立即失效权限缓存
        evictTenantUserPermissions(parentRoleId, childRoleId);
    }

    /**
     * 继承关系变化后清掉受影响租户全部用户的权限缓存。
     *
     * <p>缓存是两级结构（Caffeine 30s + Redis 5min），不清的话表现为
     * 「刚配好继承关系却看不到权限变化，过几分钟又自己好了」——这种"会自愈的 bug"
     * 最难被当成 bug 报上来。</p>
     *
     * <p>粒度取**整个租户**：角色继承是低频管理动作，按角色反查持有者要额外索引，
     * 为省几毫秒去精确匹配不值得 —— 正确性优先。</p>
     */
    private void evictTenantUserPermissions(Long... roleIds) {
        try {
            Set<Long> tenantIds = new HashSet<>();
            for (Long roleId : roleIds) {
                if (roleId == null) {
                    continue;
                }
                SysRole role = sysRoleMapper.selectById(roleId);
                if (role != null && role.getTenantId() != null) {
                    tenantIds.add(role.getTenantId());
                }
            }
            for (Long tenantId : tenantIds) {
                List<SysUser> users = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .select(SysUser::getId)
                        .eq(SysUser::getTenantId, tenantId));
                for (SysUser u : users) {
                    if (u.getId() != null) {
                        permissionCacheService.invalidate(u.getId());
                    }
                }
                log.info("角色继承变更后清理权限缓存: tenantId={}, 用户数={}", tenantId, users.size());
            }
        } catch (Exception e) {
            // 清缓存失败不该让"配置继承关系"这件事失败 —— TTL 会兜底
            log.warn("角色继承变更后清理权限缓存失败（由缓存 TTL 兜底）: roleIds={}", roleIds, e);
        }
    }

    /**
     * 新边「{@code childRoleId} 继承 {@code parentRoleId}」是否会让继承图成环。
     *
     * <p>判定：从父角色出发沿「继承方向」向上走（父角色的父角色 …），
     * 若能走到子角色，说明「父角色已间接继承子角色」，此时再加子→父这条边即成环。</p>
     */
    private boolean wouldCreateCycle(Long parentRoleId, Long childRoleId) {
        Set<Long> visited = new HashSet<>();
        Deque<Long> stack = new ArrayDeque<>();
        stack.push(parentRoleId);
        while (!stack.isEmpty()) {
            Long current = stack.pop();
            if (current.equals(childRoleId)) {
                return true;
            }
            if (!visited.add(current) || visited.size() > MAX_INHERITANCE_DEPTH * 4) {
                continue;
            }
            for (Long ancestor : getParentRoleIds(current)) {
                if (!visited.contains(ancestor)) {
                    stack.push(ancestor);
                }
            }
        }
        return false;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void batchSetRoleInheritance(Long parentRoleId, List<Long> childRoleIds, Integer inheritanceType) {
        if (childRoleIds == null || childRoleIds.isEmpty()) {
            return;
        }

        for (Long childRoleId : childRoleIds) {
            setRoleInheritance(parentRoleId, childRoleId, inheritanceType);
        }

        log.info("批量设置角色继承关系成功: parentRoleId={}, childRoleIds={}, count={}",
                 parentRoleId, childRoleIds, childRoleIds.size());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeRoleInheritance(Long parentRoleId, Long childRoleId) {
        LambdaQueryWrapper<RoleInheritance> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(RoleInheritance::getParentRoleId, parentRoleId)
               .eq(RoleInheritance::getChildRoleId, childRoleId);

        remove(wrapper);
        log.info("删除角色继承关系成功: parentRoleId={}, childRoleId={}", parentRoleId, childRoleId);

        // 同 setRoleInheritance：删边同样改变有效权限
        evictTenantUserPermissions(parentRoleId, childRoleId);
    }

    @Override
    public List<Long> getParentRoleIds(Long childRoleId) {
        LambdaQueryWrapper<RoleInheritance> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(RoleInheritance::getChildRoleId, childRoleId);
        List<RoleInheritance> inheritances = list(wrapper);

        return inheritances.stream()
                .map(RoleInheritance::getParentRoleId)
                .collect(Collectors.toList());
    }

    @Override
    public List<Long> getChildRoleIds(Long parentRoleId) {
        LambdaQueryWrapper<RoleInheritance> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(RoleInheritance::getParentRoleId, parentRoleId);
        List<RoleInheritance> inheritances = list(wrapper);

        return inheritances.stream()
                .map(RoleInheritance::getChildRoleId)
                .collect(Collectors.toList());
    }

    @Override
    public List<Long> getAllRolePermissionsWithInheritance(Long roleId) {
        if (roleId == null) {
            return new ArrayList<>();
        }
        List<Long> all = new ArrayList<>();
        collectPermissions(roleId, new HashSet<>(), 0, all);
        return all.stream().distinct().collect(Collectors.toList());
    }

    /**
     * 递归收集角色自身 + 全部祖先角色的权限。
     *
     * <p>{@code visited} 与 {@code depth} 是**双重防护**：写入侧已有环检测，
     * 但历史数据里可能已经存在环（环检测是 2026-09-27 才加的），
     * 而这里的递归一旦遇上环就是 {@code StackOverflowError} —— 整个请求线程被打挂。
     * 宁可少算几个权限，也不能让一次鉴权把应用打崩。</p>
     */
    private void collectPermissions(Long roleId, Set<Long> visited, int depth, List<Long> out) {
        if (roleId == null || depth > MAX_INHERITANCE_DEPTH || !visited.add(roleId)) {
            return;
        }
        List<Long> own = sysRoleMapper.selectPermissionIdsByRoleId(roleId);
        if (own != null) {
            out.addAll(own);
        }
        for (Long parentRoleId : getParentRoleIds(roleId)) {
            collectPermissions(parentRoleId, visited, depth + 1, out);
        }
    }
}
