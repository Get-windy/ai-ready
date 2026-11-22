package cn.aiedge.erp.stock.service;

import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.stock.dto.StockSplitQuery;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockSplit;
import cn.aiedge.erp.stock.entity.StockSplitItem;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.mapper.StockSplitItemMapper;
import cn.aiedge.erp.stock.mapper.StockSplitMapper;
import cn.aiedge.erp.stock.service.impl.StockSplitServiceImpl;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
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
@DisplayName("拆分单服务测试")
class StockSplitServiceImplTest {

    /** LambdaUpdateWrapper.set(StockSplit::getStatus) 需要 MP 的 TableInfo 缓存。 */
    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), StockSplit.class);
    }

    @Mock
    private StockSplitMapper splitMapper;

    @Mock
    private StockSplitItemMapper splitItemMapper;

    /** execute() 只读原品库存行做数量校验；写一律走事件。 */
    @Mock
    private StockMapper stockMapper;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    /** 商品特性校验：本测试关注拆分逻辑，校验器以 mock 放行。 */
    @Mock
    private cn.aiedge.erp.batchsn.service.ProductFeatureValidator productFeatureValidator;

    @InjectMocks
    private StockSplitServiceImpl splitService;

    private StockSplit testSplit;

    @BeforeEach
    void setUp() {
        testSplit = new StockSplit();
        testSplit.setId(1L);
        testSplit.setSplitNo("SP20260610TEST01");
        testSplit.setWarehouseId(10L);
        testSplit.setBomId(1L);
        testSplit.setProductCode("P001");
        testSplit.setProductName("成品A");
        testSplit.setSplitQuantity(new BigDecimal("5"));
        testSplit.setOutputTotalCost(new BigDecimal("2500"));
        testSplit.setStatus(0);
        testSplit.setCreateTime(LocalDateTime.now());
        // MP ServiceImpl 的 save/updateById/getById/page 走基类 CrudRepository.baseMapper，
        // @InjectMocks 只填本类字段，故手工注入，避免 "baseMapper can not be null"。
        ReflectionTestUtils.setField(splitService, "baseMapper", splitMapper);
        lenient().when(productFeatureValidator.prefetch(any())).thenReturn(java.util.Collections.emptyMap());
    }

    @Test
    @DisplayName("分页查询")
    void testPageList() {
        Page<StockSplit> expectedPage = new Page<>(1, 10);
        expectedPage.setRecords(List.of(testSplit));
        when(splitMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenReturn(expectedPage);

        Page<StockSplit> result = splitService.pageList(new StockSplitQuery());
        assertNotNull(result);
        assertEquals(1, result.getRecords().size());
    }

    @Test
    @DisplayName("创建拆分单")
    void testCreateSplit() {
        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            when(splitMapper.insert(any(StockSplit.class))).thenAnswer(invocation -> {
                StockSplit s = invocation.getArgument(0);
                s.setId(2L);
                return 1;
            });

            StockSplit split = new StockSplit();
            split.setWarehouseId(10L);
            split.setBomId(1L);
            split.setSplitQuantity(new BigDecimal("3"));

            StockSplitItem item = new StockSplitItem();
            item.setProductId(2001L);
            item.setProductCode("M001");
            item.setProductName("子件A");
            item.setQuantity(new BigDecimal("6"));
            item.setUnitCost(new BigDecimal("15"));

            StockSplit result = splitService.createSplit(split, List.of(item));

            assertNotNull(result);
            assertEquals(0, result.getStatus());
            assertTrue(result.getSplitNo().startsWith("CXD-"));
            verify(splitMapper).insert(any(StockSplit.class));
            verify(splitItemMapper).insert(any(StockSplitItem.class));
        }
    }

    @Test
    @DisplayName("提交审批")
    void testSubmit() {
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        StockSplit result = splitService.submitForApproval(1L);
        assertEquals(1, result.getStatus());
    }

    @Test
    @DisplayName("审批通过")
    void testApprove() {
        testSplit.setStatus(1);
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        // 条件更新（WHERE status=1）成功=受影响 1 行
        when(splitMapper.update(any(), any())).thenReturn(1);
        StockSplit result = splitService.approve(1L, 200L, null);
        assertEquals(2, result.getStatus());
    }

    @Test
    @DisplayName("审批拒绝")
    void testReject() {
        testSplit.setStatus(1);
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        when(splitMapper.update(any(), any())).thenReturn(1);
        StockSplit result = splitService.reject(1L, "拆分方案不合理");
        assertEquals(4, result.getStatus());
    }

    @Test
    @DisplayName("执行拆分：原品 DECREASE（不带成本）")
    void testExecute() {
        testSplit.setStatus(2);
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        Stock originalStock = new Stock();
        originalStock.setQuantity(new BigDecimal("10"));
        originalStock.setAvailableQuantity(new BigDecimal("10"));
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(originalStock);
        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);

            StockSplit result = splitService.execute(1L);

            assertEquals(3, result.getStatus());
            // 原品出库不再直写库存表，改为发 DECREASE 事件（数量语义 = 单据的 splitQuantity）
            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher).publishEvent(captor.capture());
            InventoryChangeEvent out = captor.getValue();
            assertEquals(InventoryChangeEvent.ChangeType.DECREASE, out.getType());
            assertBigEquals("5", out.getQuantity());
            assertNull(out.getUnitPrice(), "原品出库不重算单价，成本必须传 null");

            // 不得再直写 erp_stock（双写回归会在此变红）
            verify(stockMapper, never()).insert(any(Stock.class));
            verify(stockMapper, never()).updateById(any(Stock.class));
        }
    }

    @Test
    @DisplayName("执行拆分 - 未审批异常")
    void testExecuteNotApproved() {
        when(splitMapper.selectById(1L)).thenReturn(testSplit); // status 0
        assertThrows(BusinessException.class, () -> splitService.execute(1L));
    }

    @Test
    @DisplayName("取消拆分单")
    void testCancel() {
        when(splitMapper.selectById(1L)).thenReturn(testSplit); // status 0
        StockSplit result = splitService.cancel(1L, "取消拆分");
        assertEquals(5, result.getStatus());
    }

    @Test
    @DisplayName("取消 - 已执行异常")
    void testCancelExecuted() {
        testSplit.setStatus(3);
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        assertThrows(BusinessException.class, () -> splitService.cancel(1L, "test"));
    }

    @Test
    @DisplayName("取消 - 单据不存在")
    void testCancelNotFound() {
        when(splitMapper.selectById(999L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> splitService.cancel(999L, "test"));
    }

    @Test
    @DisplayName("获取明细")
    void testGetItems() {
        List<StockSplitItem> items = new ArrayList<>();
        StockSplitItem item = new StockSplitItem();
        item.setId(1L);
        item.setSplitId(1L);
        item.setProductName("子件A");
        items.add(item);

        when(splitItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(items);

        List<StockSplitItem> result = splitService.getItemList(1L);
        assertEquals(1, result.size());
    }

    @Test
    @DisplayName("状态异常 - 重复提交")
    void testDoubleSubmit() {
        testSplit.setStatus(1);
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        assertThrows(BusinessException.class, () -> splitService.submitForApproval(1L));
    }

    @Test
    @DisplayName("状态异常 - 草稿审批")
    void testApproveDraft() {
        when(splitMapper.selectById(1L)).thenReturn(testSplit); // status 0
        assertThrows(BusinessException.class, () -> splitService.approve(1L, 200L, null));
    }

    @Test
    @DisplayName("实体属性验证")
    void testEntityProperties() {
        assertEquals(1L, testSplit.getId());
        assertEquals("SP20260610TEST01", testSplit.getSplitNo());
        assertEquals(10L, testSplit.getWarehouseId());
        assertEquals(new BigDecimal("5"), testSplit.getSplitQuantity());
        assertEquals(0, testSplit.getStatus());
    }

    // ── A2：拆分走事件通道 + 子件入库单价 = 分摊成本 ÷ 入库数量 ───────────────────

    @Test
    @DisplayName("执行拆分：子件 INCREASE 单价 = 分摊成本 ÷ 入库数量（沿用既有分摊口径）")
    void testExecuteAllocatesUnitCost() {
        testSplit.setStatus(2);
        testSplit.setOutWarehouseId(10L);  // 原品出库仓
        testSplit.setInWarehouseId(20L);   // 子件入库仓
        testSplit.setProductId(4001L);
        testSplit.setSplitQuantity(new BigDecimal("5"));
        testSplit.setOutputTotalCost(new BigDecimal("300"));
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 4001L, "100", (String) null));

        StockSplitItem byRatio = new StockSplitItem();
        byRatio.setProductId(5001L);
        byRatio.setProductName("子件甲");
        byRatio.setQuantity(new BigDecimal("6"));
        byRatio.setAllocationRatio(new BigDecimal("0.75")); // 300×0.75=225；入库 6×5=30 → 单价 7.5
        StockSplitItem byQuantity = new StockSplitItem();
        byQuantity.setProductId(5002L);
        byQuantity.setProductName("子件乙");
        byQuantity.setQuantity(new BigDecimal("4"));        // 300×4/10=120；入库 4×5=20 → 单价 6
        when(splitItemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(byRatio, byQuantity));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            splitService.execute(1L);

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(3)).publishEvent(captor.capture());
            List<InventoryChangeEvent> events = captor.getAllValues();

            InventoryChangeEvent out = events.get(0);
            assertEquals(InventoryChangeEvent.ChangeType.DECREASE, out.getType());
            assertEquals(4001L, out.getProductId());
            assertEquals(10L, out.getWarehouseId());
            assertBigEquals("5", out.getQuantity());
            assertNull(out.getUnitPrice());

            InventoryChangeEvent in1 = events.get(1);
            assertEquals(InventoryChangeEvent.ChangeType.INCREASE, in1.getType());
            assertEquals(5001L, in1.getProductId());
            assertEquals(20L, in1.getWarehouseId());
            assertBigEquals("30", in1.getQuantity());
            assertBigEquals("7.5", in1.getUnitPrice());

            InventoryChangeEvent in2 = events.get(2);
            assertEquals(5002L, in2.getProductId());
            assertBigEquals("20", in2.getQuantity());
            assertBigEquals("6", in2.getUnitPrice());

            // 分摊额仍按既有口径回写明细（复用而非另立一套）
            assertBigEquals("225", byRatio.getCost());
            assertBigEquals("120", byQuantity.getCost());

            verify(stockMapper, never()).insert(any(Stock.class));
            verify(stockMapper, never()).updateById(any(Stock.class));
        }
    }

    @Test
    @DisplayName("执行拆分：总成本为 0（分摊不可用）时子件入库成本传 null")
    void testExecutePassesNullCostWhenAllocationUnavailable() {
        testSplit.setStatus(2);
        testSplit.setProductId(4002L);
        testSplit.setOutputTotalCost(BigDecimal.ZERO);
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 4002L, "100", (String) null));

        StockSplitItem item = new StockSplitItem();
        item.setProductId(5003L);
        item.setProductName("子件丙");
        item.setQuantity(new BigDecimal("6"));
        when(splitItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            splitService.execute(1L);

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(2)).publishEvent(captor.capture());
            InventoryChangeEvent in = captor.getAllValues().get(1);
            assertBigEquals("30", in.getQuantity());
            assertNull(in.getUnitPrice(), "分摊不可用时必须传 null，绝不能按 0 参与移动加权");
        }
    }

    @Test
    @DisplayName("执行拆分：原品账面数量不足时拒单，且不发任何事件")
    void testExecuteRejectsInsufficientOriginal() {
        testSplit.setStatus(2);
        testSplit.setProductId(4003L);
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 4003L, "3", (String) null)); // 账面 3 < 需要 5

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assertThrows(BusinessException.class, () -> splitService.execute(1L));
            verify(applicationEventPublisher, never()).publishEvent(any());
        }
    }

    @Test
    @DisplayName("执行拆分：监听器（同步过账）报冲突时异常必须上抛，单据不得推进")
    void testExecutePropagatesListenerConflict() {
        testSplit.setStatus(2);
        testSplit.setProductId(4004L);
        when(splitMapper.selectById(1L)).thenReturn(testSplit);
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 4004L, "100", (String) null));
        // 模拟 wms 侧 InventoryChangeEventListener：StockService 返回 false（并发冲突/可用量不足）时抛异常
        doThrow(new IllegalStateException("库存已被并发修改，请重试"))
                .when(applicationEventPublisher).publishEvent(any(InventoryChangeEvent.class));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assertThrows(IllegalStateException.class, () -> splitService.execute(1L));
            verify(splitMapper, never()).updateById(any(StockSplit.class));
        }
    }

    private static Stock stock(Long warehouseId, Long productId, String qty, String unitPrice) {
        return stock(warehouseId, productId, qty,
                unitPrice != null ? new BigDecimal(unitPrice) : null);
    }

    private static Stock stock(Long warehouseId, Long productId, String qty, BigDecimal unitPrice) {
        Stock s = new Stock();
        s.setWarehouseId(warehouseId);
        s.setProductId(productId);
        s.setQuantity(new BigDecimal(qty));
        s.setAvailableQuantity(new BigDecimal(qty));
        s.setUnitPrice(unitPrice);
        return s;
    }

    private static void assertBigEquals(String expected, BigDecimal actual) {
        assertNotNull(actual, "期望 " + expected + "，实际为 null");
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "期望 " + expected + "，实际 " + actual);
    }
}
