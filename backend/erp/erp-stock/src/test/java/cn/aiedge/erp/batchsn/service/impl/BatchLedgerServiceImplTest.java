package cn.aiedge.erp.batchsn.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.entity.BatchFlowRecord;
import cn.aiedge.erp.batchsn.entity.BatchNumber;
import cn.aiedge.erp.batchsn.mapper.BatchFlowRecordMapper;
import cn.aiedge.erp.batchsn.mapper.BatchNumberMapper;
import cn.aiedge.erp.batchsn.service.BatchLedgerService;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.WarehouseMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 批次台账单测：有效期推导、数量增减、幂等判定、跳过规则。
 *
 * <p>全部用 mock mapper，不连真实数据库。</p>
 */
@ExtendWith(MockitoExtension.class)
class BatchLedgerServiceImplTest {

    @Mock
    private BatchNumberMapper batchNumberMapper;
    @Mock
    private BatchFlowRecordMapper batchFlowRecordMapper;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private WarehouseMapper warehouseMapper;

    @InjectMocks
    private BatchLedgerServiceImpl service;

    /**
     * LambdaQueryWrapper 的 {@code getSqlSegment()} 需要 TableInfo 缓存才能把方法引用
     * 解析成列名；纯单测没有启动 MyBatis，这里手工初始化本次断言用到的实体。
     */
    @BeforeAll
    static void initTableInfoCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, BatchNumber.class);
        TableInfoHelper.initTableInfo(assistant, BatchFlowRecord.class);
    }

    // ── 纯函数：有效期推导 ─────────────────────────────────────────────

    @Test
    @DisplayName("有效期推导：显式有效期优先于生产日期+保质期")
    void explicitValidityWins() {
        LocalDate explicit = LocalDate.of(2027, 1, 1);
        assertEquals(explicit, BatchLedgerServiceImpl.resolveExpiryDate(
                explicit, LocalDate.of(2026, 1, 1), 365));
    }

    @Test
    @DisplayName("有效期推导：无显式有效期时用生产日期+商品保质期天数")
    void derivesFromShelfLife() {
        assertEquals(LocalDate.of(2027, 1, 1), BatchLedgerServiceImpl.resolveExpiryDate(
                null, LocalDate.of(2026, 1, 1), 365));
    }

    @Test
    @DisplayName("有效期推导：生产日期或保质期缺失时留空，不臆造日期")
    void leavesNullWhenCannotDerive() {
        assertNull(BatchLedgerServiceImpl.resolveExpiryDate(null, null, 365));
        assertNull(BatchLedgerServiceImpl.resolveExpiryDate(null, LocalDate.of(2026, 1, 1), null));
        assertNull(BatchLedgerServiceImpl.resolveExpiryDate(null, LocalDate.of(2026, 1, 1), 0));
    }

    @Test
    @DisplayName("批次特性判定：批次管理或保质期管理任一为 1 即生效")
    void batchManagedWhenEitherFlagIsOne() {
        Product onlyBatch = new Product();
        onlyBatch.setIsBatchManaged(1);
        Product onlyExpiry = new Product();
        onlyExpiry.setIsBatchExpiryManaged(1);
        Product none = new Product();
        none.setIsBatchManaged(0);
        none.setIsBatchExpiryManaged(0);

        assertTrue(BatchLedgerServiceImpl.isBatchManaged(onlyBatch));
        assertTrue(BatchLedgerServiceImpl.isBatchManaged(onlyExpiry));
        assertFalse(BatchLedgerServiceImpl.isBatchManaged(none));
        assertFalse(BatchLedgerServiceImpl.isBatchManaged(null));
    }

    // ── 入库 ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("入库：批次不存在时新建，写数量/日期/来源并记一条 IN 流水")
    void inboundCreatesBatchAndFlow() {
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(batchNumberMapper.insert(any(BatchNumber.class))).thenReturn(1);

        boolean applied = service.applyInbound(entry(BatchLedgerService.FLOW_IN, new BigDecimal("5")));

        assertTrue(applied);
        ArgumentCaptor<BatchNumber> batchCaptor = ArgumentCaptor.forClass(BatchNumber.class);
        verify(batchNumberMapper).insert(batchCaptor.capture());
        BatchNumber saved = batchCaptor.getValue();
        assertEquals("LOT-001", saved.getBatchNo());
        assertEquals(0, new BigDecimal("5").compareTo(saved.getTotalQuantity()));
        assertEquals(0, new BigDecimal("5").compareTo(saved.getAvailableQuantity()));
        assertEquals(LocalDate.of(2026, 1, 1), saved.getProductionDate());
        // 显式有效期优先
        assertEquals(LocalDate.of(2027, 6, 1), saved.getExpirationDate());

        ArgumentCaptor<BatchFlowRecord> flowCaptor = ArgumentCaptor.forClass(BatchFlowRecord.class);
        verify(batchFlowRecordMapper).insert(flowCaptor.capture());
        BatchFlowRecord flow = flowCaptor.getValue();
        assertEquals(BatchLedgerService.FLOW_IN, flow.getFlowType());
        assertEquals(0, new BigDecimal("5").compareTo(flow.getQuantityChange()));
        assertEquals(0, BigDecimal.ZERO.compareTo(flow.getBeforeQuantity()));
        assertEquals(0, new BigDecimal("5").compareTo(flow.getAfterQuantity()));
        assertEquals(100L, flow.getFlowId());
    }

    @Test
    @DisplayName("入库：批次已存在时累加，流水记录变动前/后可用量")
    void inboundAccumulatesExistingBatch() {
        Product product = managedProduct(10L);
        BatchNumber existing = existingBatch(new BigDecimal("10"));
        when(productMapper.selectById(10L)).thenReturn(product);
        when(batchNumberMapper.selectList(any())).thenReturn(List.of(existing));
        when(batchFlowRecordMapper.selectCount(any())).thenReturn(0L);
        when(batchNumberMapper.selectById(1L)).thenReturn(existing);
        when(batchNumberMapper.updateById(any(BatchNumber.class))).thenReturn(1);

        boolean applied = service.applyInbound(entry(BatchLedgerService.FLOW_IN, new BigDecimal("5")));

        assertTrue(applied);
        assertEquals(0, new BigDecimal("15").compareTo(existing.getAvailableQuantity()));
        assertEquals(0, new BigDecimal("15").compareTo(existing.getTotalQuantity()));

        ArgumentCaptor<BatchFlowRecord> flowCaptor = ArgumentCaptor.forClass(BatchFlowRecord.class);
        verify(batchFlowRecordMapper).insert(flowCaptor.capture());
        assertEquals(0, new BigDecimal("10").compareTo(flowCaptor.getValue().getBeforeQuantity()));
        assertEquals(0, new BigDecimal("15").compareTo(flowCaptor.getValue().getAfterQuantity()));
    }

    @Test
    @DisplayName("幂等：同一幂等键已有流水时不重复加减")
    void inboundIsIdempotent() {
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(List.of(existingBatch(new BigDecimal("10"))));
        when(batchFlowRecordMapper.selectCount(any())).thenReturn(1L);

        boolean applied = service.applyInbound(entry(BatchLedgerService.FLOW_IN, new BigDecimal("5")));

        assertFalse(applied);
        verify(batchNumberMapper, never()).updateById(any(BatchNumber.class));
        verify(batchFlowRecordMapper, never()).insert(any(BatchFlowRecord.class));
    }

    @Test
    @DisplayName("幂等键：有明细行 ID 时按 (source_type, source_item_id, batch_id, flow_type) 判重")
    void idempotencyUsesSourceItemIdWhenPresent() {
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(List.of(existingBatch(new BigDecimal("10"))));
        when(batchFlowRecordMapper.selectCount(any())).thenReturn(0L);
        when(batchNumberMapper.selectById(1L)).thenReturn(existingBatch(new BigDecimal("10")));
        when(batchNumberMapper.updateById(any(BatchNumber.class))).thenReturn(1);

        service.applyInbound(entry(BatchLedgerService.FLOW_IN, new BigDecimal("5"), 2001L));

        ArgumentCaptor<Wrapper<BatchFlowRecord>> captor = wrapperCaptor();
        verify(batchFlowRecordMapper).selectCount(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("source_item_id"), "幂等键应包含 source_item_id: " + sql);
        assertTrue(sql.contains("source_type"), "幂等键应包含 source_type: " + sql);
        assertFalse(sql.contains("flow_id"), "有行 ID 时不应再按 flow_id 判重: " + sql);
    }

    @Test
    @DisplayName("幂等键：无明细行 ID 时退化为 (source_type, flow_id, batch_id, flow_type)")
    void idempotencyFallsBackToFlowIdWhenItemMissing() {
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(List.of(existingBatch(new BigDecimal("10"))));
        when(batchFlowRecordMapper.selectCount(any())).thenReturn(0L);
        when(batchNumberMapper.selectById(1L)).thenReturn(existingBatch(new BigDecimal("10")));
        when(batchNumberMapper.updateById(any(BatchNumber.class))).thenReturn(1);

        service.applyInbound(entry(BatchLedgerService.FLOW_IN, new BigDecimal("5"), null));

        ArgumentCaptor<Wrapper<BatchFlowRecord>> captor = wrapperCaptor();
        verify(batchFlowRecordMapper).selectCount(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("flow_id"), "无行 ID 时应按 flow_id 判重: " + sql);
        assertTrue(sql.contains("source_type"), "幂等键应包含 source_type: " + sql);
        assertTrue(sql.contains("source_item_id IS NULL"),
                "无行 ID 时应限定 source_item_id 为空: " + sql);
    }

    @Test
    @DisplayName("同一单据多行同批次：明细行 ID 不同 → 两行分别入账")
    void sameDocumentDifferentItemsBothApplied() {
        BatchNumber existing = existingBatch(new BigDecimal("10"));
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(List.of(existing));
        when(batchFlowRecordMapper.selectCount(any())).thenReturn(0L);
        when(batchNumberMapper.selectById(1L)).thenReturn(existing);
        when(batchNumberMapper.updateById(any(BatchNumber.class))).thenReturn(1);

        assertTrue(service.applyInbound(entry(BatchLedgerService.FLOW_IN, new BigDecimal("5"), 2001L)));
        assertTrue(service.applyInbound(entry(BatchLedgerService.FLOW_IN, new BigDecimal("3"), 2002L)));

        verify(batchNumberMapper, times(2)).updateById(any(BatchNumber.class));
        verify(batchFlowRecordMapper, times(2)).insert(any(BatchFlowRecord.class));
    }

    @Test
    @DisplayName("批次查询：仓库是业务键的一部分，查询条件必须带 warehouse_id")
    void findBatchScopesByWarehouse() {
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(batchNumberMapper.insert(any(BatchNumber.class))).thenReturn(1);

        service.applyInbound(entry(BatchLedgerService.FLOW_IN, new BigDecimal("5")));

        ArgumentCaptor<Wrapper<BatchNumber>> captor = wrapperCaptor();
        verify(batchNumberMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("warehouse_id"), "批次查询必须带 warehouse_id: " + sql);
    }

    // ── 出库 ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("出库：批次可用量不足时抛业务异常，批次账不能为负")
    void outboundRejectsWhenAvailableInsufficient() {
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(List.of(existingBatch(new BigDecimal("3"))));
        when(batchFlowRecordMapper.selectCount(any())).thenReturn(0L);
        when(batchNumberMapper.selectById(1L)).thenReturn(existingBatch(new BigDecimal("3")));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.applyOutbound(entry(BatchLedgerService.FLOW_OUT, new BigDecimal("5"))));
        assertTrue(ex.getMessage().contains("批次可用量不足"));
        verify(batchNumberMapper, never()).updateById(any(BatchNumber.class));
    }

    @Test
    @DisplayName("出库：批次不存在时只跳过，不阻断业务（过渡期存量单据）")
    void outboundSkipsMissingBatch() {
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(Collections.emptyList());

        boolean applied = service.applyOutbound(entry(BatchLedgerService.FLOW_OUT, new BigDecimal("5")));

        assertFalse(applied);
        verifyNoInteractions(batchFlowRecordMapper);
    }

    @Test
    @DisplayName("出库：正常扣减并记一条 OUT 流水（数量变化为负）")
    void outboundDecrementsAndWritesFlow() {
        BatchNumber existing = existingBatch(new BigDecimal("10"));
        when(productMapper.selectById(10L)).thenReturn(managedProduct(10L));
        when(batchNumberMapper.selectList(any())).thenReturn(List.of(existing));
        when(batchFlowRecordMapper.selectCount(any())).thenReturn(0L);
        when(batchNumberMapper.selectById(1L)).thenReturn(existing);
        when(batchNumberMapper.updateById(any(BatchNumber.class))).thenReturn(1);

        boolean applied = service.applyOutbound(entry(BatchLedgerService.FLOW_OUT, new BigDecimal("4")));

        assertTrue(applied);
        assertEquals(0, new BigDecimal("6").compareTo(existing.getAvailableQuantity()));
        ArgumentCaptor<BatchFlowRecord> flowCaptor = ArgumentCaptor.forClass(BatchFlowRecord.class);
        verify(batchFlowRecordMapper).insert(flowCaptor.capture());
        assertEquals(BatchLedgerService.FLOW_OUT, flowCaptor.getValue().getFlowType());
        assertEquals(0, new BigDecimal("-4").compareTo(flowCaptor.getValue().getQuantityChange()));
    }

    // ── 跳过规则 ───────────────────────────────────────────────────────

    @Test
    @DisplayName("未开启批次特性的商品：静默跳过，不碰批次表")
    void skipsProductWithoutBatchFeature() {
        Product product = new Product();
        product.setId(10L);
        product.setIsBatchManaged(0);
        product.setIsBatchExpiryManaged(0);
        when(productMapper.selectById(10L)).thenReturn(product);

        assertFalse(service.applyInbound(entry(BatchLedgerService.FLOW_IN, BigDecimal.ONE)));
        verifyNoInteractions(batchNumberMapper, batchFlowRecordMapper);
    }

    @Test
    @DisplayName("批次号为空：静默跳过，不查商品也无需报错")
    void skipsBlankBatchNo() {
        BatchLedgerService.Entry entry = new BatchLedgerService.Entry(
                10L, 20L, null, "  ", BigDecimal.ONE,
                null, null, "TEST", 100L, null, "TEST-001", null, null);

        assertFalse(service.applyInbound(entry));
        verifyNoInteractions(productMapper, batchNumberMapper, batchFlowRecordMapper);
    }

    // ── 测试夹具 ───────────────────────────────────────────────────────

    private static Product managedProduct(Long id) {
        Product product = new Product();
        product.setId(id);
        product.setProductCode("P-001");
        product.setProductName("测试商品");
        product.setUnit("瓶");
        product.setShelfLifeDays(365);
        product.setIsBatchManaged(1);
        return product;
    }

    private static BatchNumber existingBatch(BigDecimal available) {
        BatchNumber batch = new BatchNumber();
        batch.setId(1L);
        batch.setBatchNo("LOT-001");
        batch.setProductId(10L);
        batch.setTotalQuantity(available);
        batch.setAvailableQuantity(available);
        batch.setWarehouseId(20L);
        batch.setVersion(0);
        return batch;
    }

    private static BatchLedgerService.Entry entry(String direction, BigDecimal qty) {
        return entry(direction, qty, 1001L);
    }

    private static BatchLedgerService.Entry entry(String direction, BigDecimal qty, Long sourceItemId) {
        return new BatchLedgerService.Entry(
                10L, 20L, null, "LOT-001", qty,
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 6, 1),
                direction, 100L, sourceItemId, "DOC-001", 3L, "tester");
    }

    /** 捕获 MyBatis-Plus 的 Wrapper（泛型写法避免 raw type 告警）。 */
    @SuppressWarnings("unchecked")
    private static <T> ArgumentCaptor<Wrapper<T>> wrapperCaptor() {
        return (ArgumentCaptor<Wrapper<T>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(Wrapper.class);
    }
}
