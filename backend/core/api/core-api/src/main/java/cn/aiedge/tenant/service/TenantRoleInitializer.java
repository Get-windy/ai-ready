package cn.aiedge.tenant.service;

import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysRoleBillType;
import cn.aiedge.base.entity.SysRolePermission;
import cn.aiedge.base.mapper.SysRoleBillTypeMapper;
import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysRolePermissionMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.module.model.PlatformModules;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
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

    /**
     * 「预置但**不受保护**」的角色码白名单（2026-09-28 新增）。
     *
     * <p>常规预置角色是 {@code is_system = 1}：随租户开通复制，且除平台超管外**任何人不得改/删**
     * （见 {@code SysRoleServiceImpl} 的预置角色保护）。但用户选定的"其他人拿超管权限"方案
     * 要求那个载体角色**可撤销、可修改** —— 于是它必须 {@code is_system = 0}，
     * 而 {@code is_system = 0} 又不会被 {@link #presetTemplates()} 选中复制。</p>
     *
     * <p>此白名单就是解这个矛盾：**照常复制，但不给保护**。
     * 新增白名单成员等于"同意让租户管理员改/删这个预置角色"，请逐一评估后再加。</p>
     */
    private static final Set<String> PRESET_UNPROTECTED_CODES = Set.of("TENANT_ADMIN_DELEGABLE");

    private final SysRoleMapper sysRoleMapper;
    private final SysRolePermissionMapper sysRolePermissionMapper;
    private final SysRoleBillTypeMapper sysRoleBillTypeMapper;
    /** 批量写 sys_role_permission 用（逐条 mapper.insert 在大权限量下太慢）。 */
    private final JdbcTemplate jdbcTemplate;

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
            int billTypes = copyBillTypes(template.getId(), role.getId(), tenantId);
            created++;
            log.info("租户初始化预置角色: tenantId={}, roleId={}, roleCode={}, 权限码={} 个, 单据类型={} 个",
                    tenantId, role.getId(), code, codes, billTypes);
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

    /**
     * 系统租户里的租户级预置角色 = 模板集合。
     *
     * <p>两条入选路径：常规的 {@code is_system = 1}，以及
     * {@link #PRESET_UNPROTECTED_CODES} 里"要复制但不要保护"的白名单角色。</p>
     */
    private List<SysRole> presetTemplates() {
        return sysRoleMapper.selectByTenantIdIgnoreTenant(TEMPLATE_TENANT_ID).stream()
                .filter(r -> Integer.valueOf(1).equals(r.getIsSystem())
                        || PRESET_UNPROTECTED_CODES.contains(r.getRoleCode()))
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
                // 沿用模板的 is_system：常规预置角色是 1（受保护），白名单里的"可撤"角色是 0
                //（租户管理员可改它的授权、可删它 —— 这正是那个角色存在的意义）
                .setIsSystem(template.getIsSystem())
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
        // 批量插入（JDBC batch）：逐条 mapper.insert 在「17 角色 × 每角色几十~几百权限」时
        // 会累积到十几秒（实测租户审批 30s 的大头）。sys_role_permission.id 无默认值，
        // 显式用 MyBatis-Plus 的雪花 IdWorker 生成，与其余实体口径一致。
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        List<Object[]> batch = new ArrayList<>(permissionIds.size());
        for (Long permissionId : permissionIds) {
            batch.add(new Object[]{IdWorker.getId(), targetRoleId, permissionId, tenantId, now});
        }
        jdbcTemplate.batchUpdate(
                "INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time) "
                        + "VALUES (?, ?, ?, ?, ?)",
                batch);
        return permissionIds.size();
    }

    /**
     * 把模板角色的「角色 → 单据类型」授权复制到新角色上。
     *
     * <p><b>⚠️ 2026-09-27 补这一步的原因</b>：原实现只复制了角色定义与
     * {@code sys_role_permission}，**漏了 {@code sys_role_bill_type}**。而前端
     * {@code checkRouteAccess()} 对带 {@code meta.billType} 的路由是 fail-closed ——
     * 用户没有该单据类型就跳 /403。于是新租户的角色一条单据类型授权都没有，
     * 销售订单、采购订单、库存等页面**全部打不开**，表现为「租户登录后看不到任何数据」；
     * 同时前端**没有**配置该授权的入口 ⇒ 空就是永久空，只能靠迁移补。</p>
     *
     * <p>查询走 {@code selectByRoleIdIgnoreTenant}：模板角色属于系统租户(1)，
     * 而开通时会话租户也是 1、目标角色在 N，用普通查询会被租户拦截器收敛。</p>
     *
     * @return 复制的单据类型数量；模板没有配置时返回 0（不报错）
     */
    private int copyBillTypes(Long sourceRoleId, Long targetRoleId, Long tenantId) {
        List<SysRoleBillType> templates =
                sysRoleBillTypeMapper.selectByRoleIdIgnoreTenant(sourceRoleId);
        if (templates == null || templates.isEmpty()) {
            return 0;
        }
        for (SysRoleBillType template : templates) {
            SysRoleBillType row = new SysRoleBillType();
            row.setRoleId(targetRoleId);
            row.setBillType(template.getBillType());
            row.setPermissionLevel(template.getPermissionLevel());
            // 显式盖目标租户：该表不在租户忽略清单里，靠拦截器会盖成**会话租户**（平台 1）
            row.setTenantId(tenantId);
            sysRoleBillTypeMapper.insert(row);
        }
        return templates.size();
    }
}
