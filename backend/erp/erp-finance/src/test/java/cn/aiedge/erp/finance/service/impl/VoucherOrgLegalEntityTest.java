package cn.aiedge.erp.finance.service.impl;

import cn.aiedge.base.org.LegalEntityProvider;
import cn.aiedge.erp.finance.dto.VoucherDTO;
import cn.aiedge.erp.finance.dto.VoucherItemDTO;
import cn.aiedge.erp.finance.mapper.AccountSubjectMapper;
import cn.aiedge.erp.finance.mapper.AccountingPeriodMapper;
import cn.aiedge.erp.finance.mapper.VoucherItemMapper;
import cn.aiedge.erp.finance.mapper.VoucherMapper;
import cn.aiedge.erp.finance.model.entity.Voucher;
import cn.aiedge.erp.finance.service.LedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 凭证落「发生组织 + 冗余法人」的写路径口径（B7-3）。
 *
 * <p>纯 Mockito：捕获 {@code voucherMapper.insert} 落库的 {@link Voucher} 实体，断言两列取值，
 * 而不是断言"我 stub 了什么"。</p>
 *
 * <ol>
 *   <li>有发生组织 ⇒ {@code org_id} = 该组织、{@code legal_entity_id} = 其法人（取自 provider）；</li>
 *   <li>无发生组织 ⇒ 两列留 NULL，且**不**触碰法人解析（不瞎造、不报错）；</li>
 *   <li>有组织但解析不到法人 ⇒ 只落 {@code org_id}，{@code legal_entity_id} 留 NULL；</li>
 *   <li>法人解析实现缺失 ⇒ 不阻断记账，两列按可得值落。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VoucherOrgLegalEntityTest {

    private static final long ORG = 500L;
    private static final long LEGAL = 9000L;

    @Mock
    private VoucherMapper voucherMapper;
    @Mock
    private VoucherItemMapper voucherItemMapper;
    @Mock
    private AccountingPeriodMapper accountingPeriodMapper;
    @Mock
    private AccountSubjectMapper accountSubjectMapper;
    @Mock
    private LedgerService ledgerService;
    @Mock
    private ObjectProvider<LegalEntityProvider> legalEntityProviderHolder;
    @Mock
    private LegalEntityProvider legalEntityProvider;

    private VoucherServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new VoucherServiceImpl(voucherMapper, voucherItemMapper, accountingPeriodMapper,
                accountSubjectMapper, ledgerService, legalEntityProviderHolder);
        when(accountingPeriodMapper.findByPeriodCode(anyLong(), anyString())).thenReturn(Optional.empty());
        when(voucherMapper.insert(any(Voucher.class))).thenAnswer(inv -> {
            inv.getArgument(0, Voucher.class).setId(1L);
            return 1;
        });
        when(legalEntityProviderHolder.getIfAvailable()).thenReturn(legalEntityProvider);
    }

    private static VoucherDTO dtoWithOrg(Long orgId) {
        VoucherDTO dto = new VoucherDTO();
        dto.setVoucherNo("KJPZ-TEST-001");
        dto.setOrgId(orgId);
        VoucherItemDTO item = new VoucherItemDTO();
        item.setSubjectId(1L);
        item.setSubjectCode("1001");
        item.setDebitAmount(new BigDecimal("100.00"));
        item.setCreditAmount(new BigDecimal("100.00"));
        dto.setItems(List.of(item));
        return dto;
    }

    private Voucher captureInserted() {
        ArgumentCaptor<Voucher> captor = ArgumentCaptor.forClass(Voucher.class);
        verify(voucherMapper).insert(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("有发生组织 ⇒ org_id=发生组织，legal_entity_id=其法人（取自解析器）")
    void stampsOrgAndRedundantLegalEntity() {
        when(legalEntityProvider.resolveLegalEntityId(ORG)).thenReturn(LEGAL);

        service.create(dtoWithOrg(ORG));

        Voucher saved = captureInserted();
        assertEquals(ORG, saved.getOrgId(), "org_id 必须取自发生组织");
        assertEquals(LEGAL, saved.getLegalEntityId(), "legal_entity_id 必须是发生组织的法人");
        verify(legalEntityProvider).resolveLegalEntityId(ORG);
    }

    @Test
    @DisplayName("无发生组织 ⇒ 两列留 NULL，不报错、不触碰法人解析")
    void leavesBothNullWhenNoOrg() {
        service.create(dtoWithOrg(null));

        Voucher saved = captureInserted();
        assertNull(saved.getOrgId(), "无发生组织时 org_id 应为 NULL");
        assertNull(saved.getLegalEntityId(), "无发生组织时 legal_entity_id 应为 NULL");
        verify(legalEntityProviderHolder, never()).getIfAvailable();
    }

    @Test
    @DisplayName("有组织但解析不到法人 ⇒ 只落 org_id，法人留 NULL")
    void keepsOrgWhenLegalUnresolved() {
        when(legalEntityProvider.resolveLegalEntityId(ORG)).thenReturn(null);

        service.create(dtoWithOrg(ORG));

        Voucher saved = captureInserted();
        assertEquals(ORG, saved.getOrgId());
        assertNull(saved.getLegalEntityId(), "解析不到法人时不得瞎造");
    }

    @Test
    @DisplayName("法人解析实现缺失 ⇒ 不阻断记账，org_id 照落、法人留 NULL")
    void toleratesMissingProvider() {
        when(legalEntityProviderHolder.getIfAvailable()).thenReturn(null);

        service.create(dtoWithOrg(ORG));

        Voucher saved = captureInserted();
        assertEquals(ORG, saved.getOrgId());
        assertNull(saved.getLegalEntityId());
    }
}
