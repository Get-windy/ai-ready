package cn.aiedge.erp.payment.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.payment.entity.Offset;
import cn.aiedge.erp.payment.entity.OffsetItem;
import cn.aiedge.erp.payment.mapper.OffsetItemMapper;
import cn.aiedge.erp.payment.mapper.OffsetMapper;
import cn.aiedge.erp.payment.service.CapitalFlowService;
import cn.aiedge.erp.payment.service.integration.PaymentAccountingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 往来对冲（A4）核心路径单测：明细校验等式 + 按明细逐条核销 + 历史无明细兼容 + 核销失败回滚。
 *
 * <p>为什么必须有它：修复前 {@code createOffset} 的前端载荷根本没有 items（必空），
 * {@code completeOffset} 又把核销末参显式传 null ⇒ 对冲单永远建不出来、也永远不核销。
 * 这里用纯 Mockito（不起 Spring、不连库）把「明细金额必须等于表头」「方向/单据类型/单据ID 必须成套」
 * 「一张对冲单只建两张凭证但按明细核销多条」「无明细不核销也不报错」「核销失败必须抛出以回滚整单」
 * 五条钉死，避免实现回退后测试仍绿。</p>
 */
@ExtendWith(MockitoExtension.class)
class OffsetServiceImplTest {

    @Mock
    private OffsetMapper offsetMapper;
    @Mock
    private OffsetItemMapper offsetItemMapper;
    @Mock
    private CapitalFlowService capitalFlowService;
    @Mock
    private PaymentAccountingService paymentAccountingService;

    private OffsetServiceImpl offsetService;

    @BeforeEach
    void setUp() {
        // 构造器注入三个协作者；baseMapper 是 ServiceImpl 的继承字段，构造器覆盖不到，显式注入被测 mock。
        offsetService = new OffsetServiceImpl(offsetItemMapper, capitalFlowService, paymentAccountingService);
        ReflectionTestUtils.setField(offsetService, "baseMapper", offsetMapper);
    }

    private Offset draftOffset(Long id) {
        Offset offset = new Offset();
        offset.setId(id);
        offset.setOffsetNo("OF202601010001");
        offset.setPartyType("customer");
        offset.setPartyId(100L);
        offset.setPartyName("测试单位");
        offset.setReceivableAmount(new BigDecimal("100.00"));
        offset.setPayableAmount(new BigDecimal("60.00"));
        offset.setOffsetAmount(new BigDecimal("60.00"));
        offset.setStatus("draft");
        return offset;
    }

    private OffsetItem item(String direction, String refType, Long refId, String amount) {
        OffsetItem item = new OffsetItem();
        item.setDirection(direction);
        item.setRefType(refType);
        item.setRefId(refId);
        item.setAmount(new BigDecimal(amount));
        return item;
    }

    // ── ① 明细与表头金额不等 ────────────────────────────────────────────────

    @Test
    @DisplayName("明细应收合计 90 != 表头应收 100：拒绝创建，且不落任何库")
    void shouldRejectWhenItemSumMismatchesHeader() {
        Offset offset = draftOffset(null);
        List<OffsetItem> items = List.of(
                item("receivable", "receivable", 11L, "90.00"),
                item("payable", "payable", 21L, "60.00"));

        assertThatThrownBy(() -> offsetService.createOffset(offset, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不一致");

        // 非自证：校验必须先于落库；若实现改成「先 save 再校验」，这条会红。
        verify(offsetMapper, never()).insert(any(Offset.class));
        verify(offsetItemMapper, never()).insert(any(OffsetItem.class));
    }

    @Test
    @DisplayName("明细应付合计 50 != 表头应付 60：拒绝创建，且不落任何库")
    void shouldRejectWhenPayableSumMismatchesHeader() {
        Offset offset = draftOffset(null);
        List<OffsetItem> items = List.of(
                item("receivable", "receivable", 11L, "100.00"),
                item("payable", "payable", 21L, "50.00"));

        assertThatThrownBy(() -> offsetService.createOffset(offset, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不一致");

        verify(offsetMapper, never()).insert(any(Offset.class));
    }

    @Test
    @DisplayName("对冲金额 != min(应收,应付)：拒绝创建")
    void shouldRejectWhenOffsetAmountIsNotMin() {
        Offset offset = draftOffset(null);
        offset.setOffsetAmount(new BigDecimal("100.00")); // 应为 60
        List<OffsetItem> items = List.of(
                item("receivable", "receivable", 11L, "100.00"),
                item("payable", "payable", 21L, "60.00"));

        assertThatThrownBy(() -> offsetService.createOffset(offset, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("较小值");
    }

    @Test
    @DisplayName("明细与表头完全一致：允许创建并逐条落库")
    void shouldCreateWhenHeaderMatchesItems() {
        Offset offset = draftOffset(null);
        List<OffsetItem> items = List.of(
                item("receivable", "receivable", 11L, "100.00"),
                item("payable", "payable", 21L, "60.00"));

        Offset created = offsetService.createOffset(offset, items);

        assertThat(created.getStatus()).isEqualTo("draft");
        assertThat(created.getOffsetAmount()).isEqualByComparingTo("60.00");
        assertThat(created.getBalanceAmount()).isEqualByComparingTo("40.00");
        verify(offsetItemMapper, times(2)).insert(any(OffsetItem.class));
    }

    // ── ② 明细方向 / refType / refId 不成套 ───────────────────────────────

    @Test
    @DisplayName("方向非法：拒绝创建")
    void shouldRejectInvalidDirection() {
        Offset offset = draftOffset(null);
        List<OffsetItem> items = List.of(
                item("unknown", "receivable", 11L, "100.00"),
                item("payable", "payable", 21L, "60.00"));

        assertThatThrownBy(() -> offsetService.createOffset(offset, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("对冲方向无效");
        verify(offsetMapper, never()).insert(any(Offset.class));
    }

    @Test
    @DisplayName("单据类型非法：拒绝创建")
    void shouldRejectInvalidRefType() {
        Offset offset = draftOffset(null);
        List<OffsetItem> items = List.of(
                item("receivable", "invoice", 11L, "100.00"),
                item("payable", "payable", 21L, "60.00"));

        assertThatThrownBy(() -> offsetService.createOffset(offset, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("关联单据类型无效");
    }

    @Test
    @DisplayName("方向与单据类型不一致（应收方向却挂付款单）：拒绝创建")
    void shouldRejectDirectionRefTypeMismatch() {
        Offset offset = draftOffset(null);
        List<OffsetItem> items = List.of(
                item("receivable", "payment", 11L, "100.00"),
                item("payable", "payable", 21L, "60.00"));

        assertThatThrownBy(() -> offsetService.createOffset(offset, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不一致");
    }

    @Test
    @DisplayName("单据ID 缺失：拒绝创建（没有 refId 无法定位核销目标）")
    void shouldRejectMissingRefId() {
        Offset offset = draftOffset(null);
        List<OffsetItem> items = List.of(
                item("receivable", "receivable", null, "100.00"),
                item("payable", "payable", 21L, "60.00"));

        assertThatThrownBy(() -> offsetService.createOffset(offset, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("关联单据ID不能为空");
    }

    @Test
    @DisplayName("明细金额非正：拒绝创建")
    void shouldRejectNonPositiveItemAmount() {
        Offset offset = draftOffset(null);
        List<OffsetItem> items = List.of(
                item("receivable", "receivable", 11L, "0"),
                item("payable", "payable", 21L, "60.00"));

        assertThatThrownBy(() -> offsetService.createOffset(offset, items))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("金额必须大于0");
    }

    // ── ③ 完成对冲：一张单两张凭证，按明细逐条核销 ─────────────────────────

    @Test
    @DisplayName("完成对冲：按明细逐条核销各自的应收/应付金额，且不按明细重复建凭证")
    void shouldWriteOffEachItemOnComplete() {
        Offset offset = draftOffset(7L);
        when(offsetMapper.selectById(7L)).thenReturn(offset);
        when(offsetItemMapper.selectByOffsetId(7L)).thenReturn(List.of(
                item("receivable", "receivable", 11L, "30.00"),
                item("receivable", "receivable", 12L, "20.00"),
                item("payable", "payable", 21L, "50.00"),
                // 引用收款单的明细不直接核销应收（核销在收款单自身流程完成），不得多核。
                item("receivable", "receipt", 31L, "50.00")));

        offsetService.completeOffset(7L);

        ArgumentCaptor<Long> receivableIds = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<BigDecimal> receivableAmounts = ArgumentCaptor.forClass(BigDecimal.class);
        verify(paymentAccountingService, times(2)).writeOffReceivable(receivableIds.capture(), receivableAmounts.capture());
        assertThat(receivableIds.getAllValues()).containsExactly(11L, 12L);
        // BigDecimal 用标度无关比较，避免 "30.0" vs "30.00" 的 equals 陷阱
        assertThat(receivableAmounts.getAllValues().stream().map(BigDecimal::toPlainString).toList())
                .containsExactly("30.00", "20.00");

        ArgumentCaptor<Long> payableIds = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<BigDecimal> payableAmounts = ArgumentCaptor.forClass(BigDecimal.class);
        verify(paymentAccountingService).writeOffPayable(payableIds.capture(), payableAmounts.capture());
        assertThat(payableIds.getValue()).isEqualTo(21L);
        assertThat(payableAmounts.getValue()).isEqualByComparingTo("50.00");

        // 非自证：凭证必须仍是一张对冲单两张（应收/应付各一张），绝不能按明细条数爆炸。
        verify(paymentAccountingService, times(1)).createReceiptVoucher(
                any(), anyString(), anyString(), anyString(), any(BigDecimal.class));
        verify(paymentAccountingService, times(1)).createPaymentVoucher(
                any(), anyString(), anyString(), anyString(), any(BigDecimal.class));
        verify(paymentAccountingService, never()).postReceiptVoucher(any(), any(), any(), any(), any(), any());
        verify(paymentAccountingService, never()).postPaymentVoucher(any(), any(), any(), any(), any(), any());
    }

    // ── ④ 无明细：不核销、不报错（兼容历史草稿/API 单据）──────────────────

    @Test
    @DisplayName("历史无明细对冲单：只记账不核销，也不抛错阻断")
    void shouldSkipWriteOffWhenNoItems() {
        Offset offset = draftOffset(8L);
        when(offsetMapper.selectById(8L)).thenReturn(offset);
        when(offsetItemMapper.selectByOffsetId(8L)).thenReturn(Collections.emptyList());

        assertThatCode(() -> offsetService.completeOffset(8L)).doesNotThrowAnyException();

        verify(paymentAccountingService, times(1)).createReceiptVoucher(
                any(), anyString(), anyString(), anyString(), any(BigDecimal.class));
        verify(paymentAccountingService, times(1)).createPaymentVoucher(
                any(), anyString(), anyString(), anyString(), any(BigDecimal.class));
        verify(paymentAccountingService, never()).writeOffReceivable(any(), any());
        verify(paymentAccountingService, never()).writeOffPayable(any(), any());
    }

    // ── ⑤ 核销失败：异常必须抛出（交由 @Transactional 回滚整单）────────────

    @Test
    @DisplayName("明细核销失败：抛出业务异常，绝不被吞掉（否则整单不会回滚）")
    void shouldPropagateWhenWriteOffFails() {
        Offset offset = draftOffset(9L);
        when(offsetMapper.selectById(9L)).thenReturn(offset);
        when(offsetItemMapper.selectByOffsetId(9L)).thenReturn(List.of(
                item("receivable", "receivable", 11L, "30.00")));
        doThrow(new IllegalStateException("核销金额不能超过剩余金额"))
                .when(paymentAccountingService).writeOffReceivable(anyLong(), any(BigDecimal.class));

        assertThatThrownBy(() -> offsetService.completeOffset(9L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("核销失败");
    }
}
