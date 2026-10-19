package cn.aiedge.erp.finance.expensedoc.service.impl;

import cn.aiedge.base.config.TenantAdminConfig;
import cn.aiedge.base.entity.Department;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.DepartmentMapper;
import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.base.service.SysConfigService;
import cn.aiedge.base.service.SysUserService;
import cn.aiedge.erp.finance.expensedoc.dto.ExpenseApproverSuggestionVO;
import cn.aiedge.erp.finance.expensedoc.entity.ExpenseDoc;
import cn.aiedge.erp.finance.expensedoc.mapper.ExpenseApprovalMapper;
import cn.aiedge.erp.finance.expensedoc.service.ExpenseDocService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 费用审批人四级兜底链（部门负责人 → 审批人配置 → 租户兜底人 → 租户管理员）。
 *
 * <p>为什么必须有它：兜底解析写错**不会抛异常**，只会把单据静默地留在无人可批的状态
 * （旧的 {@code SOURCE_NONE}），或者把审批权兜到停用账号/提交人自己手上。这里钉死四条：</p>
 * <ol>
 *   <li>前两格都无人 → 落租户兜底人；</li>
 *   <li>兜底人已停用 → 落租户管理员（不是卡死）；</li>
 *   <li>部门负责人 == 提交人 → 回避本人，落审批人配置；</li>
 *   <li>同一人不得在同一单重复出现 → 后一级跳过已推荐过的人。</li>
 * </ol>
 *
 * <p>纯 Mockito 单测，不起 Spring、不连库。</p>
 */
@ExtendWith(MockitoExtension.class)
class ExpenseApprovalFallbackChainTest {

    private static final String CFG_LEVEL1 = "expense.approval.level1.approverId";
    private static final String CFG_LEVEL2 = "expense.approval.level2.approverId";
    private static final String CFG_FALLBACK = "expense.approval.fallback.approverId";

    @Mock
    private ExpenseDocService expenseDocService;
    @Mock
    private SysConfigService sysConfigService;
    @Mock
    private SysUserService sysUserService;
    @Mock
    private DepartmentMapper departmentMapper;
    @Mock
    private SysRoleMapper sysRoleMapper;
    @Mock
    private SysUserRoleMapper sysUserRoleMapper;
    @Mock
    private TenantAdminConfig tenantAdminConfig;
    @Mock
    private ExpenseApprovalMapper expenseApprovalMapper;

    @InjectMocks
    private ExpenseApprovalServiceImpl service;

    private ExpenseDoc doc() {
        return new ExpenseDoc()
                .setId(1L)
                .setTenantId(1L)
                .setDeptId(10L)
                .setCreateBy(5L);
    }

    private Department department() {
        Department department = new Department();
        department.setId(10L);
        department.setTenantId(1L);
        return department;
    }

    private SysUser user(Long id, int status) {
        return new SysUser()
                .setId(id)
                .setTenantId(1L)
                .setUsername("u" + id)
                .setNickname("用户" + id)
                .setStatus(status);
    }

    @Test
    @DisplayName("部门无负责人 + 无审批人配置 → 落租户兜底人")
    void shouldFallToFallbackApprover() {
        ExpenseDoc doc = doc();
        when(expenseDocService.getById(1L)).thenReturn(doc);
        when(departmentMapper.selectById(10L)).thenReturn(department());
        when(sysConfigService.getValue(CFG_FALLBACK, null)).thenReturn("9");
        when(sysUserService.getById(9L)).thenReturn(user(9L, 1));

        ExpenseApproverSuggestionVO suggestion = service.suggestApprovers(1L, 1).get(0);

        assertThat(suggestion.getApproverId()).isEqualTo(9L);
        assertThat(suggestion.getSource()).isEqualTo("FALLBACK");
    }

    @Test
    @DisplayName("兜底人已停用 → 自动落租户管理员，不卡死")
    void shouldFallToTenantAdminWhenFallbackDisabled() {
        ExpenseDoc doc = doc();
        when(expenseDocService.getById(1L)).thenReturn(doc);
        when(departmentMapper.selectById(10L)).thenReturn(department());
        when(sysConfigService.getValue(CFG_FALLBACK, null)).thenReturn("9");
        when(sysUserService.getById(9L)).thenReturn(user(9L, 0));

        when(tenantAdminConfig.getRoleCodes()).thenReturn(Set.of("TENANT_ADMIN"));
        SysRole adminRole = new SysRole().setId(100L).setTenantId(1L).setStatus(0);
        when(sysRoleMapper.selectByRoleCode("TENANT_ADMIN", 1L)).thenReturn(adminRole);
        when(sysUserRoleMapper.selectUserIdsByRoleId(100L)).thenReturn(List.of(9L, 7L));
        when(sysUserService.getById(7L)).thenReturn(user(7L, 1));

        ExpenseApproverSuggestionVO suggestion = service.suggestApprovers(1L, 1).get(0);

        assertThat(suggestion.getApproverId()).isEqualTo(7L);
        assertThat(suggestion.getSource()).isEqualTo("TENANT_ADMIN");
    }

    @Test
    @DisplayName("部门负责人 == 提交人 → 回避本人，落审批人配置")
    void shouldSkipApplicantAndUseConfig() {
        ExpenseDoc doc = doc();
        when(expenseDocService.getById(1L)).thenReturn(doc);
        Department department = department();
        department.setLeaderId(5L);
        when(departmentMapper.selectById(10L)).thenReturn(department);
        when(sysConfigService.getValue(CFG_LEVEL1, null)).thenReturn("8");
        when(sysUserService.getById(8L)).thenReturn(user(8L, 1));

        ExpenseApproverSuggestionVO suggestion = service.suggestApprovers(1L, 1).get(0);

        assertThat(suggestion.getApproverId()).isEqualTo(8L);
        assertThat(suggestion.getSource()).isEqualTo("CONFIG");
    }

    @Test
    @DisplayName("多级配置到同一人 → 后一级不得重复推荐同一人")
    void shouldNotRepeatSameApproverAcrossLevels() {
        ExpenseDoc doc = doc();
        when(expenseDocService.getById(1L)).thenReturn(doc);
        when(departmentMapper.selectById(10L)).thenReturn(department());
        when(sysConfigService.getValue(CFG_LEVEL1, null)).thenReturn("8");
        when(sysConfigService.getValue(CFG_LEVEL2, null)).thenReturn("8");
        when(sysUserService.getById(8L)).thenReturn(user(8L, 1));

        when(tenantAdminConfig.getRoleCodes()).thenReturn(Set.of("TENANT_ADMIN"));
        SysRole adminRole = new SysRole().setId(100L).setTenantId(1L).setStatus(0);
        when(sysRoleMapper.selectByRoleCode("TENANT_ADMIN", 1L)).thenReturn(adminRole);
        when(sysUserRoleMapper.selectUserIdsByRoleId(100L)).thenReturn(List.of(7L));
        when(sysUserService.getById(7L)).thenReturn(user(7L, 1));

        List<ExpenseApproverSuggestionVO> suggestions = service.suggestApprovers(1L, 2);

        assertThat(suggestions.get(0).getApproverId()).isEqualTo(8L);
        assertThat(suggestions.get(0).getSource()).isEqualTo("CONFIG");
        assertThat(suggestions.get(1).getApproverId()).isEqualTo(7L);
        assertThat(suggestions.get(1).getSource()).isEqualTo("TENANT_ADMIN");
    }
}
