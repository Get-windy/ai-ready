package cn.aiedge.erp.party.service.impl;

import cn.aiedge.base.org.OrgBriefProvider;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link InternalPartyServiceImpl} 纯 Mockito 单测（B7-3 法人间内部交易）。
 *
 * <p>钉死：① ensure 幂等（已存在不新建）；② 新建的身份口径（roles 双身份 + isInternal=1 +
 * 编码前缀）；③ 组织信息取不到时**显式失败**（是写路径，不许造名字不明的往来单位）；
 * ④ 并发撞唯一索引时回读，**不把并发当失败**。</p>
 */
@ExtendWith(MockitoExtension.class)
class InternalPartyServiceImplTest {

    @Mock
    private PartyMapper partyMapper;
    @Mock
    private OrgBriefProvider orgBriefProvider;
    @Mock
    private ObjectProvider<OrgBriefProvider> orgBriefProviderHolder;

    private InternalPartyServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new InternalPartyServiceImpl(partyMapper, orgBriefProviderHolder);
    }

    @Test
    @DisplayName("已存在内部单位 ⇒ 直接返回，不新建")
    void ensureIsIdempotent() {
        Party existing = internalParty(10L);
        when(partyMapper.selectOne(any())).thenReturn(existing);

        Party result = service.ensureInternalParty(10L);

        assertSame(existing, result);
        verify(partyMapper, never()).insert(any(Party.class));
    }

    @Test
    @DisplayName("首次 ensure ⇒ 按组织信息生成：编码 INT-<orgCode>、roles 双身份、isInternal=1")
    void ensureCreatesInternalParty() {
        when(orgBriefProviderHolder.getIfAvailable()).thenReturn(orgBriefProvider);
        when(partyMapper.selectOne(any())).thenReturn(null);
        when(orgBriefProvider.findById(10L))
                .thenReturn(new OrgBriefProvider.OrgBrief(10L, 1L, "A", "甲公司", "COMPANY", 10L));
        when(partyMapper.insert(any(Party.class))).thenReturn(1);

        service.ensureInternalParty(10L);

        ArgumentCaptor<Party> captor = ArgumentCaptor.forClass(Party.class);
        verify(partyMapper).insert(captor.capture());
        Party saved = captor.getValue();
        assertEquals("INT-A", saved.getPartyCode(), "编码前缀便于与手工档案区分");
        assertEquals("甲公司（内部往来）", saved.getPartyName());
        assertEquals("CUSTOMER,SUPPLIER", saved.getRoles(), "内部单位同时是客户与供应商");
        assertEquals(1, saved.getIsInternal());
        assertEquals(10L, saved.getInternalOrgId());
    }

    @Test
    @DisplayName("取不到组织信息 ⇒ 显式失败，绝不造一条名字不明的往来单位")
    void ensureFailsWhenOrgMissing() {
        when(orgBriefProviderHolder.getIfAvailable()).thenReturn(orgBriefProvider);
        when(partyMapper.selectOne(any())).thenReturn(null);
        when(orgBriefProvider.findById(10L)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.ensureInternalParty(10L));
        assertTrue(ex.getMessage().contains("法人组织不存在"), "实际文案：" + ex.getMessage());
        verify(partyMapper, never()).insert(any(Party.class));
    }

    @Test
    @DisplayName("并发撞唯一索引 ⇒ 回读已存在的那条，不把并发当失败")
    void ensureRecoversFromConcurrentInsert() {
        Party concurrent = internalParty(10L);
        when(orgBriefProviderHolder.getIfAvailable()).thenReturn(orgBriefProvider);
        when(partyMapper.selectOne(any()))
                .thenReturn(null)        // 首次查：没有
                .thenReturn(concurrent); // 撞键后回读：有
        when(orgBriefProvider.findById(10L))
                .thenReturn(new OrgBriefProvider.OrgBrief(10L, 1L, "A", "甲公司", "COMPANY", 10L));
        when(partyMapper.insert(any(Party.class))).thenThrow(new DuplicateKeyException("dup"));

        Party result = service.ensureInternalParty(10L);

        assertSame(concurrent, result);
    }

    @Test
    @DisplayName("法人组织ID为空 ⇒ 拒绝，且不查库")
    void ensureRequiresOrgId() {
        assertThrows(BusinessException.class, () -> service.ensureInternalParty(null));
        verify(partyMapper, never()).selectOne(any());
    }

    @Test
    @DisplayName("只读取时组织ID为空 ⇒ 返回 null（不抛异常）")
    void getWithNullOrgReturnsNull() {
        assertNull(service.getInternalParty(null));
        verify(partyMapper, never()).selectOne(any());
    }

    private Party internalParty(Long orgId) {
        Party p = new Party();
        p.setId(99L);
        p.setIsInternal(1);
        p.setInternalOrgId(orgId);
        return p;
    }
}
