package cn.aiedge.erp.sale.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.aiedge.erp.sale.dto.SaleOrderDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.when;

/**
 * 审计 C1 关键路径：客户**信用额度超额必须拒单**。
 *
 * <p>为什么必须有它：信用额度是"赊销敞口"的唯一闸门。这道门写松（用错比较方向、忘了减已欠款、
 * 判据用错字段）**都不会报错**，只会静默放过超额订单，风险在应收侧才暴露。这里钉死两件事：</p>
 * <ol>
 *   <li>可用额度 = 额度 − 已欠款，本单金额超过它必须抛 {@code BusinessException}；</li>
 *   <li>本单金额恰好等于可用额度时**不能误拒**（边界只能是 &gt;，不能是 &gt;=）。</li>
 * </ol>
 *
 * <p>纯 Mockito 单测，不起 Spring、不连库。</p>
 */
@ExtendWith(MockitoExtension.class)
class SaleOrderServiceImplCreditLimitTest {

    @Mock
    private PartyMapper partyMapper;

    @InjectMocks
    private SaleOrderServiceImpl saleOrderService;

    private Party party(String creditLimit, String currentDebt) {
        Party party = new Party();
        party.setId(9L);
        party.setPartyCode("C009");
        party.setPartyName("测试客户");
        party.setCreditLimit(new BigDecimal(creditLimit));
        party.setCurrentDebt(new BigDecimal(currentDebt));
        return party;
    }

    private SaleOrderDTO order(String billAmount) {
        SaleOrderDTO dto = new SaleOrderDTO();
        dto.setOrderNo("SO-CREDIT-TEST");
        dto.setCustomerId(9L);
        dto.setBillAmount(new BigDecimal(billAmount));
        // 空明细 ⇒ calculateAmount 直接返回，不会覆盖 billAmount，把校验焦点收敛到信用这道门
        dto.setItems(List.of());
        return dto;
    }

    @Test
    @DisplayName("本单金额 900 > 可用额度 800（额度 1000 − 已欠款 200）：必须拒单并给出准确口径")
    void shouldRejectOrderExceedingAvailableCredit() {
        when(partyMapper.selectById(9L)).thenReturn(party("1000.00", "200.00"));

        assertThatThrownBy(() -> saleOrderService.createOrder(order("900.00")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("信用额度不足")
                .hasMessageContaining("可用 800.00")
                .hasMessageContaining("本单金额 900.00");
    }

    @Test
    @DisplayName("已欠款吃掉额度：额度 1000/已欠 950 时，本单 100 也要拒（不能只看额度不看欠款）")
    void shouldSubtractExistingDebtBeforeComparing() {
        when(partyMapper.selectById(9L)).thenReturn(party("1000.00", "950.00"));

        assertThatThrownBy(() -> saleOrderService.createOrder(order("100.00")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("可用 50.00");
    }

    @Test
    @DisplayName("本单金额恰好等于可用额度：不得误拒（边界只能是 >）")
    void shouldNotRejectOrderExactlyAtAvailableCredit() {
        when(partyMapper.selectById(9L)).thenReturn(party("1000.00", "200.00"));

        // 边界放行后会继续走落库链路（本用例未注入 baseMapper，之后必然失败）；
        // 关键判据是"失败原因绝不是信用额度不足" —— 若比较写成 >=，这里就会变成信用拒单。
        Throwable thrown = catchThrowable(() -> saleOrderService.createOrder(order("800.00")));

        assertThat(thrown == null ? "" : String.valueOf(thrown.getMessage()))
                .doesNotContain("信用额度不足");
    }
}
