package cn.aiedge.erp.stock.service;

import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.stock.dto.StockAssembleQuery;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockAssemble;
import cn.aiedge.erp.stock.entity.StockAssembleItem;
import cn.aiedge.erp.stock.mapper.StockAssembleItemMapper;
import cn.aiedge.erp.stock.mapper.StockAssembleMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.service.impl.StockAssembleServiceImpl;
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
@DisplayName("组装单服务测试")
class StockAssembleServiceImplTest {

    /** LambdaUpdateWrapper.set(StockAssemble::getStatus) 需要 MP 的 TableInfo 缓存。 */
    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), StockAssemble.class);
    }

    @Mock
    private StockAssembleMapper assembleMapper;

    @Mock
    private StockAssembleItemMapper assembleItemMapper;

    /** execute() 只读子件库存行（取移动加权单价 + 数量校验）；写一律走事件。 */
    @Mock
    private StockMapper stockMapper;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    /** 商品特性校验：本测试关注组装逻辑，校验器以 mock 放行。 */
    @Mock
    private cn.aiedge.erp.batchsn.service.ProductFeatureValidator productFeatureValidator;

    @InjectMocks
    private StockAssembleServiceImpl assembleService;

    private StockAssemble testAssemble;

    @BeforeEach
    void setUp() {
        testAssemble = new StockAssemble();
        testAssemble.setId(1L);
        testAssemble.setAssembleNo("AS20260610TEST01");
        testAssemble.setWarehouseId(10L);
        testAssemble.setBomId(1L);
        testAssemble.setProductCode("P001");
        testAssemble.setProductName("成品A");
        testAssemble.setAssembleQuantity(new BigDecimal("10"));
        testAssemble.setAssembleFee(new BigDecimal("100"));
        testAssemble.setTotalCost(new BigDecimal("5000"));
        testAssemble.setStatus(0);
        testAssemble.setCreateTime(LocalDateTime.now());
        // MP 的 ServiceImpl.save/updateById/getById/page 都走父类 CrudRepository.baseMapper，
        // Mockito 的 @InjectMocks 只注入了本类声明的 Mapper 字段，基类字段仍为 null，
        // 故这里手工把 mapper 塞进 baseMapper，被测逻辑才走得到真正的分支。
        ReflectionTestUtils.setField(assembleService, "baseMapper", assembleMapper);
        lenient().when(productFeatureValidator.prefetch(any())).thenReturn(java.util.Collections.emptyMap());
    }

    @Test
    @DisplayName("分页查询")
    void testPageList() {
        Page<StockAssemble> expectedPage = new Page<>(1, 10);
        expectedPage.setRecords(List.of(testAssemble));
        when(assembleMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenReturn(expectedPage);

        Page<StockAssemble> result = assembleService.pageList(new StockAssembleQuery());
        assertNotNull(result);
        assertEquals(1, result.getRecords().size());
    }

    @Test
    @DisplayName("创建组装单")
    void testCreateAssemble() {
        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            when(assembleMapper.insert(any(StockAssemble.class))).thenAnswer(invocation -> {
                StockAssemble a = invocation.getArgument(0);
                a.setId(2L);
                return 1;
            });

            StockAssemble assemble = new StockAssemble();
            assemble.setWarehouseId(10L);
            assemble.setBomId(1L);
            assemble.setAssembleQuantity(new BigDecimal("5"));
            assemble.setAssembleFee(new BigDecimal("50"));

            StockAssembleItem item = new StockAssembleItem();
            item.setProductId(2001L);
            item.setProductCode("M001");
            item.setProductName("原材料A");
            item.setQuantity(new BigDecimal("10"));
            item.setUnitCost(new BigDecimal("20"));

            StockAssemble result = assembleService.createAssemble(assemble, List.of(item));

            assertNotNull(result);
            assertEquals(0, result.getStatus());
            // 单号前缀以实现为准：generateAssembleNo()/generateNo() 产出 "ZZD-"+yyyyMMdd+随机
            assertTrue(result.getAssembleNo().startsWith("ZZD-"));
            verify(assembleMapper).insert(any(StockAssemble.class));
            verify(assembleItemMapper).insert(any(StockAssembleItem.class));
        }
    }

    @Test
    @DisplayName("创建组装单 - 计算总成本")
    void testCreateAssembleCalculateCost() {
        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            when(assembleMapper.insert(any(StockAssemble.class))).thenAnswer(invocation -> {
                StockAssemble a = invocation.getArgument(0);
                a.setId(3L);
                return 1;
            });

            StockAssemble assemble = new StockAssemble();
            assemble.setWarehouseId(10L);
            assemble.setBomId(1L);
            assemble.setAssembleQuantity(new BigDecimal("2"));
            assemble.setAssembleFee(new BigDecimal("100"));

            StockAssembleItem item = new StockAssembleItem();
            item.setProductId(2001L);
            item.setProductCode("M001");
            item.setProductName("原材料A");
            item.setQuantity(new BigDecimal("5"));
            item.setUnitCost(new BigDecimal("20"));

            StockAssemble result = assembleService.createAssemble(assemble, List.of(item));

            // totalCost = qty * unitCost * assembleQuantity + assembleFee
            // = 5 * 20 * 2 + 100 = 300
            assertNotNull(result);
            verify(assembleItemMapper).insert(argThat((StockAssembleItem i) ->
                    i.getCost().compareTo(new BigDecimal("100")) == 0));
        }
    }

    @Test
    @DisplayName("提交审批")
    void testSubmit() {
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);
        StockAssemble result = assembleService.submitForApproval(1L);
        assertEquals(1, result.getStatus());
    }

    @Test
    @DisplayName("审批通过")
    void testApprove() {
        testAssemble.setStatus(1);
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);
        // 条件更新（WHERE status=1）成功=受影响 1 行
        when(assembleMapper.update(any(), any())).thenReturn(1);
        StockAssemble result = assembleService.approve(1L, 200L, null);
        assertEquals(2, result.getStatus());
    }

    @Test
    @DisplayName("审批拒绝")
    void testReject() {
        testAssemble.setStatus(1);
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);
        when(assembleMapper.update(any(), any())).thenReturn(1);
        StockAssemble result = assembleService.reject(1L, "BOM配置有误");
        assertEquals(4, result.getStatus());
    }

    @Test
    @DisplayName("执行组装")
    void testExecute() {
        testAssemble.setStatus(2);
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);
        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);

            StockAssemble result = assembleService.execute(1L);

            assertEquals(3, result.getStatus());
        }
    }

    @Test
    @DisplayName("执行组装 - 未审批异常")
    void testExecuteNotApproved() {
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble); // status 0
        assertThrows(BusinessException.class, () -> assembleService.execute(1L));
    }

    @Test
    @DisplayName("取消组装单")
    void testCancel() {
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble); // status 0
        StockAssemble result = assembleService.cancel(1L, "取消组装");
        assertEquals(5, result.getStatus());
    }

    @Test
    @DisplayName("取消 - 已执行异常")
    void testCancelExecuted() {
        testAssemble.setStatus(3);
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);
        assertThrows(BusinessException.class, () -> assembleService.cancel(1L, "test"));
    }

    @Test
    @DisplayName("获取明细")
    void testGetItems() {
        List<StockAssembleItem> items = new ArrayList<>();
        StockAssembleItem item = new StockAssembleItem();
        item.setId(1L);
        item.setAssembleId(1L);
        item.setProductName("原材料A");
        items.add(item);

        when(assembleItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(items);

        List<StockAssembleItem> result = assembleService.getItemList(1L);
        assertEquals(1, result.size());
    }

    @Test
    @DisplayName("状态异常 - 已审批再提交")
    void testSubmitApproved() {
        testAssemble.setStatus(2);
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);
        assertThrows(BusinessException.class, () -> assembleService.submitForApproval(1L));
    }

    @Test
    @DisplayName("状态异常 - 已执行再审批")
    void testApproveExecuted() {
        testAssemble.setStatus(3);
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);
        assertThrows(BusinessException.class, () -> assembleService.approve(1L, 200L, null));
    }

    // ── A2：组装走事件通道 + 成品成本口径（Σ子件成本 ÷ 成品数量） ─────────────────

    @Test
    @DisplayName("执行组装：子件 DECREASE(不带成本) + 成品 INCREASE(Σ子件成本÷成品数量)")
    void testExecuteEmitsEventsWithWeightedCost() {
        testAssemble.setStatus(2);
        testAssemble.setOutWarehouseId(10L);  // 原料仓
        testAssemble.setInWarehouseId(20L);   // 成品仓
        testAssemble.setProductId(3001L);
        testAssemble.setOutputQuantity(new BigDecimal("2"));
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);

        StockAssembleItem item = new StockAssembleItem();
        item.setProductId(2001L);
        item.setProductName("原材料A");
        item.setQuantity(new BigDecimal("6"));
        when(assembleItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));
        // 子件库存：账面 100，移动加权单价 10 → 成品成本 = 6×10 ÷ 2 = 30
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 2001L, "100", "10"));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);

            StockAssemble result = assembleService.execute(1L);
            assertEquals(3, result.getStatus());

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(2)).publishEvent(captor.capture());
            List<InventoryChangeEvent> events = captor.getAllValues();

            InventoryChangeEvent sub = events.get(0);
            assertEquals(InventoryChangeEvent.ChangeType.DECREASE, sub.getType());
            assertEquals(2001L, sub.getProductId());
            assertEquals(10L, sub.getWarehouseId());
            assertBigEquals("6", sub.getQuantity());
            assertNull(sub.getUnitPrice(), "子件出库不重算单价，成本必须传 null");
            assertEquals("STOCK_ASSEMBLE", sub.getSourceType());
            assertEquals(1L, sub.getSourceId());
            assertEquals("AS20260610TEST01", sub.getSourceNo());

            InventoryChangeEvent product = events.get(1);
            assertEquals(InventoryChangeEvent.ChangeType.INCREASE, product.getType());
            assertEquals(3001L, product.getProductId());
            assertEquals(20L, product.getWarehouseId());
            assertBigEquals("2", product.getQuantity());
            assertBigEquals("30", product.getUnitPrice());

            // 不得再直写 erp_stock（双写回归会在此变红）
            verify(stockMapper, never()).insert(any(Stock.class));
            verify(stockMapper, never()).updateById(any(Stock.class));
        }
    }

    @Test
    @DisplayName("执行组装：子件单价为空时成品成本传 null（不按 0 参与加权）")
    void testExecutePassesNullProductCostWhenSubPriceNull() {
        testAssemble.setStatus(2);
        testAssemble.setProductId(3002L);
        testAssemble.setOutputQuantity(new BigDecimal("2"));
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);

        StockAssembleItem item = new StockAssembleItem();
        item.setProductId(2002L);
        item.setProductName("原材料B");
        item.setQuantity(new BigDecimal("6"));
        when(assembleItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 2002L, "100", (String) null));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assembleService.execute(1L);

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(2)).publishEvent(captor.capture());
            assertNull(captor.getAllValues().get(1).getUnitPrice(),
                    "任一子件单价取不到 ⇒ 成品成本整体不可确定，必须传 null");
        }
    }

    @Test
    @DisplayName("执行组装：子件单价为 0 时成品成本同样传 null")
    void testExecutePassesNullProductCostWhenSubPriceZero() {
        testAssemble.setStatus(2);
        testAssemble.setProductId(3003L);
        testAssemble.setOutputQuantity(new BigDecimal("2"));
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);

        StockAssembleItem item = new StockAssembleItem();
        item.setProductId(2003L);
        item.setProductName("原材料C");
        item.setQuantity(new BigDecimal("6"));
        when(assembleItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 2003L, "100", BigDecimal.ZERO));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assembleService.execute(1L);

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(2)).publishEvent(captor.capture());
            assertNull(captor.getAllValues().get(1).getUnitPrice(), "≤0 视为拿不到成本，传 null");
        }
    }

    @Test
    @DisplayName("执行组装：只要有一个子件取不到单价，成品成本整体传 null（不得只按已知子件求和）")
    void testExecuteNullCostWhenAnyComponentPriceMissing() {
        testAssemble.setStatus(2);
        testAssemble.setProductId(3005L);
        testAssemble.setOutputQuantity(new BigDecimal("2"));
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);

        StockAssembleItem priced = new StockAssembleItem();
        priced.setProductId(2007L);
        priced.setProductName("有价子件");
        priced.setQuantity(new BigDecimal("6"));
        StockAssembleItem unpriced = new StockAssembleItem();
        unpriced.setProductId(2008L);
        unpriced.setProductName("无价子件");
        unpriced.setQuantity(new BigDecimal("4"));
        when(assembleItemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(priced, unpriced));
        // 第一次读有价子件、第二次读无价子件
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 2007L, "100", "10"),
                            stock(10L, 2008L, "100", (String) null));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assembleService.execute(1L);

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(3)).publishEvent(captor.capture());
            List<InventoryChangeEvent> events = captor.getAllValues();
            assertBigEquals("6", events.get(0).getQuantity());
            assertBigEquals("4", events.get(1).getQuantity());
            // 若实现"跳过无价子件、只按 6×10/2=30 计价"，这里会变成 30 而非 null
            assertNull(events.get(2).getUnitPrice(),
                    "合计不可确定时必须整体传 null，绝不能按 0 或只按已知子件估算");
        }
    }

    @Test
    @DisplayName("执行组装：成品数量为 0 时不除零，成品成本传 null")
    void testExecuteOutputZeroDoesNotDivideByZero() {
        testAssemble.setStatus(2);
        testAssemble.setProductId(3004L);
        testAssemble.setOutputQuantity(BigDecimal.ZERO);
        testAssemble.setAssembleQuantity(new BigDecimal("5"));
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);

        StockAssembleItem item = new StockAssembleItem();
        item.setProductId(2004L);
        item.setProductName("原材料D");
        item.setQuantity(new BigDecimal("6"));
        when(assembleItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 2004L, "100", "10"));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            // 若实现退化为直接做除法，这里会抛 ArithmeticException（除以 0）
            assembleService.execute(1L);

            ArgumentCaptor<InventoryChangeEvent> captor = ArgumentCaptor.forClass(InventoryChangeEvent.class);
            verify(applicationEventPublisher, times(2)).publishEvent(captor.capture());
            InventoryChangeEvent product = captor.getAllValues().get(1);
            assertBigEquals("0", product.getQuantity());
            assertNull(product.getUnitPrice(), "成品数量为 0 时成本不可确定，传 null");
        }
    }

    @Test
    @DisplayName("执行组装：子件账面数量不足时拒单，且不发任何事件")
    void testExecuteRejectsInsufficientComponent() {
        testAssemble.setStatus(2);
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);

        StockAssembleItem item = new StockAssembleItem();
        item.setProductId(2005L);
        item.setProductName("原材料E");
        item.setQuantity(new BigDecimal("6"));
        when(assembleItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 2005L, "1", "10")); // 账面 1 < 需要 6

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assertThrows(BusinessException.class, () -> assembleService.execute(1L));
            verify(applicationEventPublisher, never()).publishEvent(any());
        }
    }

    @Test
    @DisplayName("执行组装：监听器（同步过账）报冲突时异常必须上抛，单据不得推进")
    void testExecutePropagatesListenerConflict() {
        testAssemble.setStatus(2);
        when(assembleMapper.selectById(1L)).thenReturn(testAssemble);

        StockAssembleItem item = new StockAssembleItem();
        item.setProductId(2006L);
        item.setProductName("原材料F");
        item.setQuantity(new BigDecimal("6"));
        when(assembleItemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));
        when(stockMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(stock(10L, 2006L, "100", "10"));
        // 模拟 wms 侧 InventoryChangeEventListener：StockService 返回 false（并发冲突/可用量不足）时抛异常
        doThrow(new IllegalStateException("库存已被并发修改，请重试"))
                .when(applicationEventPublisher).publishEvent(any(InventoryChangeEvent.class));

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::getLoginIdAsLong).thenReturn(100L);
            assertThrows(IllegalStateException.class, () -> assembleService.execute(1L));
            // 一旦监听器抛错，不得把单据置为已执行
            verify(assembleMapper, never()).updateById(any(StockAssemble.class));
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
