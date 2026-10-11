package cn.aiedge.org.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.org.dto.MyOrgOptionVO;
import cn.aiedge.org.dto.UserOrgAuthVO;
import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.entity.SysUserOrg;
import cn.aiedge.org.mapper.SysUserOrgMapper;
import cn.aiedge.org.service.SysOrgService;
import cn.aiedge.org.service.SysRoleOrgService;
import cn.aiedge.org.service.SysUserOrgService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 用户组织授权服务实现（B7-1）。
 *
 * <p>授权是「全量覆盖」语义：先逻辑删除该用户原有绑定，再按入参重建。
 * 校验三道：① 默认组织必须包含在授权列表内；② 每个组织必须存在（同租户，租户拦截器兜底）；
 * ③ 每用户至多一个默认组织（Java 层 + 部分唯一索引 uk_sys_user_org_default 双保险）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SysUserOrgServiceImpl extends ServiceImpl<SysUserOrgMapper, SysUserOrg>
        implements SysUserOrgService {

    private final SysOrgService sysOrgService;
    /** B7-3：有效组织集合 = 角色授权并集 ∪ 用户直授；本服务只提供「直授」那半边，并集由它算。 */
    private final SysRoleOrgService sysRoleOrgService;

    @Override
    public UserOrgAuthVO getUserOrgs(Long userId) {
        List<SysUserOrg> rows = listBindings(userId);
        List<UserOrgAuthVO.Item> items = new ArrayList<>();
        List<Long> orgIds = new ArrayList<>();
        Long defaultOrgId = null;
        for (SysUserOrg row : rows) {
            UserOrgAuthVO.Item item = new UserOrgAuthVO.Item();
            item.setOrgId(row.getOrgId());
            item.setIsDefault(Integer.valueOf(1).equals(row.getIsDefault()));
            SysOrg org = sysOrgService.getById(row.getOrgId());
            if (org != null) {
                item.setOrgName(org.getName());
                item.setOrgCode(org.getCode());
                item.setOrgType(org.getOrgType());
            }
            items.add(item);
            orgIds.add(row.getOrgId());
            if (item.getIsDefault()) {
                defaultOrgId = row.getOrgId();
            }
        }
        UserOrgAuthVO vo = new UserOrgAuthVO();
        vo.setUserId(userId);
        vo.setOrgIds(orgIds);
        vo.setDefaultOrgId(defaultOrgId);
        vo.setItems(items);
        return vo;
    }

    @Override
    public List<MyOrgOptionVO> listMyOrgs(Long userId) {
        List<MyOrgOptionVO> result = new ArrayList<>();
        if (userId != null) {
            // B7-3：有效组织 = 角色授权并集（sys_role_org）∪ 用户直授（sys_user_org）。
            // 缺任一半都会让单据头的组织选择器漏掉组织，故这里必须走合并口径（设计书〇.5）。
            Set<Long> effective = sysRoleOrgService.resolveEffectiveOrgIds(userId);
            // 默认组织只有「直授」才有概念（角色授权不区分默认），故从直授里取
            Long defaultOrgId = null;
            for (SysUserOrg direct : this.list(new LambdaQueryWrapper<SysUserOrg>()
                    .eq(SysUserOrg::getUserId, userId))) {
                if (Integer.valueOf(1).equals(direct.getIsDefault())) {
                    defaultOrgId = direct.getOrgId();
                }
            }
            for (Long orgId : effective) {
                SysOrg org = sysOrgService.getById(orgId);
                if (org != null) {
                    result.add(toOption(org, Objects.equals(orgId, defaultOrgId)));
                }
            }
            // 默认组织排最前（与既有「默认优先」口径一致），其余保持集合顺序
            result.sort((a, b) -> Boolean.compare(Boolean.TRUE.equals(b.getIsDefault()),
                    Boolean.TRUE.equals(a.getIsDefault())));
        }
        if (!result.isEmpty()) {
            return result;
        }
        // 无授权（平台超管 / 尚未配置授权的租户）：回退到本租户全部启用组织，避免选择器为空。
        // 注意：查询由租户拦截器自动带上 tenant_id，绝不跨租户。
        List<SysOrg> enabled = sysOrgService.list(new LambdaQueryWrapper<SysOrg>()
                .eq(SysOrg::getStatus, 1)
                .orderByAsc(SysOrg::getSortNo)
                .orderByAsc(SysOrg::getId));
        for (SysOrg org : enabled) {
            result.add(toOption(org, false));
        }
        return result;
    }

    /** 组装「我的组织」下拉项。 */
    private MyOrgOptionVO toOption(SysOrg org, boolean isDefault) {
        MyOrgOptionVO vo = new MyOrgOptionVO();
        vo.setId(org.getId());
        vo.setName(org.getName());
        vo.setCode(org.getCode());
        vo.setOrgType(org.getOrgType());
        vo.setIsDefault(isDefault);
        return vo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignUserOrgs(Long userId, List<Long> orgIds, Long defaultOrgId) {
        if (userId == null) {
            throw BusinessException.badRequest("用户ID不能为空");
        }
        List<Long> normalized = normalizeOrgIds(orgIds);

        Long effectiveDefault = defaultOrgId;
        if (normalized.isEmpty()) {
            if (effectiveDefault != null) {
                throw BusinessException.badRequest("未选择任何组织时不能指定默认组织");
            }
        } else {
            if (effectiveDefault == null) {
                // 未指定默认 ⇒ 取第一个；保证「有授权就有默认」，与单据默认值口径一致
                effectiveDefault = normalized.get(0);
            } else if (!normalized.contains(effectiveDefault)) {
                throw BusinessException.badRequest("默认组织必须包含在已授权组织内");
            }
        }

        // 组织必须存在（不存在即拒绝，避免绑定到脏 id）
        for (Long orgId : normalized) {
            if (sysOrgService.getById(orgId) == null) {
                throw BusinessException.badRequest("组织不存在：" + orgId);
            }
        }

        // 全量覆盖：先逻辑删除旧绑定
        this.remove(new LambdaQueryWrapper<SysUserOrg>().eq(SysUserOrg::getUserId, userId));

        // 再重建（is_default 至多一个）
        for (Long orgId : normalized) {
            SysUserOrg binding = new SysUserOrg();
            binding.setUserId(userId);
            binding.setOrgId(orgId);
            binding.setIsDefault(Objects.equals(orgId, effectiveDefault) ? 1 : 0);
            this.save(binding);
        }
        log.info("用户组织授权已更新: userId={}, orgCount={}, defaultOrgId={}",
                userId, normalized.size(), effectiveDefault);
    }

    private List<SysUserOrg> listBindings(Long userId) {
        if (userId == null) {
            throw BusinessException.badRequest("用户ID不能为空");
        }
        return this.list(new LambdaQueryWrapper<SysUserOrg>()
                .eq(SysUserOrg::getUserId, userId)
                .orderByDesc(SysUserOrg::getIsDefault)
                .orderByAsc(SysUserOrg::getId));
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
