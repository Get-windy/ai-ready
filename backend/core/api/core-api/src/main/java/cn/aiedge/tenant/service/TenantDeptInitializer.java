package cn.aiedge.tenant.service;

import cn.aiedge.base.entity.Department;
import cn.aiedge.base.mapper.DepartmentMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.module.model.PlatformModules;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 租户级组织架构的初始化器：**租户开通时把系统租户的部门模板复制一套给它**。
 *
 * <p>与 {@link TenantRoleInitializer} 同一机制与理由 —— 业界的做法（金蝶「系统角色 + 标准组织」、
 * 用友 T+ 开通账套、Odoo 装完 HR 模块自带一组默认部门且顶层固定为 Executive Management）
 * 都是**开通账套时自动落一套标准组织架构**，而不是让客户从零手工建。
 * 模板以 SQL 种子维护在 {@code V11.531.0__Seed_Organizations.sql}，系统租户那一套是唯一真源。</p>
 *
 * <p><b>与角色复制最大的差别：部门是树。</b>复制时必须重建父子关系 ——
 * <ul>
 *   <li>新行的 {@code id} 由雪花重新生成（模板 id 绝不可复用：它是主键，会与其他租户撞）；</li>
 *   <li>{@code parent_id} 与 {@code ancestors} 都要按「模板 id → 新 id」映射重写。</li>
 * </ul>
 * 因此必须**自顶向下**逐层生成（父节点先落库拿到新 id），不能并行、不能乱序。
 * {@code ancestors} 尤其关键：它是「本部门及以下」数据权限判定的唯一依据
 * （见 {@code SysUserServiceImpl#loadDeptAndChildIds}），写错不会报错、只会静默算错部门范围。</p>
 *
 * <p><b>幂等</b>：按 {@code dept_code} 判重，已存在的跳过（但仍登记映射，否则它的子节点会找不到父）。
 * 重复审批 / 重跑不会产生第二棵树。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.30
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantDeptInitializer {

    /** 部门模板所在的租户：系统租户。 */
    private static final Long TEMPLATE_TENANT_ID = PlatformModules.SYSTEM_TENANT_ID;

    private final DepartmentMapper departmentMapper;

    /**
     * 为新租户复制一套默认组织架构（幂等）。
     *
     * @param tenantId 目标租户 id
     * @return 本次**新建**的部门数量（已存在的不计入；系统租户自身恒为 0）
     */
    @Transactional(rollbackFor = Exception.class)
    public int initializePresetDepartments(Long tenantId) {
        if (tenantId == null) {
            throw BusinessException.badRequest("租户ID不能为空");
        }
        if (TEMPLATE_TENANT_ID.equals(tenantId)) {
            return 0;
        }

        // 模板 = is_template = 1 的那棵。不能只按 tenant_id 取：
        // 平台自己的组织（技术研发部/安全合规部…）与模板**同在系统租户**，
        // 只按租户取会把平台组织也复制给客户。
        List<Department> templates = departmentMapper.selectTemplatesIgnoreTenant();
        if (templates.isEmpty()) {
            // 不抛异常：模板缺失是**环境/迁移**问题，不该让「租户审批通过」这件正事整体失败。
            // 但必须留下足够显眼的日志，否则表现为「新租户一个部门都没有」而无人知晓原因。
            log.error("部门模板为空：sys_department 中 is_template=1 且 deleted=0 的行数为 0，"
                            + "租户 {} 不会初始化任何部门。请确认迁移 V11.531.0__Seed_Organizations.sql 已执行。",
                    tenantId);
            return 0;
        }

        Map<String, Department> existingByCode = departmentMapper.selectByTenantIdIgnoreTenant(tenantId)
                .stream()
                .filter(d -> d.getDeptCode() != null)
                // 同 code 多行时取 id 最小的那行，保证多次执行结果稳定
                .collect(Collectors.toMap(Department::getDeptCode, d -> d,
                        (a, b) -> a.getId() <= b.getId() ? a : b));

        // 自顶向下：模板的 ancestors 已是全路径，按段数升序即父先于子
        List<Department> ordered = templates.stream()
                .sorted(Comparator
                        .comparingInt((Department d) -> depth(d.getAncestors()))
                        .thenComparing(Department::getSort, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Department::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();

        Map<Long, Long> idMap = new HashMap<>();
        int created = 0;
        for (Department template : ordered) {
            String code = template.getDeptCode();
            if (code == null) {
                continue;
            }
            Department existing = existingByCode.get(code);
            if (existing != null) {
                // 已存在也要登记映射：否则它的子节点在 rewriteAncestors 时找不到父
                idMap.put(template.getId(), existing.getId());
                continue;
            }
            Department dept = copyDept(template, tenantId, idMap);
            departmentMapper.insert(dept);
            idMap.put(template.getId(), dept.getId());
            created++;
            log.info("租户初始化部门: tenantId={}, deptId={}, deptCode={}, parentId={}, ancestors={}",
                    tenantId, dept.getId(), code, dept.getParentId(), dept.getAncestors());
        }

        log.info("租户默认组织架构初始化完成: tenantId={}, 模板 {} 个, 本次新建 {} 个, 已存在 {} 个",
                tenantId, templates.size(), created, templates.size() - created);
        return created;
    }

    /**
     * 按模板生成本租户的部门行。
     *
     * <p>逐字段显式赋值（不用 {@code BeanUtils.copyProperties}）：{@code id} 必须由 MyBatis-Plus
     * 重新生成（{@code IdType.ASSIGN_ID}），{@code tenantId} 换成目标租户，
     * {@code parentId} 与 {@code ancestors} 换成新 id 体系。</p>
     */
    private Department copyDept(Department template, Long tenantId, Map<Long, Long> idMap) {
        LocalDateTime now = LocalDateTime.now();
        Department dept = new Department();
        dept.setTenantId(tenantId);
        dept.setDeptCode(template.getDeptCode());
        dept.setDeptName(template.getDeptName());
        dept.setParentId(resolveParentId(template, idMap));
        dept.setAncestors(rewriteAncestors(template.getAncestors(), idMap));
        dept.setSort(template.getSort());
        // 状态按语义取 0 = 正常；显式给值，不依赖列默认值
        dept.setStatus(template.getStatus() == null ? 0 : template.getStatus());
        dept.setRemark(template.getRemark());
        dept.setDeleted(0);
        dept.setCreateTime(now);
        dept.setUpdateTime(now);
        return dept;
    }

    private Long resolveParentId(Department template, Map<Long, Long> idMap) {
        Long parentId = template.getParentId();
        if (parentId == null || parentId == 0L) {
            return 0L;
        }
        Long mapped = idMap.get(parentId);
        if (mapped == null) {
            // 父节点没被复制（模板不完整 / 排序错乱）⇒ 该行会挂到错误的父下。
            // 直接失败比留下一棵错误的组织树好 —— 部门的错配会静默影响数据权限范围。
            throw new IllegalStateException(
                    "部门模板的父节点未先于子节点复制: deptCode=" + template.getDeptCode()
                            + ", parentId=" + parentId);
        }
        return mapped;
    }

    /**
     * 把模板的 {@code ancestors}（如 {@code "0,9101,9102"}）里除根 {@code 0} 以外的每段换成新 id。
     *
     * <p>写不出来的情况一律抛错：{@code ancestors} 错会让「本部门及以下」静默算错范围，
     * 而那是数据权限的判定依据 —— 宁可开通失败也不要一棵算错范围的树。</p>
     */
    private String rewriteAncestors(String ancestors, Map<Long, Long> idMap) {
        if (ancestors == null || ancestors.isBlank()) {
            return "0";
        }
        StringBuilder sb = new StringBuilder();
        for (String segment : ancestors.split(",")) {
            String token = segment.trim();
            if (token.isEmpty()) {
                continue;
            }
            long oldId;
            try {
                oldId = Long.parseLong(token);
            } catch (NumberFormatException e) {
                throw new IllegalStateException("部门模板 ancestors 含非数字段: " + ancestors);
            }
            if (oldId == 0L) {
                sb.append('0');
                continue;
            }
            Long mapped = idMap.get(oldId);
            if (mapped == null) {
                throw new IllegalStateException("部门模板 ancestors 指向未复制的节点: " + ancestors);
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(mapped);
        }
        return sb.length() == 0 ? "0" : sb.toString();
    }

    /** 路径段数 = 层级深度（{@code "0"} 为 1，{@code "0,1"} 为 2）。排序用，不必精确。 */
    private static int depth(String ancestors) {
        if (ancestors == null || ancestors.isBlank()) {
            return 0;
        }
        return ancestors.split(",").length;
    }
}
