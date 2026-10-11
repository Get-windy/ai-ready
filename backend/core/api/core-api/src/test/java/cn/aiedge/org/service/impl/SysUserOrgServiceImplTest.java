package cn.aiedge.org.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.org.dto.UserOrgAuthVO;
import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.entity.SysUserOrg;
import cn.aiedge.org.mapper.SysUserOrgMapper;
import cn.aiedge.org.service.SysOrgService;
import cn.aiedge.org.service.SysRoleOrgService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link SysUserOrgServiceImpl} 纯 Mockito 单测（B7-1）：用户 ↔ 组织授权。
 */
@ExtendWith(MockitoExtension.class)
class SysUserOrgServiceImplTest {

    @Mock
    private SysUserOrgMapper bindingMapper;
    @Mock
    private SysOrgService sysOrgService;
    @Mock
    private SysRoleOrgService sysRoleOrgService;

    private SysUserOrgServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SysUserOrgServiceImpl(sysOrgService, sysRoleOrgService);
        ReflectionTestUtils.setField(service, "baseMapper", bindingMapper);
    }

    @Test
    @DisplayName("未指定默认组织时取第一个；去重且保序；is_default 至多一个")
    void assignAutoPicksFirstAsDefault() {
        when(sysOrgService.getById(20L)).thenReturn(org(20L, "B 门店"));
        when(sysOrgService.getById(10L)).thenReturn(org(10L, "A 门店"));
        when(bindingMapper.delete(any())).thenReturn(1);
        when(bindingMapper.insert(any(SysUserOrg.class))).thenReturn(1);

        service.assignUserOrgs(7L, List.of(20L, 10L, 20L), null);

        ArgumentCaptor<SysUserOrg> captor = ArgumentCaptor.forClass(SysUserOrg.class);
        verify(bindingMapper, times(2)).insert(captor.capture());
        List<SysUserOrg> saved = captor.getAllValues();
        assertEquals(List.of(20L, 10L), saved.stream().map(SysUserOrg::getOrgId).toList(), "去重且保序");
        assertEquals(1, saved.get(0).getIsDefault());
        assertEquals(0, saved.get(1).getIsDefault());
        assertEquals(7L, saved.get(0).getUserId());
        // 全量覆盖：旧绑定先被清掉
        verify(bindingMapper).delete(any());
    }

    @Test
    @DisplayName("默认组织不在授权列表内 ⇒ 拒绝，且不写库")
    void assignRejectsDefaultOutsideSelection() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.assignUserOrgs(7L, List.of(10L), 99L));
        assertTrue(ex.getMessage().contains("默认组织必须包含在已授权组织内"), "实际文案：" + ex.getMessage());
        verify(bindingMapper, never()).delete(any());
        verify(bindingMapper, never()).insert(any(SysUserOrg.class));
    }

    @Test
    @DisplayName("授权不存在的组织 ⇒ 拒绝，且不写库")
    void assignRejectsMissingOrg() {
        when(sysOrgService.getById(10L)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.assignUserOrgs(7L, List.of(10L), null));
        assertTrue(ex.getMessage().contains("组织不存在"), "实际文案：" + ex.getMessage());
        verify(bindingMapper, never()).delete(any());
        verify(bindingMapper, never()).insert(any(SysUserOrg.class));
    }

    @Test
    @DisplayName("空授权 + 无默认 ⇒ 清空该用户全部绑定，不新增")
    void assignEmptyClearsAll() {
        when(bindingMapper.delete(any())).thenReturn(1);

        service.assignUserOrgs(7L, List.of(), null);

        verify(bindingMapper).delete(any());
        verify(bindingMapper, never()).insert(any(SysUserOrg.class));
    }

    @Test
    @DisplayName("空授权但指定了默认 ⇒ 拒绝（无组织可默认）")
    void assignEmptyWithDefaultRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.assignUserOrgs(7L, List.of(), 10L));
        assertTrue(ex.getMessage().contains("不能指定默认组织"), "实际文案：" + ex.getMessage());
        verify(bindingMapper, never()).delete(any());
    }

    @Test
    @DisplayName("用户ID为空 ⇒ 拒绝")
    void assignRequiresUserId() {
        assertThrows(BusinessException.class, () -> service.assignUserOrgs(null, List.of(10L), null));
        verify(bindingMapper, never()).delete(any());
    }

    @Test
    @DisplayName("读取授权：默认组织被标出，组织名由组织档案解析")
    void getUserOrgsResolvesNamesAndDefault() {
        when(bindingMapper.selectList(any())).thenReturn(List.of(binding(10L, 1), binding(20L, 0)));
        when(sysOrgService.getById(10L)).thenReturn(org(10L, "总部公司"));
        when(sysOrgService.getById(20L)).thenReturn(null);

        UserOrgAuthVO vo = service.getUserOrgs(7L);

        assertEquals(7L, vo.getUserId());
        assertEquals(List.of(10L, 20L), vo.getOrgIds());
        assertEquals(10L, vo.getDefaultOrgId());
        assertEquals("总部公司", vo.getItems().get(0).getOrgName());
        assertTrue(vo.getItems().get(0).getIsDefault());
        assertNull(vo.getItems().get(1).getOrgName(), "组织档案缺失时不伪造名称");
        assertFalse(vo.getItems().get(1).getIsDefault());
    }

    @Test
    @DisplayName("读取授权：用户ID为空 ⇒ 拒绝")
    void getUserOrgsRequiresUserId() {
        assertThrows(BusinessException.class, () -> service.getUserOrgs(null));
    }

    // ────────────────────────── 辅助 ──────────────────────────

    private SysOrg org(Long id, String name) {
        SysOrg o = new SysOrg();
        o.setId(id);
        o.setName(name);
        o.setCode("C" + id);
        o.setOrgType("COMPANY");
        return o;
    }

    private SysUserOrg binding(Long orgId, int isDefault) {
        SysUserOrg b = new SysUserOrg();
        b.setUserId(7L);
        b.setOrgId(orgId);
        b.setIsDefault(isDefault);
        return b;
    }
}
