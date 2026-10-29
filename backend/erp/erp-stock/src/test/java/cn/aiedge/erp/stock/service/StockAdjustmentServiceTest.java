package cn.aiedge.erp.stock.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.erp.stock.dto.StockAdjustmentPostResult;
import cn.aiedge.erp.stock.entity.StockAdjustment;
import cn.aiedge.erp.stock.entity.StockAdjustmentItem;
import cn.aiedge.erp.stock.mapper.StockAdjustmentItemMapper;
import cn.aiedge.erp.stock.mapper.StockAdjustmentMapper;
import cn.aiedge.erp.stock.service.impl.StockAdjustmentServiceImpl;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 库存调整单（第三种库存语义）单测 —— 覆盖裁决书的验收判据。
 *
 * <p>两条本仓既有的坑：
 * ① Mockito 造的是 {@code ServiceImpl} 子类，MP 的 getById/updateById 走父类
 * {@code baseMapper} ⇒ 必须反射把 baseMapper 塞进去；
 * ② wrapper 里的 lambda 会**立即**解析列名 ⇒ 用 {@code TableInfoHelper.initTableInfo} 预热缓存。
 * 另外 MP 3.5.10 给 {@code insert/updateById} 加了 {@code Collection} 重载，
 * 裸 {@code any()} 会"引用不明确"，故一律用强类型匹配器 / ArgumentCaptor。</p>
 */
@ExtendWith(MockitoExtension.class)
class StockAdjustmentServiceTest {

    @Mock
    private StockAdjustmentMapper adjustmentMapper;
    @Mock
    private StockAdjustmentItemMapper itemMapper;
    @Mock
    private StockService stockService;
    @Mock
    private BizNumberGeneratorService bizNumberGeneratorService;
    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private StockAdjustmentServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), StockAdjustment.class);
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), StockAdjustmentItem.class);

        java.lang.reflect.Field baseMapperField = null;
        Class<?> clazz = service.getClass();
        while (clazz != null && baseMapperField == null) {
            try {
                baseMapperField = clazz.getDeclaredField("baseMapper");
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            }
        }
        assertNotNull(baseMapperField, "找不到 ServiceImpl.baseMapper，测试装配失效");
        baseMapperField.setAccessible(true);
        baseMapperField.set(service, adjustmentMapper);
    }

    private StockAdjustmentItem item(long productId, String qtyAfter, boolean applied) {
        return new StockAdjustmentItem()
                .setId(productId * 10)
                .setTenantId(1L)
                .setAdjustmentId(9L)
                .setSourceBatch("sync-1")
                .setWarehouseId(7L)
                .setProductId(productId)
                .setQtyAfter(new BigDecimal(qtyAfter))
                .setQtyBefore(BigDecimal.ZERO)
                .setDiffQty(BigDecimal.ZERO)
                .setApplied(applied);
    }

    private StockAdjustment doc(String status) {
        return new StockAdjustment()
                .setId(9L).setTenantId(1L).setAdjustNo("KCTZ-1")
                .setWarehouseId(7L).setStatus(status)
                .setSource(StockAdjustment.SOURCE_QL361_SYNC)
                .setSourceBatch("sync-1")
                .setIdempotencyKey("QL361_SYNC|sync-1|7");
    }

    // ── 验收 (c)：过账数 = 库内 applied=true 明细数 ────────────────────────
    @Test
    @DisplayName("过账：2 条明细都成功 ⇒ applied=2，状态 DRAFT→POSTING→POSTED 且汇总正确")
    void post_appliesAllItems_andCountMatches() {
        when(adjustmentMapper.selectById(9L)).thenReturn(doc(StockAdjustment.STATUS_DRAFT));
        when(itemMapper.selectList(any(Wrapper.class))).thenReturn(Arrays.asList(
                item(101L, "12.00", false), item(102L, "3.00", false)));
        when(stockService.adjustToAbsolute(eq(101L), eq(7L), any(BigDecimal.class), any())).thenReturn(
                new StockService.StockAdjustResult(1001L, new BigDecimal("5.00"), new BigDecimal("12.00"),
                        new BigDecimal("7.00"), false));
        when(stockService.adjustToAbsolute(eq(102L), eq(7L), any(BigDecimal.class), any())).thenReturn(
                new StockService.StockAdjustResult(1002L, new BigDecimal("3.00"), new BigDecimal("3.00"),
                        BigDecimal.ZERO, false));
        when(itemMapper.updateById(any(StockAdjustmentItem.class))).thenReturn(1);
        when(itemMapper.selectCount(any(Wrapper.class))).thenReturn(2L);
        when(adjustmentMapper.updateById(any(StockAdjustment.class))).thenReturn(1);

        StockAdjustmentPostResult r = service.post(9L);

        assertEquals(2, r.getTotal());
        assertEquals(2, r.getApplied(), "两条明细都成功 ⇒ applied 必须是 2");
        assertEquals(0, r.getFailed());
        verify(stockService, times(2)).adjustToAbsolute(anyLong(), eq(7L), any(BigDecimal.class), any());

        ArgumentCaptor<StockAdjustment> cap = ArgumentCaptor.forClass(StockAdjustment.class);
        verify(adjustmentMapper, times(2)).updateById(cap.capture());
        assertEquals(StockAdjustment.STATUS_POSTING, cap.getAllValues().get(0).getStatus(),
                "先置 POSTING 作为并发闸门");
        StockAdjustment finalDoc = cap.getAllValues().get(1);
        assertEquals(StockAdjustment.STATUS_POSTED, finalDoc.getStatus());
        assertEquals(0, new BigDecimal("7.00").compareTo(finalDoc.getDiffQuantity()));
    }

    // ── 验收 (c')：POSTED 是终态，不可重入 ───────────────────────────────
    @Test
    @DisplayName("POSTED 终态：重复提交直接跳过，不再动库存、不再改状态")
    void post_postedIsTerminal() {
        when(adjustmentMapper.selectById(9L)).thenReturn(doc(StockAdjustment.STATUS_POSTED));
        when(itemMapper.selectList(any(Wrapper.class))).thenReturn(Arrays.asList(
                item(101L, "12.00", true), item(102L, "3.00", true)));

        StockAdjustmentPostResult r = service.post(9L);

        assertEquals(2, r.getSkipped());
        assertEquals(0, r.getApplied());
        verify(stockService, never()).adjustToAbsolute(anyLong(), anyLong(), any(BigDecimal.class), any());
        verify(adjustmentMapper, never()).updateById(any(StockAdjustment.class));
    }

    // ── 单条失败隔离：不整单回滚，单据置 FAILED 待重试 ───────────────────
    @Test
    @DisplayName("单条失败：该条记 fail_reason，另一条照常过账，单据置 FAILED 待重试")
    void post_singleBadItem_marksFailedNotPosted() {
        when(adjustmentMapper.selectById(9L)).thenReturn(doc(StockAdjustment.STATUS_DRAFT));
        when(itemMapper.selectList(any(Wrapper.class))).thenReturn(Arrays.asList(
                item(101L, "0.00", false), item(102L, "3.00", false)));
        when(stockService.adjustToAbsolute(eq(101L), eq(7L), any(BigDecimal.class), any()))
                .thenThrow(BusinessException.badRequest("并发冲突或该库存行已不存在，请重试"));
        when(stockService.adjustToAbsolute(eq(102L), eq(7L), any(BigDecimal.class), any())).thenReturn(
                new StockService.StockAdjustResult(1002L, BigDecimal.ZERO, new BigDecimal("3.00"),
                        new BigDecimal("3.00"), true));
        when(itemMapper.updateById(any(StockAdjustmentItem.class))).thenReturn(1);
        when(itemMapper.selectCount(any(Wrapper.class))).thenReturn(1L);
        when(adjustmentMapper.updateById(any(StockAdjustment.class))).thenReturn(1);

        StockAdjustmentPostResult r = service.post(9L);

        assertEquals(1, r.getApplied());
        assertEquals(1, r.getFailed());

        ArgumentCaptor<StockAdjustment> cap = ArgumentCaptor.forClass(StockAdjustment.class);
        verify(adjustmentMapper, times(2)).updateById(cap.capture());
        assertEquals(StockAdjustment.STATUS_FAILED, cap.getAllValues().get(1).getStatus(),
                "有失败明细 ⇒ 置 FAILED（可被下轮重试），而不是 POSTED");
    }

    // ── 无单号草稿（同步引擎直插）过账时补号 ─────────────────────────────
    @Test
    @DisplayName("补号：同步引擎直插的草稿没有 adjust_no，过账时用 KCTZ 号段补上")
    void post_assignsAdjustNoWhenBlank() {
        StockAdjustment blank = doc(StockAdjustment.STATUS_DRAFT).setAdjustNo(null);
        when(adjustmentMapper.selectById(9L)).thenReturn(blank);
        when(itemMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        when(itemMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        when(bizNumberGeneratorService.nextNumber(anyString(), anyLong(), anyString()))
                .thenReturn("KCTZ-20261002-0009");
        when(adjustmentMapper.updateById(any(StockAdjustment.class))).thenReturn(1);

        service.post(9L);

        ArgumentCaptor<StockAdjustment> cap = ArgumentCaptor.forClass(StockAdjustment.class);
        verify(adjustmentMapper, atLeastOnce()).updateById(cap.capture());
        assertTrue(cap.getAllValues().stream()
                        .anyMatch(d -> "KCTZ-20261002-0009".equals(d.getAdjustNo())),
                "过账时补号必须落库");
    }
}
