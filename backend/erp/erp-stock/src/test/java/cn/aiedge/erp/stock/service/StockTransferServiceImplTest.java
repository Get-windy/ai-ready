package cn.aiedge.erp.stock.service;

import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.stock.dto.StockTransferCreateDTO;
import cn.aiedge.erp.stock.dto.StockTransferItemDTO;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockTransfer;
import cn.aiedge.erp.stock.entity.StockTransferItem;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.mapper.StockTransferItemMapper;
import cn.aiedge.erp.stock.mapper.StockTransferMapper;
import cn.aiedge.erp.stock.service.impl.StockTransferServiceImpl;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("调拨单服务测试")
class StockTransferServiceImplTest {

    @Mock
    private StockTransferMapper transferMapper;

    @Mock
    private StockTransferItemMapper transferItemMapper;

    /** execute() 只读库存行取调出仓移动加权单价；写一律走事件，故这里只 mock 读。 */
    @Mock
    private StockMapper stockMapper;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    /** 商品特性校验：本测试关注调拨逻辑，校验器以 mock 放行。 */
    @Mock
    private cn.aiedge.erp.batchsn.service.ProductFeatureValidator productFeatureValidator;

    /** fillTaste() 联表补口味；单测返回空即可。 */
    @Mock
    private ProductMapper productMapper;

    @InjectMocks
    private StockTransferServiceImpl transferService;

    private StockTransfer testTransfer;
    private List<StockTransferItem> testItems;

    @BeforeEach
    void setUp() {
        testTransfer = new StockTransfer();
        testTransfer.setId(1L);
        testTransfer.setTransferNo("TR20260610TEST01");
        testTransfer.setFromWarehouseId(10L);
        testTransfer.setToWarehouseId(20L);
        testTransfer.setStatus(0);
        testTransfer.setTotalQuantity(new BigDecimal("100"));
        testTransfer.setTotalAmount(new BigDecimal("5000"));
        testTransfer.setApplicantId(100L);
        testTransfer.setCreateTime(LocalDateTime.now());

        testItems = new ArrayList<>();
        StockTransferItem item = new StockTransferItem();
        item.setId(1L);
        item.setTransferId(1L);
        item.setProductId(1001L);
        item.setProductCode("P001");
        item.setProductName("调拨产品");
        item.setQuantity(new BigDecimal("100"));
        item.setUnitCost(new BigDecimal("50"));
        item.setLineAmount(new BigDecimal("5000"));
        testItems.add(item);

        // MP ServiceImpl 的 save/updateById/getById/page/getOne 走基类 CrudRepository.baseMapper，
        // @InjectMocks 只填本类字段，故手工注入，避免 "baseMapper can not be null"。
        ReflectionTestUtils.setField(transferService, "baseMapper", transferMapper);
        lenient().when(productFeatureValidator.prefetch(any())).thenReturn(java.util.Collections.emptyMap());
        lenient().when(productMapper.selectByIds(any())).thenReturn(java.util.Collections.emptyList());
    }

    @Test
    @DisplayName("分页查询")
    void testPageList() {
        Page<StockTransfer> expectedPage = new Page<>(1, 10);
        expectedPage.setRecords(List.of(testTransfer));
        when(transferMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenReturn(expectedPage);

        Page<StockTransfer> result = transferService.pageList(null, null, null, null, 1, 10);
        assertNotNull(result);
        assertEquals(1, result.getRecords().size());
    }

    @Test
    @DisplayName("创建调拨单")
    void testCreateTransfer() {
        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            // 用 insert 收到的真实实体回填 selectById，模拟"落库后再查回来"，
            // 这样断言校验的是服务真正生成/计算出来的字段，而不是测试自己塞进去的假数据。
            StockTransfer[] savedRef = new StockTransfer[1];
            when(transferMapper.insert(any(StockTransfer.class))).thenAnswer(invocation -> {
                StockTransfer t = invocation.getArgument(0);
                t.setId(2L);
                savedRef[0] = t;
                return 1;
            });
            when(transferMapper.selectById(2L)).thenAnswer(invocation -> savedRef[0]);
            when(transferItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(testItems);
            when(transferMapper.updateById(any(StockTransfer.class))).thenReturn(1);

            StockTransferCreateDTO dto = new StockTransferCreateDTO();
            dto.setFromWarehouseId(10L);
            dto.setToWarehouseId(20L);
            dto.setRemark("常规调拨");
            StockTransferItemDTO itemDto = new StockTransferItemDTO();
            itemDto.setProductId(1001L);
            itemDto.setProductCode("P001");
            itemDto.setProductName("产品A");
            itemDto.setQuantity(new BigDecimal("50"));
            itemDto.setUnitCost(new BigDecimal("100"));
            dto.setItems(List.of(itemDto));

            StockTransfer result = transferService.createTransfer(dto);

            assertNotNull(result);
            assertEquals(0, result.getStatus());
            // 单号前缀以实现 generateTransferNo() 为准："DB"+yyyyMMdd+4 位流水
            assertTrue(result.getTransferNo().startsWith("DB"));
            verify(transferMapper).insert(any(StockTransfer.class));
            verify(transferItemMapper).insert(any(StockTransferItem.class));
        }
    }

    @Test
    @DisplayName("创建调拨单 - 无明细时使用空列表")
    void testCreateTransferEmptyItems() {
        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            // 同上：回填真实实体，totalItems 才能校验到服务端 calculateTotals 的计算结果
            StockTransfer[] savedRef = new StockTransfer[1];
            when(transferMapper.insert(any(StockTransfer.class))).thenAnswer(invocation -> {
                StockTransfer t = invocation.getArgument(0);
                t.setId(3L);
                savedRef[0] = t;
                return 1;
            });
            when(transferMapper.selectById(3L)).thenAnswer(invocation -> savedRef[0]);
            when(transferItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
            when(transferMapper.updateById(any(StockTransfer.class))).thenReturn(1);

            StockTransferCreateDTO dto = new StockTransferCreateDTO();
            dto.setFromWarehouseId(10L);
            dto.setToWarehouseId(20L);

            StockTransfer result = transferService.createTransfer(dto);

            assertNotNull(result);
            assertEquals(0, result.getTotalItems());
            verify(transferItemMapper, never()).insert(any(StockTransferItem.class));
        }
    }

    @Test
    @DisplayName("提交审批")
    void testSubmit() {
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        StockTransfer result = transferService.submitForApproval(1L);
        assertEquals(1, result.getStatus());
    }

    @Test
    @DisplayName("审批通过")
    void testApprove() {
        testTransfer.setStatus(1);
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        StockTransfer result = transferService.approve(1L, 200L, null);
        assertEquals(2, result.getStatus());
    }

    @Test
    @DisplayName("审批拒绝")
    void testReject() {
        testTransfer.setStatus(1);
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        StockTransfer result = transferService.reject(1L, "库存不足");
        // 状态码取值以实现 StockTransferStatus 枚举为准：REJECTED=3
        assertEquals(3, result.getStatus());
    }

    @Test
    @DisplayName("执行调拨")
    void testExecute() {
        testTransfer.setStatus(2); // APPROVED
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);

            StockTransfer result = transferService.execute(1L);

            // 状态码取值以实现 StockTransferStatus 枚举为准：COMPLETED=5
            assertEquals(5, result.getStatus());
        }
    }

    @Test
    @DisplayName("取消调拨单")
    void testCancel() {
        when(transferMapper.selectById(1L)).thenReturn(testTransfer); // status 0
        StockTransfer result = transferService.cancel(1L, "不再调拨");
        // 状态码取值以实现 StockTransferStatus 枚举为准：CANCELLED=6
        assertEquals(6, result.getStatus());
    }

    @Test
    @DisplayName("取消 - 已完成异常")
    void testCancelExecuted() {
        testTransfer.setStatus(5); // COMPLETED，已执行完的调拨单不允许取消
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        assertThrows(BusinessException.class, () -> transferService.cancel(1L, "test"));
    }

    @Test
    @DisplayName("获取明细")
    void testGetItems() {
        when(transferItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(testItems);
        List<StockTransferItem> items = transferService.getItems(1L);
        assertEquals(1, items.size());
    }

    @Test
    @DisplayName("状态异常 - 重复提交")
    void testDoubleSubmit() {
        testTransfer.setStatus(1);
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        assertThrows(BusinessException.class, () -> transferService.submitForApproval(1L));
    }

    @Test
    @DisplayName("状态异常 - 草稿执行")
    void testExecuteDraft() {
        when(transferMapper.selectById(1L)).thenReturn(testTransfer); // status 0
        assertThrows(BusinessException.class, () -> transferService.execute(1L));
    }

    @Test
    @DisplayName("单据不存在")
    void testNotFound() {
        when(transferMapper.selectById(999L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> transferService.submitForApproval(999L));
    }

    // ── A2：调拨走事件通道 + 成本口径（移动加权单价随事件带入调入仓） ──────────────

    @Test
    @DisplayName("执行调拨：调出 DECREASE(不带成本) + 调入 INCREASE(带调出仓移动加权单价)")
    void testExecuteEmitsEventsWithMovingCost() {
        testTransfer.setStatus(2); // APPROVED
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        // 调出仓 10：账面 100，移动加权单价 12.5
        when(stockMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(stock(10L, 1001L, "100", "12.5")));
        when(transferItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(testItems);

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);

            StockTransfer result = transferService.execute(1L);
            assertEquals(5, result.getStatus()); // COMPLETED

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(2)).publishEvent(captor.capture());
            List<InventoryChangeEvent> events = captor.getAllValues();

            InventoryChangeEvent out = events.get(0);
            assertEquals(InventoryChangeEvent.ChangeType.DECREASE, out.getType());
            assertEquals(1001L, out.getProductId());
            assertEquals(10L, out.getWarehouseId());
            assertBigEquals("100", out.getQuantity());
            assertNull(out.getUnitPrice(), "调出（出库）不重算单价，成本必须传 null");
            assertEquals("STOCK_TRANSFER", out.getSourceType());
            assertEquals(1L, out.getSourceId());
            assertEquals("TR20260610TEST01", out.getSourceNo());

            InventoryChangeEvent in = events.get(1);
            assertEquals(InventoryChangeEvent.ChangeType.INCREASE, in.getType());
            assertEquals(1001L, in.getProductId());
            assertEquals(20L, in.getWarehouseId());
            assertBigEquals("100", in.getQuantity());
            // 调拨不改变存货价值：调入成本 = 调出仓该商品当时的移动加权单价
            assertBigEquals("12.5", in.getUnitPrice());

            // 不得再直写 erp_stock（"既发事件又直写表"的双写回归会在此变红）
            verify(stockMapper, never()).insert(any(Stock.class));
            verify(stockMapper, never()).updateById(any(Stock.class));
        }
    }

    @Test
    @DisplayName("执行调拨：调出仓单价为空时，调入成本传 null（不按 0 参与加权）")
    void testExecutePassesNullCostWhenSourcePriceNull() {
        testTransfer.setStatus(2);
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        when(stockMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(stock(10L, 1001L, "100", (String) null)));
        when(transferItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(testItems);

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            transferService.execute(1L);

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(2)).publishEvent(captor.capture());
            assertNull(captor.getAllValues().get(1).getUnitPrice(),
                    "无可用单价必须传 null，绝不能按 0 参与移动加权");
        }
    }

    @Test
    @DisplayName("执行调拨：调出仓单价为 0 时，调入成本同样传 null")
    void testExecutePassesNullCostWhenSourcePriceZero() {
        testTransfer.setStatus(2);
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        when(stockMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(stock(10L, 1001L, "100", "0")));
        when(transferItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(testItems);

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            transferService.execute(1L);

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(2)).publishEvent(captor.capture());
            assertNull(captor.getAllValues().get(1).getUnitPrice(), "≤0 视为拿不到成本，传 null");
        }
    }

    @Test
    @DisplayName("执行调拨：源仓账面数量不足时拒单，且不发任何事件")
    void testExecuteRejectsInsufficientSource() {
        testTransfer.setStatus(2);
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        when(stockMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(stock(10L, 1001L, "10", "12.5"))); // 账面 10 < 明细 100
        when(transferItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(testItems);

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assertThrows(BusinessException.class, () -> transferService.execute(1L));
            verify(applicationEventPublisher, never()).publishEvent(any());
        }
    }

    @Test
    @DisplayName("执行调拨：监听器（同步过账）报冲突时异常必须上抛，单据不得推进")
    void testExecutePropagatesListenerConflict() {
        testTransfer.setStatus(2);
        when(transferMapper.selectById(1L)).thenReturn(testTransfer);
        when(stockMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(stock(10L, 1001L, "100", "12.5")));
        when(transferItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(testItems);
        // 模拟 wms 侧 InventoryChangeEventListener：StockService 返回 false（并发冲突/可用量不足）时抛异常
        doThrow(new IllegalStateException("库存已被并发修改，请重试"))
                .when(applicationEventPublisher).publishEvent(any(InventoryChangeEvent.class));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assertThrows(IllegalStateException.class, () -> transferService.execute(1L));
            // 一旦监听器抛错，不得把单据置为已完成、也不得落明细状态：否则就是"单据走完、库存没动"
            verify(transferMapper, never()).updateById(any(StockTransfer.class));
            verify(transferItemMapper, never()).updateById(any(StockTransferItem.class));
        }
    }

    private static Stock stock(Long warehouseId, Long productId, String qty, String unitPrice) {
        Stock s = new Stock();
        s.setWarehouseId(warehouseId);
        s.setProductId(productId);
        s.setQuantity(new BigDecimal(qty));
        s.setAvailableQuantity(new BigDecimal(qty));
        s.setUnitPrice(unitPrice != null ? new BigDecimal(unitPrice) : null);
        return s;
    }

    private static void assertBigEquals(String expected, BigDecimal actual) {
        assertNotNull(actual, "期望 " + expected + "，实际为 null");
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "期望 " + expected + "，实际 " + actual);
    }
}
