package cn.aiedge.tenant.service;

import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysRolePermission;
import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysRolePermissionMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.module.model.PlatformModules;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 租户级预置角色的初始化器：**租户开通时把系统租户的预置角色模板复制一套给它**。
 *
 * <p><b>为什么要复制</b>：本仓的预置角色（{@code sys_role.is_system = 1}，见
 * {@code tools/seed-preset-roles.sql}）此前**只建在系统租户（tenant_id = 1）**，
 * 新注册的租户里一个角色都没有 —— 租户管理员登录后既没有「销售员 / 会计 / 仓管员」这类
 * 岗责角色可用，也没有 {@code TENANT_ADMIN} 可以挂到自己身上。
 * 业界的做法（金蝶「系统角色」、用友 T+ 预置角色、SAP {@code SAP_BR_*} 标准业务角色）
 * 都是**开通账套时自动落一套标准角色**，而不是让客户自己从头建。
 * 本类即该流程：以系统租户的同名角色为**模板**，复制「角色定义 + 权限授予」两样东西。</p>
 *
 * <p><b>为什么模板是「系统租户里的同名行」而不是代码里的常量表</b>：
 * 预置角色的定义（名称、编码、排序、备注）与授权规则（哪些权限码属于哪个岗）是**产品配置**，
 * 以 SQL 种子维护在 {@code V11.528.0__Seed_Preset_Roles.sql} 里，可评审、可 diff；
 * 把它再抄进 Java 常量只会产生两份会漂移的定义。系统租户的那一套就是唯一真源。</p>
 *
 * <p><b>只复制租户级（{@code scope = 'TENANT'}）</b>：平台级角色（{@code PLATFORM_OPS} /
 * {@code PLATFORM_SUPPORT} / {@code TENANT_MANAGER} / {@code SUPER_ADMIN}）是**平台自己员工**用的，
 * 不该出现在客户租户的角色列表里 —— 复制过去既是噪音也是越权面。</p>
 *
 * <p><b>复制的角色同样是预置角色（{@code is_system = 1}）</b>：按既定口径，
 * 预置角色**除系统级超级管理员外任何人不得修改/删除/停用**（见
 * {@code SysRoleServiceImpl#assertNotPresetRole}）。租户管理员可以在其之上**新建**自己的角色，
 * 但不能把模板改坏 —— 这正是「同一角色名在不同租户权限不一致、事后无法判断是配置失误还是刻意改动」
 * 这类问题的解药。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.29
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantRoleInitializer {

    /** 预置角色模板所在的租户：系统租户（{@code sys_role.SUPER_ADMIN.tenant_id}）。 */
    private static final Long TEMPLATE_TENANT_ID = PlatformModules.SYSTEM_TENANT_ID;

    /** 只复制租户级角色；平台级角色属于平台自己的员工。 */
    private static final String SCOPE_TENANT = "TENANT";

    private final SysRoleMapper sysRoleMapper;
    private final SysRolePermissionMapper sysRolePermissionMapper;

    /**
     * 为新租户初始化一套租户级预置角色（幂等：已存在的 role_code 跳过，不重复建、不覆盖改）。
     *
     * @param tenantId 目标租户 id
     * @return 本次**新建**的角色数量（已存在的角色不计入；系统租户自身恒为 0）
     */
    @Transactional(rollbackFor = Exception.class)
    public int initializePresetRoles(Long tenantId) {
        if (tenantId == null) {
            throw BusinessException.badRequest("租户ID不能为空");
        }
        if (TEMPLATE_TENANT_ID.equals(tenantId)) {
            // 系统租户本身就是模板来源，复制给自己没有意义（也不该在这里改它）
            return 0;
        }

        List<SysRole> templates = presetTemplates();
        if (templates.isEmpty()) {
            // 不抛异常：模板缺失是**环境/迁移**问题，不该让「租户审批通过」这件正事整体失败。
            // 但必须留下足够显眼的日志，否则表现为「新租户一个角色都没有」而无人知晓原因。
            log.error("租户预置角色模板为空：sys_role 中 tenant_id={} 且 is_system=1 且 scope='{}' 的行数为 0，"
                            + "租户 {} 将不会初始化任何角色。请确认迁移 V11.528.0__Seed_Preset_Roles.sql 已执行。",
                    TEMPLATE_TENANT_ID, SCOPE_TENANT, tenantId);
            return 0;
        }

        Set<String> existingCodes = sysRoleMapper.selectByTenantIdIgnoreTenant(tenantId).stream()
                .map(SysRole::getRoleCode)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        int created = 0;
        for (SysRole template : templates) {
            String code = template.getRoleCode();
            if (code == null || existingCodes.contains(code)) {
                continue;
            }
            SysRole role = copyRole(template, tenantId);
            sysRoleMapper.insert(role);
            int codes = copyPermissions(template.getId(), role.getId(), tenantId);
            created++;
            log.info("租户初始化预置角色: tenantId={}, roleId={}, roleCode={}, 权限码={} 个",
                    tenantId, role.getId(), code, codes);
        }

        log.info("租户预置角色初始化完成: tenantId={}, 模板 {} 个, 本次新建 {} 个, 已存在 {} 个",
                tenantId, templates.size(), created, templates.size() - created);
        return created;
    }

    /**
     * 读本租户的角色（**跨租户安全**：忽略租户隔离，按显式 tenantId 取）。
     *
     * <p>给租户生命周期流程用 —— 那时候会话租户（平台）与目标租户往往不是同一个，
     * 走普通 {@code LambdaQueryWrapper} 会被租户拦截器收敛到会话租户上，读不到目标租户的行。</p>
     */
    public Optional<SysRole> findRole(Long tenantId, String roleCode) {
        if (tenantId == null || roleCode == null) {
            return Optional.empty();
        }
        return sysRoleMapper.selectByTenantIdIgnoreTenant(tenantId).stream()
                .filter(r -> roleCode.equals(r.getRoleCode()))
                .findFirst();
    }

    /** 系统租户里的租户级预置角色 = 模板集合。 */
    private List<SysRole> presetTemplates() {
        return sysRoleMapper.selectByTenantIdIgnoreTenant(TEMPLATE_TENANT_ID).stream()
                .filter(r -> Integer.valueOf(1).equals(r.getIsSystem()))
                .filter(r -> SCOPE_TENANT.equals(r.getScope()))
                .toList();
    }

    /**
     * 按模板生成本租户的角色行。
     *
     * <p>逐字段显式赋值（不用 {@code BeanUtils.copyProperties}）：{@code id} 必须由雪花算法重新生成，
     * {@code tenantId} 必须换成目标租户，其余字段与模板一致。</p>
     */
    private SysRole copyRole(SysRole template, Long tenantId) {
        LocalDateTime now = LocalDateTime.now();
        return new SysRole()
                .setTenantId(tenantId)
                .setRoleName(template.getRoleName())
                .setRoleCode(template.getRoleCode())
                .setRoleType(template.getRoleType())
                .setScope(template.getScope())
                .setIsSystem(1)
                .setDataScope(template.getDataScope())
                .setSort(template.getSort())
                // 状态按语义取 0 = 正常（模板自身也是 0）；显式给值，不依赖列默认值
                .setStatus(0)
                .setRemark(template.getRemark())
                .setDeleted(0)
                .setCreateTime(now)
                .setUpdateTime(now);
    }

    /**
     * 把模板角色的权限授予复制到新角色上。
     *
     * <p>{@code permissionId} 直接沿用（{@code sys_permission} 是全局表，与租户无关）；
     * 只换 {@code roleId} 与 {@code tenantId}。逐条 {@code insert} 而不是批量：
     * 本仓 {@code SysRolePermissionMapper} 的历史批量方法没有 SQL 绑定（调用即
     * {@code Invalid bound statement}），已在 {@code SysRoleServiceImpl} 踩过同一个坑。</p>
     *
     * @return 复制的权限码数量；模板没有授权时返回 0（不报错 —— 例如某个岗责角色本就无码）
     */
    private int copyPermissions(Long sourceRoleId, Long targetRoleId, Long tenantId) {
        List<Long> permissionIds = sysRoleMapper.selectPermissionIdsByRoleId(sourceRoleId);
        if (permissionIds == null || permissionIds.isEmpty()) {
            return 0;
        }
        for (Long permissionId : permissionIds) {
            SysRolePermission rp = new SysRolePermission();
            rp.setRoleId(targetRoleId);
            rp.setPermissionId(permissionId);
            rp.setTenantId(tenantId);
            rp.setCreateTime(LocalDateTime.now());
            sysRolePermissionMapper.insert(rp);
        }
        return permissionIds.size();
    }
}
