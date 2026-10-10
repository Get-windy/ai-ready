package cn.aiedge.org.service.impl;

import cn.aiedge.base.entity.Department;
import cn.aiedge.base.mapper.DepartmentMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.PageResult;
import cn.aiedge.org.dto.OrgTreeNodeVO;
import cn.aiedge.org.dto.SysOrgQueryRequest;
import cn.aiedge.org.dto.SysOrgVO;
import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.mapper.SysOrgMapper;
import cn.aiedge.org.mapper.SysUserOrgMapper;
import cn.aiedge.org.model.OrgType;
import cn.aiedge.org.service.SysOrgService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 组织主数据服务实现（B7-1）。
 *
 * <p>树形结构在内存里组装（不用递归 CTE）：一次取全本租户节点后按 {@code parentId} 建树，
 * 避免多租户拦截器对 CTE 注入错误别名的问题（与 {@code BasCostCenterServiceImpl} 同口径）。</p>
 *
 * <p><b>法人归属</b>：{@code legal_entity_id} 在新建 / 改类型 / 改上级时由本类
 * **级联维护**（{@link #cascadeLegalEntity}）。因此
 * {@link #resolveLegalEntityId(Long)} 只需读一行 —— 不靠遍历祖先猜。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SysOrgServiceImpl extends ServiceImpl<SysOrgMapper, SysOrg> implements SysOrgService {

    /** 根级组织的祖级路径（与建表默认值口径一致）。 */
    private static final String ROOT_LEVEL_PATH = "0";

    /** 法人标记：是。 */
    private static final int LEGAL_YES = 1;

    /** 法人标记：否。 */
    private static final int LEGAL_NO = 0;

    /** 用户组织授权 Mapper：删除组织前校验 sys_user_org.org_id 引用（不新增自定义 Service 依赖，避免循环）。 */
    private final SysUserOrgMapper sysUserOrgMapper;

    /** 部门 Mapper：合并树读取 sys_department（A 案：只读，不改其语义与数据）。 */
    private final DepartmentMapper departmentMapper;

    // ────────────────────────── 查询 ──────────────────────────

    @Override
    public PageResult<SysOrgVO> pageList(SysOrgQueryRequest request) {
        LambdaQueryWrapper<SysOrg> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(request.getCode())) {
            wrapper.like(SysOrg::getCode, request.getCode());
        }
        if (StringUtils.hasText(request.getName())) {
            wrapper.like(SysOrg::getName, request.getName());
        }
        if (StringUtils.hasText(request.getOrgType())) {
            wrapper.eq(SysOrg::getOrgType, request.getOrgType());
        }
        if (request.getParentId() != null) {
            wrapper.eq(SysOrg::getParentId, normalizeParentId(request.getParentId()));
        }
        if (request.getStatus() != null) {
            wrapper.eq(SysOrg::getStatus, request.getStatus());
        }
        wrapper.orderByAsc(SysOrg::getSortNo).orderByAsc(SysOrg::getId);

        Page<SysOrg> page = new Page<>(request.getPageNum(), request.getPageSize());
        Page<SysOrg> result = this.page(page, wrapper);

        List<SysOrgVO> voList = result.getRecords().stream()
                .map(this::convertToVO)
                .collect(Collectors.toList());
        return PageResult.of(voList, result.getTotal(), request.getPageNum(), request.getPageSize());
    }

    @Override
    public List<SysOrgVO> listTree(Integer status) {
        LambdaQueryWrapper<SysOrg> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(SysOrg::getStatus, status);
        }
        wrapper.orderByAsc(SysOrg::getSortNo).orderByAsc(SysOrg::getId);
        List<SysOrg> all = this.list(wrapper);

        Map<Long, SysOrg> index = all.stream()
                .collect(Collectors.toMap(SysOrg::getId, o -> o, (a, b) -> a, LinkedHashMap::new));
        return buildOrgVOs(all, 0L, index);
    }

    @Override
    public SysOrgVO getDetail(Long id) {
        SysOrg org = this.getById(id);
        if (org == null) {
            throw BusinessException.notFound("组织不存在");
        }
        return convertToVO(org);
    }

    @Override
    public Long resolveLegalEntityId(Long orgId) {
        SysOrg org = this.getById(orgId);
        if (org == null) {
            throw BusinessException.notFound("组织不存在");
        }
        // ★ 一条查询定死：COMPANY 自己是法人；其余直接读冗余列，**不遍历祖先猜**。
        //   该列由本类在新建 / 改父子关系时级联维护，见 cascadeLegalEntity。
        if (isLegalEntity(org)) {
            return org.getId();
        }
        return org.getLegalEntityId();
    }

    @Override
    public List<OrgTreeNodeVO> mergedTree(Integer status) {
        LambdaQueryWrapper<SysOrg> orgWrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            orgWrapper.eq(SysOrg::getStatus, status);
        }
        orgWrapper.orderByAsc(SysOrg::getSortNo).orderByAsc(SysOrg::getId);
        List<SysOrg> orgs = this.list(orgWrapper);
        Map<Long, SysOrg> orgIndex = orgs.stream()
                .collect(Collectors.toMap(SysOrg::getId, o -> o, (a, b) -> a, LinkedHashMap::new));

        List<OrgTreeNodeVO> orgRoots = buildOrgNodes(orgs, 0L, orgIndex);

        // 部门树（只读；sys_department 的语义与数据一律不动）
        List<Department> depts = departmentMapper.selectList(
                new LambdaQueryWrapper<Department>().orderByAsc(Department::getSort));
        List<OrgTreeNodeVO> deptRoots = buildDeptNodes(depts == null ? Collections.emptyList() : depts, 0L);

        OrgTreeNodeVO root = new OrgTreeNodeVO();
        root.setKey("root");
        root.setId(0L);
        root.setNodeType("ROOT");
        root.setName("组织架构");
        List<OrgTreeNodeVO> children = new ArrayList<>(orgRoots);
        children.addAll(deptRoots);
        root.setChildren(children);

        return List.of(root);
    }

    @Override
    public boolean checkCodeExists(String code) {
        return this.count(new LambdaQueryWrapper<SysOrg>()
                .eq(SysOrg::getCode, code)) > 0;
    }

    @Override
    public boolean checkCodeExists(String code, Long excludeId) {
        return this.count(new LambdaQueryWrapper<SysOrg>()
                .eq(SysOrg::getCode, code)
                .ne(excludeId != null, SysOrg::getId, excludeId)) > 0;
    }

    @Override
    public long countChildren(Long id) {
        Long children = baseMapper.countChildren(id);
        return children == null ? 0L : children;
    }

    // ────────────────────────── 写入 ──────────────────────────

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long create(SysOrgVO request) {
        OrgType type = requireValidOrgType(request.getOrgType());
        if (!StringUtils.hasText(request.getCode())) {
            throw BusinessException.badRequest("组织编码不能为空");
        }
        if (!StringUtils.hasText(request.getName())) {
            throw BusinessException.badRequest("组织名称不能为空");
        }
        String code = request.getCode().trim();
        if (checkCodeExists(code)) {
            throw BusinessException.badRequest("组织编码已存在：" + code);
        }
        if (Boolean.TRUE.equals(request.getIsLegalEntity()) && !type.isLegalEntity()) {
            throw BusinessException.badRequest("仅「公司(法人)」类型可标记为法人");
        }

        Long parentId = normalizeParentId(request.getParentId());
        SysOrg parent = null;
        if (parentId > 0) {
            parent = this.getById(parentId);
            if (parent == null) {
                throw BusinessException.badRequest("父组织不存在");
            }
        }

        SysOrg org = new SysOrg();
        org.setCode(code);
        org.setName(request.getName().trim());
        org.setParentId(parentId);
        org.setOrgType(type.name());
        org.setIsLegalEntity(type.isLegalEntity() ? LEGAL_YES : LEGAL_NO);
        org.setLevelPath(levelPathOfParent(parent));
        org.setStatus(request.getStatus() == null ? 1 : request.getStatus());
        org.setSortNo(request.getSortNo() == null ? 0 : request.getSortNo());
        org.setRemark(request.getRemark());
        // 法人归属：COMPANY 保存后指向自身（需 id）；其余取父的归属
        org.setLegalEntityId(type.isLegalEntity() ? null
                : (parent == null ? null : parent.getLegalEntityId()));
        if (type.isLegalEntity()) {
            applyLegalFields(org, request);
        } else {
            clearLegalFields(org);
        }

        this.save(org);
        if (type.isLegalEntity()) {
            org.setLegalEntityId(org.getId());
            this.updateById(org);
        }
        log.info("创建组织成功: id={}, code={}, type={}, legalEntityId={}",
                org.getId(), org.getCode(), org.getOrgType(), org.getLegalEntityId());
        return org.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void update(Long id, SysOrgVO request) {
        SysOrg org = this.getById(id);
        if (org == null) {
            throw BusinessException.notFound("组织不存在");
        }

        if (StringUtils.hasText(request.getCode())) {
            String code = request.getCode().trim();
            if (checkCodeExists(code, id)) {
                throw BusinessException.badRequest("组织编码已存在：" + code);
            }
            org.setCode(code);
        }
        if (StringUtils.hasText(request.getName())) {
            org.setName(request.getName().trim());
        }
        if (request.getStatus() != null) {
            org.setStatus(request.getStatus());
        }
        if (request.getSortNo() != null) {
            org.setSortNo(request.getSortNo());
        }
        org.setRemark(request.getRemark());

        // 组织类型：未传则沿用原值；变了则重算 isLegalEntity 与法人归属
        OrgType newType = request.getOrgType() != null
                ? requireValidOrgType(request.getOrgType())
                : OrgType.fromCode(org.getOrgType());
        if (newType == null) {
            throw BusinessException.badRequest("无效的组织类型：" + org.getOrgType());
        }
        if (Boolean.TRUE.equals(request.getIsLegalEntity()) && !newType.isLegalEntity()) {
            throw BusinessException.badRequest("仅「公司(法人)」类型可标记为法人");
        }
        boolean typeChanged = !newType.name().equals(org.getOrgType());
        org.setOrgType(newType.name());
        org.setIsLegalEntity(newType.isLegalEntity() ? LEGAL_YES : LEGAL_NO);
        if (newType.isLegalEntity()) {
            applyLegalFields(org, request);
        } else {
            clearLegalFields(org);
        }

        // 上级：变了则防环 + 重算自身层级路径
        boolean parentChanged = false;
        if (request.getParentId() != null) {
            Long newParentId = normalizeParentId(request.getParentId());
            parentChanged = !Objects.equals(normalizeParentId(org.getParentId()), newParentId);
            if (parentChanged) {
                checkParentCycle(id, newParentId);
                org.setParentId(newParentId);
            }
        }
        if (parentChanged || typeChanged) {
            org.setLevelPath(levelPathOfParentId(org.getParentId()));
        }

        Long oldLegalEntityId = org.getLegalEntityId();
        Long newLegalEntityId = newType.isLegalEntity()
                ? id
                : (normalizeParentId(org.getParentId()) > 0
                        ? legalEntityIdOfParent(org.getParentId())
                        : null);
        org.setLegalEntityId(newLegalEntityId);

        this.updateById(org);

        // 自身层级变了 → 递归重算后代 levelPath
        if (parentChanged) {
            refreshDescendantLevelPath(id, org.getLevelPath());
        }
        // 自身法人归属变了（改类型 / 改上级）→ 递归刷新后代（子树内若还有 COMPANY 则其自成法人）
        if (parentChanged || typeChanged || !Objects.equals(oldLegalEntityId, newLegalEntityId)) {
            cascadeLegalEntity(id, newLegalEntityId);
        }
        log.info("更新组织成功: id={}, typeChanged={}, parentChanged={}, legalEntityId={}",
                id, typeChanged, parentChanged, newLegalEntityId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStatus(Long id, Integer status) {
        SysOrg org = this.getById(id);
        if (org == null) {
            throw BusinessException.notFound("组织不存在");
        }
        org.setStatus(status);
        this.updateById(org);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateSort(Long id, Integer sortNo) {
        SysOrg org = this.getById(id);
        if (org == null) {
            throw BusinessException.notFound("组织不存在");
        }
        org.setSortNo(sortNo);
        this.updateById(org);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void move(Long id, Long targetParentId) {
        SysOrg org = this.getById(id);
        if (org == null) {
            throw BusinessException.notFound("组织不存在");
        }
        Long newParentId = normalizeParentId(targetParentId);
        if (Objects.equals(normalizeParentId(org.getParentId()), newParentId)) {
            return;
        }
        if (newParentId > 0 && this.getById(newParentId) == null) {
            throw BusinessException.badRequest("目标父组织不存在");
        }
        checkParentCycle(id, newParentId);

        org.setParentId(newParentId);
        org.setLevelPath(levelPathOfParentId(newParentId));
        Long newLegalEntityId = isLegalEntity(org)
                ? id
                : (newParentId > 0 ? legalEntityIdOfParent(newParentId) : null);
        org.setLegalEntityId(newLegalEntityId);
        this.updateById(org);

        refreshDescendantLevelPath(id, org.getLevelPath());
        cascadeLegalEntity(id, newLegalEntityId);
        log.info("移动组织成功: id={}, newParentId={}, legalEntityId={}", id, newParentId, newLegalEntityId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        SysOrg org = this.getById(id);
        if (org == null) {
            throw BusinessException.notFound("组织不存在");
        }

        // 引用保护 ①：有子组织
        long children = countChildren(id);
        if (children > 0) {
            throw BusinessException.badRequest("该组织下还有 " + children + " 个子组织，无法删除，请先删除或移动子组织");
        }

        // 引用保护 ②：已绑定用户（sys_user_org.org_id）
        //   本批尚无业务单据引用组织，故**不**加恒为 0 的空壳检查（沿用 CustomerGradeController 的 countUsedByX 范式）。
        Long userCountRaw = sysUserOrgMapper.countUsersByOrgId(id);
        long userCount = userCountRaw == null ? 0L : userCountRaw;
        if (userCount > 0) {
            throw BusinessException.badRequest("该组织已绑定 " + userCount + " 个用户，无法删除，请改用「停用」");
        }

        this.removeById(id);
        log.info("删除组织成功: id={}", id);
    }

    // ────────────────────────── 级联与校验 ──────────────────────────

    /**
     * 递归刷新后代的 {@code legal_entity_id}。
     *
     * <p>规则：子树内遇到新的 {@code COMPANY} 节点，它就是该分支自己的法人 ⇒ 该分支的
     * 归属改为它自身；否则继承传下来的 {@code legalEntityId}。这样「改上级 / 改类型」
     * 之后，任何节点的 {@code legal_entity_id} 都能一条查询读出，不需要运行时遍历祖先。</p>
     */
    private void cascadeLegalEntity(Long orgId, Long legalEntityId) {
        List<SysOrg> children = baseMapper.selectChildren(orgId);
        if (children == null) {
            return;
        }
        for (SysOrg child : children) {
            Long childLegal = isLegalEntity(child) ? child.getId() : legalEntityId;
            if (!Objects.equals(child.getLegalEntityId(), childLegal)) {
                child.setLegalEntityId(childLegal);
                this.updateById(child);
            }
            cascadeLegalEntity(child.getId(), childLegal);
        }
    }

    /**
     * 递归刷新后代的 {@code levelPath}（自身层级变化后，子树每层路径都要同步前缀）。
     */
    private void refreshDescendantLevelPath(Long orgId, String orgLevelPath) {
        List<SysOrg> children = baseMapper.selectChildren(orgId);
        if (children == null) {
            return;
        }
        String base = StringUtils.hasText(orgLevelPath) ? orgLevelPath : ROOT_LEVEL_PATH;
        for (SysOrg child : children) {
            String childPath = base + "," + orgId;
            child.setLevelPath(childPath);
            this.updateById(child);
            refreshDescendantLevelPath(child.getId(), childPath);
        }
    }

    /**
     * 防环校验：新上级不能是自己，也不能是自己的后代。
     */
    private void checkParentCycle(Long id, Long newParentId) {
        Long normalized = normalizeParentId(newParentId);
        if (normalized <= 0) {
            return;
        }
        if (id.equals(normalized)) {
            throw BusinessException.badRequest("不能将组织移动到自己下面");
        }
        if (isDescendant(id, normalized)) {
            throw BusinessException.badRequest("不能将组织移动到自己的子组织下");
        }
    }

    /** targetId 是否为 id 的后代（沿 parentId 向上回溯）。 */
    private boolean isDescendant(Long id, Long targetId) {
        if (Objects.equals(id, targetId)) {
            return true;
        }
        SysOrg target = this.getById(targetId);
        if (target == null || normalizeParentId(target.getParentId()) <= 0) {
            return false;
        }
        return isDescendant(id, target.getParentId());
    }

    /**
     * 计算「父之下的层级路径」：{@code 父路径 + "," + 父id}；顶层返回 {@code "0"}。
     *
     * <p>须先确认父存在（create / update / move 各自已校验）。</p>
     */
    private String levelPathOfParent(SysOrg parent) {
        if (parent == null) {
            return ROOT_LEVEL_PATH;
        }
        String parentPath = StringUtils.hasText(parent.getLevelPath())
                ? parent.getLevelPath() : ROOT_LEVEL_PATH;
        return parentPath + "," + parent.getId();
    }

    private String levelPathOfParentId(Long parentId) {
        Long normalized = normalizeParentId(parentId);
        if (normalized <= 0) {
            return ROOT_LEVEL_PATH;
        }
        SysOrg parent = this.getById(normalized);
        if (parent == null) {
            throw BusinessException.badRequest("父组织不存在");
        }
        return levelPathOfParent(parent);
    }

    /** 取父的法人归属（COMPANY 父即其自身）。 */
    private Long legalEntityIdOfParent(Long parentId) {
        Long normalized = normalizeParentId(parentId);
        if (normalized <= 0) {
            return null;
        }
        SysOrg parent = this.getById(normalized);
        if (parent == null) {
            throw BusinessException.badRequest("父组织不存在");
        }
        return isLegalEntity(parent) ? parent.getId() : parent.getLegalEntityId();
    }

    private OrgType requireValidOrgType(String orgType) {
        if (!StringUtils.hasText(orgType)) {
            throw BusinessException.badRequest("组织类型不能为空");
        }
        OrgType type = OrgType.fromCode(orgType);
        if (type == null) {
            throw BusinessException.badRequest("无效的组织类型：" + orgType);
        }
        return type;
    }

    private boolean isLegalEntity(SysOrg org) {
        return Integer.valueOf(LEGAL_YES).equals(org.getIsLegalEntity());
    }

    private void applyLegalFields(SysOrg org, SysOrgVO request) {
        org.setLegalPerson(request.getLegalPerson());
        org.setTaxNo(request.getTaxNo());
        org.setRegAddress(request.getRegAddress());
        org.setInvoiceTitle(request.getInvoiceTitle());
        org.setBankName(request.getBankName());
        org.setBankAccount(request.getBankAccount());
    }

    /** 非法人节点不得残留法人要素（否则「这是谁的税号」会被误读）。 */
    private void clearLegalFields(SysOrg org) {
        org.setLegalPerson(null);
        org.setTaxNo(null);
        org.setRegAddress(null);
        org.setInvoiceTitle(null);
        org.setBankName(null);
        org.setBankAccount(null);
    }

    private Long normalizeParentId(Long parentId) {
        return parentId == null ? 0L : parentId;
    }

    // ────────────────────────── VO / 树组装 ──────────────────────────

    private List<OrgTreeNodeVO> buildOrgNodes(List<SysOrg> all, Long parentId, Map<Long, SysOrg> index) {
        List<OrgTreeNodeVO> result = new ArrayList<>();
        for (SysOrg org : all) {
            if (!normalizeParentId(org.getParentId()).equals(parentId)) {
                continue;
            }
            OrgTreeNodeVO node = new OrgTreeNodeVO();
            node.setKey("org-" + org.getId());
            node.setId(org.getId());
            node.setNodeType("ORG");
            node.setName(org.getName());
            node.setCode(org.getCode());
            node.setOrgType(org.getOrgType());
            node.setOrgTypeLabel(labelOf(org.getOrgType()));
            node.setIsLegalEntity(isLegalEntity(org));
            node.setLegalEntityId(org.getLegalEntityId());
            node.setLegalEntityName(legalEntityName(org.getLegalEntityId(), index));
            node.setStatus(org.getStatus());
            node.setSortNo(org.getSortNo());
            node.setParentKey(parentId == 0L ? "root" : "org-" + parentId);
            node.setChildren(buildOrgNodes(all, org.getId(), index));
            result.add(node);
        }
        return result;
    }

    private List<OrgTreeNodeVO> buildDeptNodes(List<Department> all, Long parentId) {
        List<OrgTreeNodeVO> result = new ArrayList<>();
        for (Department dept : all) {
            if (!normalizeParentId(dept.getParentId()).equals(parentId)) {
                continue;
            }
            OrgTreeNodeVO node = new OrgTreeNodeVO();
            node.setKey("dept-" + dept.getId());
            node.setId(dept.getId());
            node.setNodeType("DEPT");
            node.setName(dept.getDeptName());
            node.setCode(dept.getDeptCode());
            node.setStatus(dept.getStatus());
            node.setSortNo(dept.getSort());
            node.setParentKey(parentId == 0L ? "root" : "dept-" + parentId);
            node.setChildren(buildDeptNodes(all, dept.getId()));
            result.add(node);
        }
        return result;
    }

    private List<SysOrgVO> buildOrgVOs(List<SysOrg> all, Long parentId, Map<Long, SysOrg> index) {
        List<SysOrgVO> result = new ArrayList<>();
        for (SysOrg org : all) {
            if (!normalizeParentId(org.getParentId()).equals(parentId)) {
                continue;
            }
            SysOrgVO vo = convertToVO(org);
            vo.setLegalEntityName(legalEntityName(org.getLegalEntityId(), index));
            vo.setChildren(buildOrgVOs(all, org.getId(), index));
            result.add(vo);
        }
        return result;
    }

    private SysOrgVO convertToVO(SysOrg org) {
        SysOrgVO vo = new SysOrgVO();
        BeanUtils.copyProperties(org, vo);
        vo.setIsLegalEntity(isLegalEntity(org));
        vo.setOrgTypeLabel(labelOf(org.getOrgType()));
        vo.setLevel(levelOf(org.getLevelPath()));
        if (normalizeParentId(org.getParentId()) > 0) {
            SysOrg parent = this.getById(org.getParentId());
            if (parent != null) {
                vo.setParentName(parent.getName());
            }
        }
        if (vo.getLegalEntityName() == null && org.getLegalEntityId() != null
                && !Objects.equals(org.getLegalEntityId(), org.getId())) {
            SysOrg legal = this.getById(org.getLegalEntityId());
            if (legal != null) {
                vo.setLegalEntityName(legal.getName());
            }
        }
        return vo;
    }

    private String legalEntityName(Long legalEntityId, Map<Long, SysOrg> index) {
        if (legalEntityId == null || index == null) {
            return null;
        }
        SysOrg legal = index.get(legalEntityId);
        return legal == null ? null : legal.getName();
    }

    private String labelOf(String orgType) {
        OrgType type = OrgType.fromCode(orgType);
        return type == null ? null : type.getLabel();
    }

    private int levelOf(String levelPath) {
        if (!StringUtils.hasText(levelPath)) {
            return 0;
        }
        int parts = levelPath.split(",").length;
        return Math.max(parts - 1, 0);
    }
}
