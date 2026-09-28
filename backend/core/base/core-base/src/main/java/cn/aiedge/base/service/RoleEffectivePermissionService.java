package cn.aiedge.base.service;

import cn.aiedge.base.dto.RoleEffectivePermissionVO;
import cn.aiedge.base.entity.SysDataScope;
import cn.aiedge.base.entity.SysFieldPermission;
import cn.aiedge.base.entity.SysMenu;
import cn.aiedge.base.entity.SysPermission;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysRoleBillType;
import cn.aiedge.base.mapper.SysMenuMapper;
import cn.aiedge.base.mapper.SysPermissionMapper;
import cn.aiedge.base.mapper.SysRoleBillTypeMapper;
import cn.aiedge.base.mapper.SysRoleMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 角色「有效权限」聚合服务（只读）。
 *
 * <p>用途：回答「配完不知道效果」——把某个角色最终实际拥有的东西按五个维度摊开，
 * 并逐条标注**来源角色**（本角色 / 继承自谁），让复合角色（角色继承）可核对。</p>
 *
 * <p><b>为什么不复用 {@code RoleInheritanceService#getAllRolePermissionsWithInheritance}</b>：
 * 那段递归只过滤权限自身的 deleted/status，**不过滤祖先角色的 deleted/status**，
 * 与运行时递归 CTE（{@code SysUserMapper.selectPermissionCodesByUserId} 里的
 * {@code pr.deleted = 0 AND pr.status = 0}）口径不同 —— 祖先角色停用后，
 * 它仍会把该祖先的权限算进「有效权限」。本服务按**运行时口径**重走继承链，
 * 以免总览页给出一个运行时并不成立的数字。</p>
 *
 * <p>各处「停用」的取值不统一，本类按实证口径处理：
 * sys_role.status 与 sys_permission.status 的 0 = 启用，sys_menu.status 的 1 = 启用。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RoleEffectivePermissionService {

    /** 继承链深度上限：与 {@code RoleInheritanceServiceImpl#MAX_INHERITANCE_DEPTH}
     *  及递归 CTE 里的 {@code depth < 32} 保持一致 */
    private static final int MAX_INHERITANCE_DEPTH = 32;

    private final SysRoleMapper sysRoleMapper;
    private final SysMenuMapper sysMenuMapper;
    private final SysPermissionMapper sysPermissionMapper;
    private final SysRoleBillTypeMapper sysRoleBillTypeMapper;
    private final RoleInheritanceService roleInheritanceService;
    private final SysDataScopeService sysDataScopeService;
    private final SysFieldPermissionService sysFieldPermissionService;

    /**
     * 聚合某个角色的有效权限。
     *
     * @param roleId 角色ID（当前租户内；跨租户查不到，返回 400 语义的异常）
     */
    public RoleEffectivePermissionVO getEffectivePermission(Long roleId) {
        if (roleId == null) {
            throw new IllegalArgumentException("角色ID不能为空");
        }
        SysRole role = sysRoleMapper.selectById(roleId);
        if (role == null) {
            throw new IllegalArgumentException("角色不存在或不属于当前租户: " + roleId);
        }

        RoleEffectivePermissionVO vo = new RoleEffectivePermissionVO();
        vo.setRoleId(role.getId());
        vo.setRoleName(role.getRoleName());
        vo.setRoleCode(role.getRoleCode());
        vo.setStatus(role.getStatus());
        vo.setDataScope(role.getDataScope());

        // 运行时口径：停用角色在递归 CTE 里连 depth=0 这一层都不成立 ⇒ 有效权限恒为空
        boolean effective = role.getStatus() == null || role.getStatus() == 0;
        vo.setEffective(effective);

        List<RoleEffectivePermissionVO.LineageNode> lineage = buildLineage(role);
        vo.setLineage(lineage);

        if (!effective) {
            // 仍回继承链：界面要能提示「角色已停用，下面这些本来会生效」
            return vo;
        }

        fillPermissions(vo, lineage);
        fillMenus(vo, lineage);
        fillBillTypes(vo, lineage);
        fillDataScopeRules(vo, lineage);
        fillFieldPermissions(vo, lineage);
        return vo;
    }

    // ==================== 继承链 ====================

    /**
     * 展开「自身 + 全部**生效**祖先」，BFS 顺序（自身 depth=0 在前），已去重、已防环。
     *
     * <p>停用或已删除的祖先直接跳过 —— 它下面的整棵子树都不会被继承（与递归 CTE 一致）。</p>
     */
    private List<RoleEffectivePermissionVO.LineageNode> buildLineage(SysRole self) {
        Map<Long, Integer> depthByRoleId = new LinkedHashMap<>();
        Map<Long, SysRole> roleById = new LinkedHashMap<>();
        depthByRoleId.put(self.getId(), 0);
        roleById.put(self.getId(), self);

        Deque<Long> queue = new ArrayDeque<>();
        queue.add(self.getId());
        while (!queue.isEmpty()) {
            Long currentRoleId = queue.poll();
            int currentDepth = depthByRoleId.get(currentRoleId);
            if (currentDepth >= MAX_INHERITANCE_DEPTH) {
                continue;
            }
            for (Long parentRoleId : roleInheritanceService.getParentRoleIds(currentRoleId)) {
                if (parentRoleId == null || depthByRoleId.containsKey(parentRoleId)) {
                    continue;
                }
                SysRole parent = sysRoleMapper.selectById(parentRoleId);
                if (parent == null || (parent.getStatus() != null && parent.getStatus() != 0)) {
                    continue;
                }
                depthByRoleId.put(parentRoleId, currentDepth + 1);
                roleById.put(parentRoleId, parent);
                queue.add(parentRoleId);
            }
        }

        List<RoleEffectivePermissionVO.LineageNode> nodes = new ArrayList<>(depthByRoleId.size());
        depthByRoleId.forEach((rid, depth) -> {
            SysRole r = roleById.get(rid);
            RoleEffectivePermissionVO.LineageNode node = new RoleEffectivePermissionVO.LineageNode();
            node.setRoleId(rid);
            node.setRoleName(r.getRoleName());
            node.setRoleCode(r.getRoleCode());
            node.setDepth(depth);
            node.setStatus(r.getStatus());
            node.setDataScope(r.getDataScope());
            nodes.add(node);
        });
        return nodes;
    }

    // ==================== 五个维度 ====================

    /** 功能权限：运行时真正生效（递归 CTE 展开），逐条标注来源角色 */
    private void fillPermissions(RoleEffectivePermissionVO vo,
                                 List<RoleEffectivePermissionVO.LineageNode> lineage) {
        Map<Long, RoleEffectivePermissionVO.Grant> byPermissionId = new LinkedHashMap<>();
        for (RoleEffectivePermissionVO.LineageNode node : lineage) {
            List<Long> permissionIds = sysRoleMapper.selectPermissionIdsByRoleId(node.getRoleId());
            if (permissionIds == null) {
                continue;
            }
            for (Long permissionId : permissionIds) {
                // 就近优先：本角色先入，祖先只补自己没给过的（同一条权限只展示一个来源）
                if (permissionId != null && !byPermissionId.containsKey(permissionId)) {
                    byPermissionId.put(permissionId, newGrant(permissionId, node));
                }
            }
        }
        if (byPermissionId.isEmpty()) {
            return;
        }
        Map<Long, SysPermission> permissionById = indexById(
                sysPermissionMapper.selectBatchIds(byPermissionId.keySet()), SysPermission::getId);
        List<RoleEffectivePermissionVO.Grant> grants = new ArrayList<>(byPermissionId.size());
        byPermissionId.forEach((permissionId, grant) -> {
            SysPermission permission = permissionById.get(permissionId);
            if (permission == null) {
                // 权限被物理删除（逻辑删除由 selectPermissionIdsByRoleId 挡掉）
                return;
            }
            grant.setCode(permission.getPermissionCode());
            grant.setName(permission.getPermissionName());
            grant.setModuleCode(permission.getModuleCode());
            grants.add(grant);
        });
        vo.setPermissions(sortByCode(grants));
    }

    /** 可见菜单：运行时真正下发（递归 CTE 展开），停用/隐藏菜单如实标注 */
    private void fillMenus(RoleEffectivePermissionVO vo,
                           List<RoleEffectivePermissionVO.LineageNode> lineage) {
        Map<Long, RoleEffectivePermissionVO.Grant> byMenuId = new LinkedHashMap<>();
        for (RoleEffectivePermissionVO.LineageNode node : lineage) {
            List<Long> menuIds = sysRoleMapper.selectMenuIdsByRoleId(node.getRoleId());
            if (menuIds == null) {
                continue;
            }
            for (Long menuId : menuIds) {
                if (menuId != null && !byMenuId.containsKey(menuId)) {
                    byMenuId.put(menuId, newGrant(menuId, node));
                }
            }
        }
        if (byMenuId.isEmpty()) {
            return;
        }
        Map<Long, SysMenu> menuById = indexById(
                sysMenuMapper.selectBatchIds(byMenuId.keySet()), SysMenu::getId);
        List<RoleEffectivePermissionVO.Grant> grants = new ArrayList<>(byMenuId.size());
        byMenuId.forEach((menuId, grant) -> {
            SysMenu menu = menuById.get(menuId);
            if (menu == null) {
                return;
            }
            grant.setCode(menu.getMenuCode());
            grant.setName(menu.getMenuName());
            // sys_menu.status 的语义是 1 = 启用（与 sys_role / sys_permission 相反）
            if (menu.getStatus() == null || menu.getStatus() != 1) {
                grant.setExtra("菜单已停用，实际不下发");
            } else if (menu.getVisible() != null && menu.getVisible() == 0) {
                grant.setExtra("隐藏菜单（不在导航显示）");
            }
            grants.add(grant);
        });
        vo.setMenus(sortByCode(grants));
    }

    /** 单据类型权限：level > 0 才算授权；继承来的当前不生效（运行时只按直接角色取） */
    private void fillBillTypes(RoleEffectivePermissionVO vo,
                               List<RoleEffectivePermissionVO.LineageNode> lineage) {
        Map<String, RoleEffectivePermissionVO.Grant> byBillType = new LinkedHashMap<>();
        for (RoleEffectivePermissionVO.LineageNode node : lineage) {
            List<SysRoleBillType> rows = sysRoleBillTypeMapper.selectList(
                    new LambdaQueryWrapper<SysRoleBillType>()
                            .eq(SysRoleBillType::getRoleId, node.getRoleId()));
            for (SysRoleBillType row : rows) {
                String billType = row.getBillType();
                int level = row.getPermissionLevel() == null ? 0 : row.getPermissionLevel();
                // level = 0 是「无权限」这一档的显式落库，不算授权
                if (billType == null || level <= 0 || byBillType.containsKey(billType)) {
                    continue;
                }
                RoleEffectivePermissionVO.Grant grant = newGrant(row.getId(), node);
                grant.setCode(billType);
                grant.setName(RoleBillTypeService.getBillTypeName(billType));
                grant.setLevel(level);
                grant.setInheritedIneffective(node.getDepth() != null && node.getDepth() > 0);
                byBillType.put(billType, grant);
            }
        }
        vo.setBillTypes(sortByCode(new ArrayList<>(byBillType.values())));
    }

    /**
     * 逐对象数据范围规则。
     *
     * <p>不合并规则本身（运行时是「按用户全部角色的规则并集」，不是取其一），
     * 同一「规则类型 + 目标表 + 目标字段」只展示最近的一处来源。</p>
     */
    private void fillDataScopeRules(RoleEffectivePermissionVO vo,
                                    List<RoleEffectivePermissionVO.LineageNode> lineage) {
        Map<String, RoleEffectivePermissionVO.Grant> byRuleKey = new LinkedHashMap<>();
        for (RoleEffectivePermissionVO.LineageNode node : lineage) {
            List<SysDataScope> rules = sysDataScopeService.getByRoleIds(List.of(node.getRoleId()));
            for (SysDataScope rule : rules) {
                String key = nullToEmpty(rule.getRuleType()) + '|'
                        + nullToEmpty(rule.getTargetTable()) + '|'
                        + nullToEmpty(rule.getTargetField());
                if (byRuleKey.containsKey(key)) {
                    continue;
                }
                RoleEffectivePermissionVO.Grant grant = newGrant(rule.getId(), node);
                grant.setCode(rule.getRuleType());
                grant.setName(buildRuleTargetName(rule));
                grant.setExtra(buildRuleExtra(rule));
                grant.setInheritedIneffective(node.getDepth() != null && node.getDepth() > 0);
                byRuleKey.put(key, grant);
            }
        }
        vo.setDataScopeRules(sortByCode(new ArrayList<>(byRuleKey.values())));
    }

    /** 字段级（敏感信息保护）规则；同一「表.字段」只展示最近的一处来源 */
    private void fillFieldPermissions(RoleEffectivePermissionVO vo,
                                      List<RoleEffectivePermissionVO.LineageNode> lineage) {
        Map<String, RoleEffectivePermissionVO.Grant> byFieldKey = new LinkedHashMap<>();
        for (RoleEffectivePermissionVO.LineageNode node : lineage) {
            List<SysFieldPermission> rules = sysFieldPermissionService.getByRoleIds(List.of(node.getRoleId()));
            for (SysFieldPermission rule : rules) {
                if (rule.getTargetTable() == null || rule.getTargetField() == null) {
                    continue;
                }
                String key = rule.getTargetTable() + '.' + rule.getTargetField();
                if (byFieldKey.containsKey(key)) {
                    continue;
                }
                RoleEffectivePermissionVO.Grant grant = newGrant(rule.getId(), node);
                grant.setCode(key);
                grant.setName(rule.getTargetField());
                grant.setExtra(rule.getTargetTable());
                grant.setVisible(rule.getVisible());
                grant.setInheritedIneffective(node.getDepth() != null && node.getDepth() > 0);
                byFieldKey.put(key, grant);
            }
        }
        vo.setFieldPermissions(sortByCode(new ArrayList<>(byFieldKey.values())));
    }

    // ==================== 小工具 ====================

    private RoleEffectivePermissionVO.Grant newGrant(Long id, RoleEffectivePermissionVO.LineageNode node) {
        RoleEffectivePermissionVO.Grant grant = new RoleEffectivePermissionVO.Grant();
        grant.setId(id);
        boolean isSelf = node.getDepth() == null || node.getDepth() == 0;
        grant.setSourceRoleId(isSelf ? null : node.getRoleId());
        grant.setSourceRoleName(node.getRoleName());
        grant.setDepth(node.getDepth());
        grant.setInheritedIneffective(false);
        return grant;
    }

    private static <T> Map<Long, T> indexById(List<T> rows, Function<T, Long> idGetter) {
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        return rows.stream()
                .filter(r -> idGetter.apply(r) != null)
                .collect(Collectors.toMap(idGetter, Function.identity(), (a, b) -> a));
    }

    /** 按编码排序，null 排最后；保证界面顺序稳定（不受 MAP 迭代顺序影响） */
    private static List<RoleEffectivePermissionVO.Grant> sortByCode(List<RoleEffectivePermissionVO.Grant> grants) {
        grants.sort(Comparator.comparing(RoleEffectivePermissionVO.Grant::getCode,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return grants;
    }

    private static String buildRuleTargetName(SysDataScope rule) {
        if (rule.getTargetTable() == null || rule.getTargetTable().isBlank()) {
            return "全部业务对象";
        }
        String field = rule.getTargetField() == null || rule.getTargetField().isBlank()
                ? "dept_id" : rule.getTargetField();
        return rule.getTargetTable() + '.' + field;
    }

    private static String buildRuleExtra(SysDataScope rule) {
        List<String> parts = new ArrayList<>(3);
        if (rule.getDeptIds() != null && !rule.getDeptIds().isBlank()) {
            parts.add("部门: " + rule.getDeptIds());
        }
        if (rule.getCustomSql() != null && !rule.getCustomSql().isBlank()) {
            parts.add("SQL: " + rule.getCustomSql());
        }
        if (rule.getRemark() != null && !rule.getRemark().isBlank()) {
            parts.add(rule.getRemark());
        }
        return parts.isEmpty() ? null : String.join("；", parts);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
