package cn.aiedge.erp.finance.subjectmap.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.finance.mapper.AccountSubjectMapper;
import cn.aiedge.erp.finance.model.entity.AccountSubject;
import cn.aiedge.erp.finance.subjectmap.AccountingSubjectRole;
import cn.aiedge.erp.finance.subjectmap.dto.AccountingSubjectMapVO;
import cn.aiedge.erp.finance.subjectmap.entity.AccountingSubjectMap;
import cn.aiedge.erp.finance.subjectmap.mapper.AccountingSubjectMapMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 记账科目映射的解析与管理口径。
 *
 * <p>钉死四件事：</p>
 * <ol>
 *   <li><b>三层回落</b>：租户覆盖行 → 全局默认行(tenant_id=0) → 代码默认值。
 *       最后一层是「配置没落库也不至于记不了账」的保证，必须有测试盯着；</li>
 *   <li><b>全局行与租户行的先后</b>：Mapper 按 tenant_id 升序返回，租户行必须赢；</li>
 *   <li><b>保存时校验科目存在</b>：配错码会让后续每张单据静默记不上账（记账异常不阻断单据），
 *       所以必须在保存那一刻就拒；</li>
 *   <li><b>不许往全局行(tenant_id=0)写</b>：一个租户的改动会影响所有租户。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountingSubjectMapServiceImplTest {

    private static final long TENANT = 2104228493089542145L;

    @Mock
    private AccountingSubjectMapMapper subjectMapMapper;
    @Mock
    private AccountSubjectMapper accountSubjectMapper;

    private AccountingSubjectMapServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AccountingSubjectMapServiceImpl(subjectMapMapper, accountSubjectMapper);
    }

    private static AccountingSubjectMap row(long tenantId, String roleKey, String code) {
        return new AccountingSubjectMap().setTenantId(tenantId).setRoleKey(roleKey).setSubjectCode(code);
    }

    /** 跑一段「当前租户 = TENANT」的代码（租户号来自静态工具，只能静态打桩） */
    private void asTenant(long tenantId, Runnable body) {
        try (MockedStatic<MyBatisPlusConfig> mocked = mockStatic(MyBatisPlusConfig.class)) {
            mocked.when(MyBatisPlusConfig::getCurrentTenantIdValue).thenReturn(tenantId);
            body.run();
        }
    }

    @Test
    @DisplayName("无任何配置行时回落代码默认值（保证配置没落库也记得了账）")
    void fallsBackToCodeDefaultWhenNothingConfigured() {
        when(subjectMapMapper.listEffective(TENANT)).thenReturn(List.of());

        asTenant(TENANT, () -> {
            assertEquals("1122", service.codeOf(AccountingSubjectRole.ACCOUNTS_RECEIVABLE));
            assertEquals("6001", service.codeOf(AccountingSubjectRole.MAIN_REVENUE));
            assertEquals("1403", service.codeOf(AccountingSubjectRole.INVENTORY_PURCHASE));
            assertEquals("1405", service.codeOf(AccountingSubjectRole.INVENTORY_SALES));
        });
    }

    @Test
    @DisplayName("全局默认行生效；租户覆盖行在它之后必须赢")
    void tenantRowOverridesGlobalRow() {
        // Mapper 已保证按 tenant_id 升序（0 在前）
        when(subjectMapMapper.listEffective(TENANT)).thenReturn(List.of(
                row(0L, "main_revenue", "6001"),
                row(TENANT, "main_revenue", "6051"),
                row(0L, "accounts_receivable", "1122")));

        asTenant(TENANT, () -> {
            assertEquals("6051", service.codeOf(AccountingSubjectRole.MAIN_REVENUE),
                    "租户自己配过就必须赢过全局默认行");
            assertEquals("1122", service.codeOf(AccountingSubjectRole.ACCOUNTS_RECEIVABLE),
                    "租户没配的角色仍走全局默认行");
        });
    }

    @Test
    @DisplayName("租户号为 0（平台上下文）时仍认全局默认行")
    void globalTenantHonoursGlobalRow() {
        when(subjectMapMapper.listEffective(0L)).thenReturn(List.of(row(0L, "main_revenue", "6051")));

        asTenant(0L, () -> assertEquals("6051", service.codeOf(AccountingSubjectRole.MAIN_REVENUE),
                "平台上下文（tenant_id=0）应能读到全局默认行 —— 这正是读路径必须绕过多租户插件的原因"));
    }

    @Test
    @DisplayName("保存时科目编码不存在必须拒（否则后续每张单据都会静默记不上账）")
    void saveRejectsUnknownSubjectCode() {
        when(accountSubjectMapper.findBySubjectCode("9999")).thenReturn(Optional.empty());

        asTenant(TENANT, () -> {
            AccountingSubjectMapVO item = new AccountingSubjectMapVO()
                    .setRoleKey(AccountingSubjectRole.MAIN_REVENUE.getKey())
                    .setEffectiveCode("9999");
            BusinessException ex = assertThrows(BusinessException.class, () -> service.save(List.of(item)));
            assertTrue(ex.getMessage().contains("9999"), "报错要说清是哪个码：" + ex.getMessage());
            verify(subjectMapMapper, never()).insertRow(any());
        });
    }

    @Test
    @DisplayName("保存：已有租户行则更新、没有则插入（不往全局行写）")
    void saveInsertsOrUpdatesTenantRowOnly() {
        AccountSubject subject = new AccountSubject();
        subject.setSubjectCode("6051");
        subject.setSubjectName("其他业务收入");
        when(accountSubjectMapper.findBySubjectCode("6051")).thenReturn(Optional.of(subject));

        AccountingSubjectMapVO item = new AccountingSubjectMapVO()
                .setRoleKey(AccountingSubjectRole.MAIN_REVENUE.getKey())
                .setEffectiveCode("6051");

        // ① 没有既有行 → 插入
        when(subjectMapMapper.findOne(TENANT, "main_revenue")).thenReturn(null);
        asTenant(TENANT, () -> service.save(List.of(item)));
        verify(subjectMapMapper).insertRow(any(AccountingSubjectMap.class));

        // ② 有既有行 → 更新，且 tenant_id 锁死在当前租户上
        when(subjectMapMapper.findOne(TENANT, "main_revenue"))
                .thenReturn(row(TENANT, "main_revenue", "6001"));
        asTenant(TENANT, () -> service.save(List.of(item)));
        verify(subjectMapMapper).updateRow(any(AccountingSubjectMap.class));
    }

    @Test
    @DisplayName("无确定租户时拒绝保存（不许一个租户的改动影响所有租户）")
    void saveRejectsWhenTenantNotResolvable() {
        AccountingSubjectMapVO item = new AccountingSubjectMapVO()
                .setRoleKey(AccountingSubjectRole.MAIN_REVENUE.getKey())
                .setEffectiveCode("6001");

        asTenant(0L, () -> assertThrows(BusinessException.class, () -> service.save(List.of(item))));
        verify(subjectMapMapper, never()).insertRow(any());
    }

    @Test
    @DisplayName("列表：未覆盖的角色按默认值显示，覆盖过的标 overridden")
    void listMarksOverriddenRoles() {
        when(subjectMapMapper.listEffective(TENANT)).thenReturn(List.of(
                row(0L, "main_revenue", "6001"),
                row(TENANT, "accounts_receivable", "1221")));
        when(subjectMapMapper.listByTenant(TENANT))
                .thenReturn(List.of(row(TENANT, "accounts_receivable", "1221").setRemark("按新科目表")));
        AccountSubject subject = new AccountSubject();
        subject.setSubjectName("应收账款");
        when(accountSubjectMapper.findBySubjectCode(any())).thenReturn(Optional.of(subject));

        asTenant(TENANT, () -> {
            List<AccountingSubjectMapVO> rows = service.list();
            assertEquals(AccountingSubjectRole.values().length, rows.size(), "每个记账角色都要有一行");

            AccountingSubjectMapVO ar = rows.stream()
                    .filter(r -> "accounts_receivable".equals(r.getRoleKey())).findFirst().orElseThrow();
            assertTrue(ar.getOverridden());
            assertEquals("1221", ar.getEffectiveCode());
            assertEquals("按新科目表", ar.getRemark());

            AccountingSubjectMapVO revenue = rows.stream()
                    .filter(r -> "main_revenue".equals(r.getRoleKey())).findFirst().orElseThrow();
            assertFalse(revenue.getOverridden(), "全局默认行不算「已被本租户覆盖」");
            assertEquals("6001", revenue.getEffectiveCode());
        });
    }

    @Test
    @DisplayName("恢复默认 = 删本租户覆盖行；未知角色拒绝")
    void resetDeletesTenantRow() {
        asTenant(TENANT, () -> {
            service.reset("main_revenue");
            verify(subjectMapMapper).deleteByRole(TENANT, "main_revenue", null);
            assertThrows(BusinessException.class, () -> service.reset("not_a_role"));
        });
    }
}
