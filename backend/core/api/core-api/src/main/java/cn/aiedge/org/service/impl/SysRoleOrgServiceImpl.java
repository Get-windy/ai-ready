package cn.aiedge.org.service.impl;

import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.org.entity.SysRoleOrg;
import cn.aiedge.org.entity.SysUserOrg;
import cn.aiedge.org.mapper.SysRoleOrgMapper;
import cn.aiedge.org.mapper.SysUserOrgMapper;
import cn.aiedge.org.service.SysOrgService;
import cn.aiedge.org.service.SysRoleOrgService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 角色组织/法人授权服务实现（B7-3）。
 *
 * <p>授权是「全量覆盖」语义：先逻辑删除该角色原有绑定，再按入参重建
 * （与 {@code SysUserOrgServiceImpl#assignUserOrgs} 同口径）。校验两道：
 * ① 角色必须存在；② 每个组织必须存在（同租户，租户拦截器兜底）。</p>
 *
 * <p>{@code can_operate} 一期统一置 1（不分离「可见/可操作」，设计书〇.5 按推荐收口，列先留位）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SysRoleOrgServiceImpl extends ServiceImpl<SysRoleOrgMapper, SysRoleOrg>
        implements SysRoleOrgService {

    private final SysOrgService sysOrgService;
    private final SysRoleMapper sysRoleMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final SysUserOrgMapper sysUserOrgMapper;

    @Override
    public List<SysRoleOrg> listByRole(Long roleId) {
        if (roleId == null) {
            throw BusinessException.badRequest("角色ID不能为空");
        }
        return this.list(new LambdaQueryWrapper<SysRoleOrg>()
                .eq(SysRoleOrg::getRoleId, roleId)
                .orderByAsc(SysRoleOrg::getOrgId)
                .orderByAsc(SysRoleOrg::getId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignRoleOrgs(Long roleId, List<Long> orgIds) {
        if (roleId == null) {
            throw BusinessException.badRequest("角色ID不能为空");
        }
        if (sysRoleMapper.selectById(roleId) == null) {
            throw BusinessException.badRequest("角色不存在：" + roleId);
        }
        List<Long> normalized = normalizeOrgIds(orgIds);

        // 组织必须存在（不存在即拒绝，避免绑定到脏 id；租户拦截器保证不跨租户）
        for (Long orgId : normalized) {
            if (sysOrgService.getById(orgId) == null) {
                throw BusinessException.badRequest("组织不存在：" + orgId);
            }
        }

        // 全量覆盖：先逻辑删除旧绑定，再重建
        this.remove(new LambdaQueryWrapper<SysRoleOrg>().eq(SysRoleOrg::getRoleId, roleId));
        for (Long orgId : normalized) {
            SysRoleOrg binding = new SysRoleOrg();
            binding.setRoleId(roleId);
            binding.setOrgId(orgId);
            binding.setCanOperate(1);
            this.save(binding);
        }
        log.info("角色组织授权已更新: roleId={}, orgCount={}", roleId, normalized.size());
    }

    @Override
    public Set<Long> resolveEffectiveOrgIds(Long userId) {
        Set<Long> result = new LinkedHashSet<>();
        if (userId == null) {
            return result;
        }
        // ① 角色授权：用户所有角色在 sys_role_org 的并集
        List<Long> roleIds = sysUserRoleMapper.selectRoleIdsByUserId(userId);
        if (roleIds != null && !roleIds.isEmpty()) {
            this.list(new LambdaQueryWrapper<SysRoleOrg>().in(SysRoleOrg::getRoleId, roleIds))
                    .forEach(row -> {
                        if (row.getOrgId() != null) {
                            result.add(row.getOrgId());
                        }
                    });
        }
        // ② 用户直授：sys_user_org（B7-1）—— 与角色授权并列、互为补充
        sysUserOrgMapper.selectList(new LambdaQueryWrapper<SysUserOrg>()
                        .eq(SysUserOrg::getUserId, userId))
                .forEach(row -> {
                    if (row.getOrgId() != null) {
                        result.add(row.getOrgId());
                    }
                });
        return result;
    }

    /** 去重（保序）+ 剔除 null/重复。 */
    private List<Long> normalizeOrgIds(List<Long> orgIds) {
        if (orgIds == null || orgIds.isEmpty()) {
            return new ArrayList<>();
        }
        LinkedHashSet<Long> set = new LinkedHashSet<>();
        for (Long id : orgIds) {
            if (id != null) {
                set.add(id);
            }
        }
        return new ArrayList<>(set);
    }
}
