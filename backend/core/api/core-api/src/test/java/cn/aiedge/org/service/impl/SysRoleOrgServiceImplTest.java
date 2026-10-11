package cn.aiedge.org.service.impl;

import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.mapper.SysRoleMapper;
import cn.aiedge.base.mapper.SysUserRoleMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.entity.SysRoleOrg;
import cn.aiedge.org.entity.SysUserOrg;
import cn.aiedge.org.mapper.SysRoleOrgMapper;
import cn.aiedge.org.mapper.SysUserOrgMapper;
import cn.aiedge.org.service.SysOrgService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link SysRoleOrgServiceImpl} 纯 Mockito 单测（B7-3）：角色 ↔ 组织/法人授权。
 *
 * <p>钉死三件事：① 保存是**全量覆盖**（先清后建、去重保序、can_operate 统一 1）；
 * ② 校验不通过**不写库**；③ **有效组织集合 = 角色授权并集 ∪ 用户直授**（设计书〇.5 合并口径）。</p>
 */
@ExtendWith(MockitoExtension.class)
class SysRoleOrgServiceImplTest {

    @Mock
    private SysRoleOrgMapper roleOrgMapper;
    @Mock
    private SysUserOrgMapper userOrgMapper;
    @Mock
    private SysOrgService sysOrgService;
    @Mock
    private SysRoleMapper sysRoleMapper;
    @Mock
    private SysUserRoleMapper sysUserRoleMapper;

    private SysRoleOrgServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SysRoleOrgServiceImpl(sysOrgService, sysRoleMapper, sysUserRoleMapper, userOrgMapper);
        ReflectionTestUtils.setField(service, "baseMapper", roleOrgMapper);
    }

    // ══════════════════════ ① 保存：全量覆盖 ══════════════════════

    @Test
    @DisplayName("保存角色授权：先清旧绑定再重建、去重保序、can_operate 统一为 1")
    void assignOverwritesAndDedupes() {
        when(sysRoleMapper.selectById(5L)).thenReturn(role(5L));
        when(sysOrgService.getById(20L)).thenReturn(org(20L));
        when(sysOrgService.getById(10L)).thenReturn(org(10L));
        when(roleOrgMapper.delete(any())).thenReturn(1);
        when(roleOrgMapper.insert(any(SysRoleOrg.class))).thenReturn(1);

        service.assignRoleOrgs(5L, List.of(20L, 10L, 20L));

        ArgumentCaptor<SysRoleOrg> captor = ArgumentCaptor.forClass(SysRoleOrg.class);
        verify(roleOrgMapper, times(2)).insert(captor.capture());
        List<SysRoleOrg> saved = captor.getAllValues();
        assertEquals(List.of(20L, 10L), saved.stream().map(SysRoleOrg::getOrgId).toList(), "去重且保序");
        assertEquals(5L, saved.get(0).getRoleId());
        assertEquals(1, saved.get(0).getCanOperate(), "一期统一置 1（可见/可操作不分离，列先留位）");
        verify(roleOrgMapper).delete(any());
    }

    @Test
    @DisplayName("角色不存在 ⇒ 拒绝，且不写库")
    void assignRejectsMissingRole() {
        when(sysRoleMapper.selectById(5L)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.assignRoleOrgs(5L, List.of(10L)));
        assertTrue(ex.getMessage().contains("角色不存在"), "实际文案：" + ex.getMessage());
        verify(roleOrgMapper, never()).delete(any());
        verify(roleOrgMapper, never()).insert(any(SysRoleOrg.class));
    }

    @Test
    @DisplayName("授权不存在的组织 ⇒ 拒绝，且不写库")
    void assignRejectsMissingOrg() {
        when(sysRoleMapper.selectById(5L)).thenReturn(role(5L));
        when(sysOrgService.getById(10L)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.assignRoleOrgs(5L, List.of(10L)));
        assertTrue(ex.getMessage().contains("组织不存在"), "实际文案：" + ex.getMessage());
        verify(roleOrgMapper, never()).delete(any());
        verify(roleOrgMapper, never()).insert(any(SysRoleOrg.class));
    }

    @Test
    @DisplayName("空授权 ⇒ 清空该角色全部绑定，不新增")
    void assignEmptyClearsAll() {
        when(sysRoleMapper.selectById(5L)).thenReturn(role(5L));
        when(roleOrgMapper.delete(any())).thenReturn(1);

        service.assignRoleOrgs(5L, List.of());

        verify(roleOrgMapper).delete(any());
        verify(roleOrgMapper, never()).insert(any(SysRoleOrg.class));
    }

    @Test
    @DisplayName("角色ID为空 ⇒ 拒绝")
    void assignRequiresRoleId() {
        assertThrows(BusinessException.class, () -> service.assignRoleOrgs(null, List.of(10L)));
        verify(roleOrgMapper, never()).delete(any());
    }

    // ══════════════════════ ② 有效集合：角色并集 ∪ 用户直授 ══════════════════════

    @Test
    @DisplayName("有效集合 = 角色授权并集 ∪ 用户直授（去重）")
    void resolveEffectiveMergesRoleAndDirect() {
        when(sysUserRoleMapper.selectRoleIdsByUserId(7L)).thenReturn(List.of(1L, 2L));
        when(roleOrgMapper.selectList(any())).thenReturn(List.of(grant(10L), grant(20L)));
        when(userOrgMapper.selectList(any())).thenReturn(List.of(direct(20L), direct(30L)));

        Set<Long> result = service.resolveEffectiveOrgIds(7L);

        assertEquals(Set.of(10L, 20L, 30L), result, "角色两条 + 直授两条，20 重复 ⇒ 并集三条");
    }

    @Test
    @DisplayName("用户无任何角色、也无直授 ⇒ 空集合（授权是减权，绝不凭空给权限）")
    void resolveEffectiveEmptyWhenNothingGranted() {
        when(sysUserRoleMapper.selectRoleIdsByUserId(7L)).thenReturn(List.of());
        when(userOrgMapper.selectList(any())).thenReturn(List.of());

        assertTrue(service.resolveEffectiveOrgIds(7L).isEmpty());
        verify(roleOrgMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("用户ID为空 ⇒ 空集合（不查库、不猜）")
    void resolveEffectiveNullUserIsEmpty() {
        assertTrue(service.resolveEffectiveOrgIds(null).isEmpty());
        verify(sysUserRoleMapper, never()).selectRoleIdsByUserId(any());
    }

    // ────────────────────────── 辅助 ──────────────────────────

    private SysRole role(Long id) {
        SysRole r = new SysRole();
        r.setId(id);
        return r;
    }

    private SysOrg org(Long id) {
        SysOrg o = new SysOrg();
        o.setId(id);
        o.setName("组织" + id);
        o.setCode("C" + id);
        o.setOrgType("COMPANY");
        return o;
    }

    private SysRoleOrg grant(Long orgId) {
        SysRoleOrg g = new SysRoleOrg();
        g.setRoleId(1L);
        g.setOrgId(orgId);
        g.setCanOperate(1);
        return g;
    }

    private SysUserOrg direct(Long orgId) {
        SysUserOrg d = new SysUserOrg();
        d.setUserId(7L);
        d.setOrgId(orgId);
        return d;
    }
}
