package cn.aiedge.org.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.Department;
import cn.aiedge.base.mapper.DepartmentMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.org.dto.OrgTreeNodeVO;
import cn.aiedge.org.dto.SysOrgVO;
import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.mapper.SysOrgMapper;
import cn.aiedge.org.mapper.SysUserOrgMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * {@link SysOrgServiceImpl} 纯 Mockito 单测（B7-1）。
 *
 * <p>用一张内存 {@code Map} 当"数据库"，让 {@code insert / updateById / selectById /
 * selectChildren / deleteById} 走真实读写路径 —— 断言的是服务端行为（级联、解析、拒绝），
 * 而不是"我告诉 mock 返回什么它就返回什么"。</p>
 */
@ExtendWith(MockitoExtension.class)
class SysOrgServiceImplTest {

    @Mock
    private SysOrgMapper orgMapper;
    @Mock
    private SysUserOrgMapper userOrgMapper;
    @Mock
    private DepartmentMapper departmentMapper;

    private SysOrgServiceImpl service;

    /** 内存表：sys_org。 */
    private final Map<Long, SysOrg> store = new LinkedHashMap<>();
    private long seq = 100L;

    @BeforeEach
    void setUp() {
        service = new SysOrgServiceImpl(userOrgMapper, departmentMapper);
        ReflectionTestUtils.setField(service, "baseMapper", orgMapper);

        lenient().when(orgMapper.insert(any(SysOrg.class))).thenAnswer(inv -> {
            SysOrg org = inv.getArgument(0);
            if (org.getId() == null) {
                org.setId(++seq);
            }
            store.put(org.getId(), org);
            return 1;
        });
        lenient().when(orgMapper.updateById(any(SysOrg.class))).thenAnswer(inv -> {
            SysOrg org = inv.getArgument(0);
            store.put(org.getId(), org);
            return 1;
        });
        lenient().when(orgMapper.selectById(anyLong())).thenAnswer(inv -> {
            Object id = inv.getArgument(0);
            return id == null ? null : store.get(((Number) id).longValue());
        });
        lenient().when(orgMapper.selectChildren(anyLong())).thenAnswer(inv -> {
            Long parentId = ((Number) inv.getArgument(0)).longValue();
            return store.values().stream()
                    .filter(o -> Objects.equals(normalize(o.getParentId()), parentId))
                    .filter(o -> o.getDeleted() == null || o.getDeleted() == 0)
                    .collect(Collectors.toList());
        });
        lenient().when(orgMapper.countChildren(anyLong())).thenAnswer(inv -> {
            Long parentId = ((Number) inv.getArgument(0)).longValue();
            return store.values().stream()
                    .filter(o -> Objects.equals(normalize(o.getParentId()), parentId))
                    .filter(o -> o.getDeleted() == null || o.getDeleted() == 0)
                    .count();
        });
        lenient().when(orgMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(store.values()));
        lenient().when(orgMapper.selectCount(any())).thenReturn(0L);
        lenient().when(orgMapper.deleteById(anyLong())).thenAnswer(inv -> {
            store.remove(((Number) inv.getArgument(0)).longValue());
            return 1;
        });
        // 删除时的用户绑定引用：默认无引用
        lenient().when(userOrgMapper.countUsersByOrgId(anyLong())).thenReturn(0L);
    }

    // ────────────────────────── 法人归属（核心口径） ──────────────────────────

    @Test
    @DisplayName("新建 COMPANY：is_legal_entity=1 且 legal_entity_id 指向自身")
    void createCompanyPointsLegalEntityToItself() {
        Long companyId = service.create(orgRequest("C001", "总部公司", "COMPANY", 0L, null));

        SysOrg saved = store.get(companyId);
        assertEquals(1, saved.getIsLegalEntity());
        assertEquals(companyId, saved.getLegalEntityId());
        assertEquals("0", saved.getLevelPath());
        assertEquals(companyId, service.resolveLegalEntityId(companyId));
    }

    @Test
    @DisplayName("COMPANY 下的子组织：legal_entity_id 继承父（冗余维护，不靠遍历）")
    void childInheritsLegalEntityFromParent() {
        Long companyId = service.create(orgRequest("C001", "总部公司", "COMPANY", 0L, null));
        Long branchId = service.create(orgRequest("B001", "华东分公司", "BRANCH", companyId, null));
        Long storeId = service.create(orgRequest("S001", "上海门店", "STORE", branchId, null));

        assertEquals(companyId, store.get(branchId).getLegalEntityId());
        assertEquals(companyId, store.get(storeId).getLegalEntityId());
        assertEquals(0, store.get(storeId).getIsLegalEntity());
        assertEquals("0," + companyId, store.get(branchId).getLevelPath());
        assertEquals("0," + companyId + "," + branchId, store.get(storeId).getLevelPath());

        // 一条查询定死：解析结果 == 树上的 COMPANY，无需逐层向上找
        assertEquals(companyId, service.resolveLegalEntityId(branchId));
        assertEquals(companyId, service.resolveLegalEntityId(storeId));
    }

    @Test
    @DisplayName("移动子树到另一法人：整个子树的 legal_entity_id 级联刷新")
    void moveSubtreeCascadesLegalEntity() {
        Long companyA = service.create(orgRequest("CA", "A 公司", "COMPANY", 0L, null));
        Long companyB = service.create(orgRequest("CB", "B 公司", "COMPANY", 0L, null));
        Long branch = service.create(orgRequest("BR", "华东分公司", "BRANCH", companyA, null));
        Long storeId = service.create(orgRequest("ST", "上海门店", "STORE", branch, null));

        assertEquals(companyA, store.get(storeId).getLegalEntityId());

        service.move(branch, companyB);

        assertEquals(companyB, store.get(branch).getLegalEntityId());
        assertEquals(companyB, store.get(storeId).getLegalEntityId(), "后代必须一起改，否则归属永久失真");
        assertEquals(companyB, service.resolveLegalEntityId(storeId));
        assertEquals("0," + companyB, store.get(branch).getLevelPath());
        assertEquals("0," + companyB + "," + branch, store.get(storeId).getLevelPath());
    }

    @Test
    @DisplayName("改类型为 COMPANY：自身成为法人，后代归属随之改到它")
    void updateTypeToCompanyMakesItLegalEntity() {
        Long company = service.create(orgRequest("C001", "总部公司", "COMPANY", 0L, null));
        Long branch = service.create(orgRequest("B001", "华东分公司", "BRANCH", company, null));

        SysOrgVO req = new SysOrgVO();
        req.setOrgType("COMPANY");
        service.update(branch, req);

        assertEquals(1, store.get(branch).getIsLegalEntity());
        assertEquals(branch, store.get(branch).getLegalEntityId());
        assertEquals(branch, service.resolveLegalEntityId(branch));
    }

    @Test
    @DisplayName("法人解析：组织不存在时抛业务异常，而不是静默返回 null")
    void resolveLegalEntityThrowsWhenAbsent() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolveLegalEntityId(9999L));
        assertTrue(ex.getMessage().contains("组织不存在"), "实际文案：" + ex.getMessage());
    }

    // ────────────────────────── org_type 校验 ──────────────────────────

    @Test
    @DisplayName("非法 org_type 被拒（不是静默落库）")
    void createRejectsUnknownOrgType() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.create(orgRequest("X", "X", "FOO", 0L, null)));
        assertTrue(ex.getMessage().contains("无效的组织类型"), "实际文案：" + ex.getMessage());
        assertTrue(store.isEmpty(), "非法类型不应落库");
    }

    @Test
    @DisplayName("非 COMPANY 节点不得标记为法人")
    void createRejectsLegalFlagOnNonCompany() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.create(orgRequest("B001", "分公司", "BRANCH", 0L, true)));
        assertTrue(ex.getMessage().contains("仅「公司(法人)」类型可标记为法人"), "实际文案：" + ex.getMessage());
        assertTrue(store.isEmpty());
    }

    @Test
    @DisplayName("org_type 大小写归一（小写 company 也认）")
    void createNormalizesLowercaseOrgType() {
        Long id = service.create(orgRequest("C001", "总部公司", "company", 0L, null));
        assertEquals("COMPANY", store.get(id).getOrgType());
        assertEquals(1, store.get(id).getIsLegalEntity());
    }

    // ────────────────────────── 引用保护 ──────────────────────────

    @Test
    @DisplayName("有子组织时拒绝删除，且不落 deleteById")
    void deleteRejectedWhenHasChildren() {
        Long company = service.create(orgRequest("C001", "总部公司", "COMPANY", 0L, null));
        service.create(orgRequest("B001", "华东分公司", "BRANCH", company, null));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.delete(company));
        assertTrue(ex.getMessage().contains("子组织"), "实际文案：" + ex.getMessage());
        verify(orgMapper, never()).deleteById(anyLong());
        assertTrue(store.containsKey(company));
    }

    @Test
    @DisplayName("已绑定用户时拒绝删除，且提示改用停用")
    void deleteRejectedWhenUsersBound() {
        Long company = service.create(orgRequest("C001", "总部公司", "COMPANY", 0L, null));
        when(userOrgMapper.countUsersByOrgId(company)).thenReturn(3L);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.delete(company));
        assertTrue(ex.getMessage().contains("已绑定 3 个用户"), "实际文案：" + ex.getMessage());
        assertTrue(ex.getMessage().contains("停用"), "应提示改用停用，实际：" + ex.getMessage());
        verify(orgMapper, never()).deleteById(anyLong());
    }

    @Test
    @DisplayName("无引用时可删除")
    void deleteAllowedWhenNoReferences() {
        Long company = service.create(orgRequest("C001", "总部公司", "COMPANY", 0L, null));

        service.delete(company);

        verify(orgMapper).deleteById(company);
        assertFalse(store.containsKey(company));
    }

    // ────────────────────────── 合并树 ──────────────────────────

    @Test
    @DisplayName("合并树：虚拟根下同时挂组织子树与部门子树，部门内部保持自己的父子关系")
    void mergedTreePutsOrgAndDeptUnderVirtualRoot() {
        Long company = service.create(orgRequest("C001", "总部公司", "COMPANY", 0L, null));
        Long branch = service.create(orgRequest("B001", "华东分公司", "BRANCH", company, null));

        Department finance = department(1L, "财务部", "10", 0L);
        Department cashier = department(2L, "出纳组", "1001", 1L);
        when(departmentMapper.selectList(any())).thenReturn(List.of(finance, cashier));

        List<OrgTreeNodeVO> tree = service.mergedTree(null);

        assertEquals(1, tree.size(), "返回单元素列表（虚拟根）");
        OrgTreeNodeVO root = tree.get(0);
        assertEquals("ROOT", root.getNodeType());

        Map<String, OrgTreeNodeVO> byKey = root.getChildren().stream()
                .collect(Collectors.toMap(OrgTreeNodeVO::getKey, n -> n));
        assertTrue(byKey.containsKey("org-" + company));
        assertTrue(byKey.containsKey("dept-1"));
        assertEquals("root", byKey.get("org-" + company).getParentKey());

        // 组织子树
        OrgTreeNodeVO orgNode = byKey.get("org-" + company);
        assertEquals(1, orgNode.getChildren().size());
        assertEquals("org-" + branch, orgNode.getChildren().get(0).getKey());
        assertEquals("总部公司", orgNode.getLegalEntityName(), "法人名称应只读带出");

        // 部门子树：dept-2 挂在 dept-1 下，而不是被拍平
        OrgTreeNodeVO dept1 = byKey.get("dept-1");
        assertEquals(1, dept1.getChildren().size());
        assertEquals("dept-2", dept1.getChildren().get(0).getKey());
        assertEquals("DEPT", dept1.getChildren().get(0).getNodeType());
        assertEquals("dept-1", dept1.getChildren().get(0).getParentKey());
    }

    // ────────────────────────── 租户红线 ──────────────────────────

    @Test
    @DisplayName("红线：sys_org / sys_user_org 必须由租户拦截器自动过滤（不得进入忽略清单）")
    void orgTablesAreNotTenantIgnored() {
        assertFalse(MyBatisPlusConfig.isTenantIgnoredTable("sys_org"),
                "sys_org 进入忽略清单 ⇒ A 租户可见 B 租户组织，红线被破");
        assertFalse(MyBatisPlusConfig.isTenantIgnoredTable("sys_user_org"),
                "sys_user_org 进入忽略清单 ⇒ 跨租户授权，红线被破");
    }

    // ────────────────────────── 辅助 ──────────────────────────

    private SysOrgVO orgRequest(String code, String name, String orgType, Long parentId, Boolean legal) {
        SysOrgVO vo = new SysOrgVO();
        vo.setCode(code);
        vo.setName(name);
        vo.setOrgType(orgType);
        vo.setParentId(parentId);
        vo.setIsLegalEntity(legal);
        return vo;
    }

    private Department department(Long id, String name, String code, Long parentId) {
        Department d = new Department();
        d.setId(id);
        d.setDeptName(name);
        d.setDeptCode(code);
        d.setParentId(parentId);
        d.setSort(0);
        d.setStatus(0);
        return d;
    }

    private static Long normalize(Long parentId) {
        return parentId == null ? 0L : parentId;
    }
}
