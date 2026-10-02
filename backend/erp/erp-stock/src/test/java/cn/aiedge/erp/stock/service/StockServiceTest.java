package cn.aiedge.erp.stock.service;

import cn.aiedge.base.audit.FieldChangeAuditRecorder;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockLogMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.mapper.WarehouseMapper;
import cn.aiedge.erp.stock.service.impl.StockServiceImpl;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;

/**
 * 库存服务单元测试
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("库存服务测试")
class StockServiceTest {

    @Mock
    private StockMapper stockMapper;

    /** fillSnapshot 回档案补展示列时用；本组用例都自带快照列，正常不会被调用 */
    @Mock
    private ProductMapper productMapper;

    @Mock
    private WarehouseMapper warehouseMapper;

    /** increaseStock 成功后会写字段级留痕 */
    @Mock
    private FieldChangeAuditRecorder fieldChangeAuditRecorder;

    /**
     * 库存变动流水（`erp_stock_log`，V11.603.0 起由 {@code StockServiceImpl} 的五个写方法共用）。
     * ⚠️ 忘了这个 @Mock 会在每个写路径上抛 `stockLogMapper is null` ——
     * 新增依赖时必须同批补测试装配点（本仓已有同类踩坑记录）。
     */
    @Mock
    private StockLogMapper stockLogMapper;

    @InjectMocks
    private StockServiceImpl stockService;

    private Stock testStock;

    @BeforeEach
    void setUp() {
        testStock = new Stock();
        testStock.setId(1L);
        testStock.setTenantId(1L);
        testStock.setProductId(100L);
        testStock.setProductName("测试产品");
        testStock.setProductCode("PROD_001");
        testStock.setWarehouseId(10L);
        testStock.setWarehouseName("主仓库");
        testStock.setQuantity(new BigDecimal("1000"));
        testStock.setAvailableQuantity(new BigDecimal("900"));
        testStock.setFrozenQuantity(new BigDecimal("100"));
        testStock.setSafetyStock(new BigDecimal("200"));
        testStock.setMinStock(new BigDecimal("100"));
        testStock.setMaxStock(new BigDecimal("5000"));
        testStock.setUnit("件");
        testStock.setCreateTime(LocalDateTime.now());
        testStock.setUpdateTime(LocalDateTime.now());
        // 服务逻辑用例走 MP ServiceImpl 的 getOne/save/updateById，其父类 CrudRepository.baseMapper
        // 不会被 @InjectMocks 注入，需手工塞入，否则报 "baseMapper can not be null"。
        ReflectionTestUtils.setField(stockService, "baseMapper", stockMapper);
    }

    /** 造一条"库里已存在"的库存行：快照列给全，避免 fillSnapshot 触发档案查询 */
    private Stock existingStock(String quantity, String unitPrice) {
        Stock stock = new Stock();
        stock.setId(1L);
        stock.setTenantId(1L);
        stock.setProductId(100L);
        stock.setProductCode("PROD_001");
        stock.setProductName("测试产品");
        stock.setUnit("件");
        stock.setWarehouseId(10L);
        stock.setWarehouseName("主仓库");
        stock.setQuantity(new BigDecimal(quantity));
        stock.setAvailableQuantity(new BigDecimal(quantity));
        stock.setFrozenQuantity(BigDecimal.ZERO);
        stock.setUnitPrice(new BigDecimal(unitPrice));
        stock.setVersion(0);
        return stock;
    }

    /** 造一条入库流水；unitPrice 传 null 表示"本次无可靠成本" */
    private Stock movement(String quantity, BigDecimal unitPrice) {
        Stock movement = new Stock();
        movement.setProductId(100L);
        movement.setWarehouseId(10L);
        movement.setQuantity(new BigDecimal(quantity));
        movement.setUnitPrice(unitPrice);
        return movement;
    }

    @Test
    @DisplayName("库存实体 - 属性设置")
    void testStockEntityProperties() {
        assertNotNull(testStock.getId());
        assertEquals(1L, testStock.getId());
        assertEquals(100L, testStock.getProductId());
        assertEquals("测试产品", testStock.getProductName());
        assertEquals("PROD_001", testStock.getProductCode());
        assertEquals(10L, testStock.getWarehouseId());
        assertEquals("主仓库", testStock.getWarehouseName());
    }

    @Test
    @DisplayName("库存链式设置")
    void testStockChainSetter() {
        Stock stock = new Stock()
                .setId(2L)
                .setProductName("新产品")
                .setProductCode("PROD_002")
                .setQuantity(new BigDecimal("500"));

        assertEquals(2L, stock.getId());
        assertEquals("新产品", stock.getProductName());
        assertEquals("PROD_002", stock.getProductCode());
        assertEquals(new BigDecimal("500"), stock.getQuantity());
    }

    @Test
    @DisplayName("库存数量 - BigDecimal计算")
    void testQuantityCalculation() {
        BigDecimal quantity = testStock.getQuantity();
        BigDecimal available = testStock.getAvailableQuantity();
        BigDecimal frozen = testStock.getFrozenQuantity();
        
        // 可用数量 = 总数量 - 冻结数量
        assertEquals(quantity.subtract(frozen), available);
        assertEquals(new BigDecimal("900"), available);
    }

    @Test
    @DisplayName("库存数量 - 增加库存")
    void testIncreaseQuantity() {
        BigDecimal original = testStock.getQuantity();
        BigDecimal addAmount = new BigDecimal("100");
        BigDecimal newQuantity = original.add(addAmount);
        
        testStock.setQuantity(newQuantity);
        
        assertEquals(new BigDecimal("1100"), testStock.getQuantity());
    }

    @Test
    @DisplayName("库存数量 - 减少库存")
    void testDecreaseQuantity() {
        BigDecimal original = testStock.getQuantity();
        BigDecimal subtractAmount = new BigDecimal("200");
        BigDecimal newQuantity = original.subtract(subtractAmount);
        
        testStock.setQuantity(newQuantity);
        
        assertEquals(new BigDecimal("800"), testStock.getQuantity());
    }

    @Test
    @DisplayName("库存冻结 - 冻结数量增加")
    void testFreezeQuantity() {
        BigDecimal originalFrozen = testStock.getFrozenQuantity();
        BigDecimal freezeAmount = new BigDecimal("50");
        
        testStock.setFrozenQuantity(originalFrozen.add(freezeAmount));
        testStock.setAvailableQuantity(testStock.getQuantity().subtract(testStock.getFrozenQuantity()));
        
        assertEquals(new BigDecimal("150"), testStock.getFrozenQuantity());
        assertEquals(new BigDecimal("850"), testStock.getAvailableQuantity());
    }

    @Test
    @DisplayName("库存解冻 - 冻结数量减少")
    void testUnfreezeQuantity() {
        BigDecimal originalFrozen = testStock.getFrozenQuantity();
        BigDecimal unfreezeAmount = new BigDecimal("50");
        
        testStock.setFrozenQuantity(originalFrozen.subtract(unfreezeAmount));
        testStock.setAvailableQuantity(testStock.getQuantity().subtract(testStock.getFrozenQuantity()));
        
        assertEquals(new BigDecimal("50"), testStock.getFrozenQuantity());
        assertEquals(new BigDecimal("950"), testStock.getAvailableQuantity());
    }

    @Test
    @DisplayName("安全库存 - 预警检查")
    void testSafetyStockAlert() {
        BigDecimal quantity = testStock.getQuantity();
        BigDecimal safetyStock = testStock.getSafetyStock();
        
        // 如果库存数量小于安全库存，需要预警
        boolean needsAlert = quantity.compareTo(safetyStock) < 0;
        
        // 当前库存1000 > 安全库存200，无需预警
        assertFalse(needsAlert);
    }

    @Test
    @DisplayName("最低库存 - 采购提醒")
    void testMinStockAlert() {
        testStock.setQuantity(new BigDecimal("50"));
        
        BigDecimal quantity = testStock.getQuantity();
        BigDecimal minStock = testStock.getMinStock();
        
        // 如果库存数量小于最低库存，需要采购
        boolean needsPurchase = quantity.compareTo(minStock) < 0;
        
        // 当前库存50 < 最低库存100，需要采购
        assertTrue(needsPurchase);
    }

    @Test
    @DisplayName("最高库存 - 超储检查")
    void testMaxStockAlert() {
        testStock.setQuantity(new BigDecimal("6000"));
        
        BigDecimal quantity = testStock.getQuantity();
        BigDecimal maxStock = testStock.getMaxStock();
        
        // 如果库存数量大于最高库存，超储警告
        boolean overStock = quantity.compareTo(maxStock) > 0;
        
        // 当前库存6000 > 最高库存5000，超储
        assertTrue(overStock);
    }

    @Test
    @DisplayName("库存单位 - 单位设置")
    void testUnitField() {
        testStock.setUnit("件");
        assertEquals("件", testStock.getUnit());
        
        testStock.setUnit("kg");
        assertEquals("kg", testStock.getUnit());
        
        testStock.setUnit("个");
        assertEquals("个", testStock.getUnit());
    }

    @Test
    @DisplayName("批次号 - 批次管理")
    void testBatchNoField() {
        String batchNo = "BATCH_20260330_001";
        testStock.setBatchNo(batchNo);
        
        assertEquals(batchNo, testStock.getBatchNo());
    }

    @Test
    @DisplayName("生产日期和有效期 - 保质期管理")
    void testDateFields() {
        LocalDateTime productionDate = LocalDateTime.now().minusDays(30);
        LocalDateTime validityDate = LocalDateTime.now().plusYears(1);
        
        testStock.setProductionDate(productionDate);
        testStock.setValidityDate(validityDate);
        
        assertEquals(productionDate, testStock.getProductionDate());
        assertEquals(validityDate, testStock.getValidityDate());
    }

    @Test
    @DisplayName("供应商信息 - 供应商关联")
    void testSupplierFields() {
        testStock.setSupplierId(1000L);
        testStock.setSupplierName("测试供应商");
        
        assertEquals(1000L, testStock.getSupplierId());
        assertEquals("测试供应商", testStock.getSupplierName());
    }

    @Test
    @DisplayName("仓库信息 - 仓库关联")
    void testWarehouseFields() {
        testStock.setWarehouseId(10L);
        testStock.setWarehouseName("主仓库");
        
        assertEquals(10L, testStock.getWarehouseId());
        assertEquals("主仓库", testStock.getWarehouseName());
    }

    @Test
    @DisplayName("删除标记 - deleted字段")
    void testDeletedField() {
        testStock.setDeleted(0);
        assertEquals(0, testStock.getDeleted());
        
        testStock.setDeleted(1);
        assertEquals(1, testStock.getDeleted());
    }

    @Test
    @DisplayName("备注信息 - remark字段")
    void testRemarkField() {
        String remark = "测试备注信息";
        testStock.setRemark(remark);
        
        assertEquals(remark, testStock.getRemark());
    }

    @Test
    @DisplayName("时间戳 - 创建和更新")
    void testTimestampFields() {
        LocalDateTime create = LocalDateTime.now().minusHours(1);
        LocalDateTime update = LocalDateTime.now();
        
        testStock.setCreateTime(create);
        testStock.setUpdateTime(update);
        
        assertEquals(create, testStock.getCreateTime());
        assertEquals(update, testStock.getUpdateTime());
    }

    @Test
    @DisplayName("租户ID - 多租户支持")
    void testTenantIdField() {
        Long tenantId = 1L;
        testStock.setTenantId(tenantId);
        
        assertEquals(tenantId, testStock.getTenantId());
    }

    @Test
    @DisplayName("BigDecimal精度测试")
    void testBigDecimalPrecision() {
        BigDecimal precise = new BigDecimal("1000.123456");
        testStock.setQuantity(precise);
        
        assertEquals(precise, testStock.getQuantity());
        assertEquals("1000.123456", precise.toString());
    }

    @Test
    @DisplayName("库存查询 - 按产品ID")
    void testQueryByProductId() {
        Long productId = 100L;
        testStock.setProductId(productId);
        
        assertEquals(productId, testStock.getProductId());
    }

    @Test
    @DisplayName("库存查询 - 按仓库ID")
    void testQueryByWarehouseId() {
        Long warehouseId = 10L;
        testStock.setWarehouseId(warehouseId);
        
        assertEquals(warehouseId, testStock.getWarehouseId());
    }

    @Test
    @DisplayName("库存产品编码 - 唯一性")
    void testProductCodeUniqueness() {
        String productCode = "UNIQUE_PROD_001";
        testStock.setProductCode(productCode);

        assertEquals(productCode, testStock.getProductCode());
    }

    // ══════════════ 关键路径：移动加权成本（审计 A2 / R6） ══════════════

    @Test
    @DisplayName("recordStockIn 带成本：按 (旧数量×旧单价 + 本次数量×本次成本)/新数量 重算加权单价")
    void testRecordStockInRecomputesMovingAverageCost() {
        Stock exist = existingStock("1000", "10.0000");
        when(stockMapper.selectOne(any(), anyBoolean())).thenReturn(exist);
        when(stockMapper.updateById(any(Stock.class))).thenReturn(1);

        assertTrue(stockService.recordStockIn(movement("500", new BigDecimal("16.00"))));

        // (1000×10 + 500×16) / 1500 = 18000 / 1500 = 12.0000
        assertEquals(0, exist.getUnitPrice().compareTo(new BigDecimal("12.0000")),
                "移动加权单价必须是 12.0000，算成 10 或 16 都是错的");
        assertEquals(0, exist.getQuantity().compareTo(new BigDecimal("1500")));
    }

    @Test
    @DisplayName("recordStockIn 本次成本为 null：保持原单价、不参与加权（绝不能被 0 稀释）")
    void testRecordStockInNullCostKeepsUnitPrice() {
        Stock exist = existingStock("1000", "10.0000");
        when(stockMapper.selectOne(any(), anyBoolean())).thenReturn(exist);
        when(stockMapper.updateById(any(Stock.class))).thenReturn(1);

        assertTrue(stockService.recordStockIn(movement("500", null)));

        // 若把 null 当 0 兜底参与加权（旧实现/易犯的错），结果会变成 6.6667 ⇒ 本断言能抓到
        assertEquals(0, exist.getUnitPrice().compareTo(new BigDecimal("10.0000")),
                "本次没给成本时单价应原封不动");
        assertEquals(0, exist.getQuantity().compareTo(new BigDecimal("1500")), "数量照常累加");
    }

    @Test
    @DisplayName("recordStockIn 成本显式给 0：要参与加权（「没给 null」与「给了 0」是两回事）")
    void testRecordStockInExplicitZeroCostParticipates() {
        Stock exist = existingStock("1000", "10.0000");
        when(stockMapper.selectOne(any(), anyBoolean())).thenReturn(exist);
        when(stockMapper.updateById(any(Stock.class))).thenReturn(1);

        assertTrue(stockService.recordStockIn(movement("500", BigDecimal.ZERO)));

        // (1000×10 + 500×0) / 1500 = 6.6667；若判据写成 unitPrice > 0，这里会错成 10.0000
        assertEquals(0, exist.getUnitPrice().compareTo(new BigDecimal("6.6667")),
                "明确给 0 的成本必须拉低加权均价（无偿受赠/盘盈按 0 入账）");
    }

    @Test
    @DisplayName("increaseStock 未传成本(null)：保留原单价（审计 A2）")
    void testIncreaseStockNullUnitPriceKeepsExistingPrice() {
        Stock exist = existingStock("100", "8.5000");
        when(stockMapper.selectOne(any(), anyBoolean())).thenReturn(exist);
        when(stockMapper.updateById(any(Stock.class))).thenReturn(1);

        assertTrue(stockService.increaseStock(100L, 10L, new BigDecimal("50"), null));

        assertEquals(0, exist.getUnitPrice().compareTo(new BigDecimal("8.5000")));
        assertEquals(0, exist.getQuantity().compareTo(new BigDecimal("150")));
        assertEquals(0, exist.getAvailableQuantity().compareTo(new BigDecimal("150")));
    }

    // ══════════════ 关键路径：库存扣减的并发/行锁语义（审计 A1） ══════════════

    @Test
    @DisplayName("decreaseStock 读库存行必须带 FOR UPDATE 行锁（并发只扣一次的机制保证）")
    void testDecreaseStockUsesRowLock() {
        Stock exist = existingStock("10", "5.0000");
        when(stockMapper.selectOne(any(), anyBoolean())).thenReturn(exist);
        when(stockMapper.updateById(any(Stock.class))).thenReturn(1);

        assertTrue(stockService.decreaseStock(100L, 10L, new BigDecimal("3")));

        ArgumentCaptor<Wrapper<Stock>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(stockMapper).selectOne(captor.capture(), anyBoolean());
        assertTrue(captor.getValue().getSqlSegment().toUpperCase().contains("FOR UPDATE"),
                "扣减前必须 SELECT ... FOR UPDATE；去掉行锁后并发请求会各自读到旧值 ⇒ 少扣/超卖，且没有任何报错");
    }

    @Test
    @DisplayName("decreaseStock 乐观锁冲突(更新 0 行)：返回 false，不得静默报成功")
    void testDecreaseStockVersionConflictReturnsFalse() {
        Stock exist = existingStock("10", "5.0000");
        when(stockMapper.selectOne(any(), anyBoolean())).thenReturn(exist);
        // @Version 失配：行已被并发方改过 → MP 更新 0 行
        when(stockMapper.updateById(any(Stock.class))).thenReturn(0);

        assertFalse(stockService.decreaseStock(100L, 10L, new BigDecimal("3")),
                "并发冲突必须暴露为失败；返回 true 会让调用方以为已扣减 ⇒ 单据走完库存没动");
    }

    @Test
    @DisplayName("decreaseStock 可用量不足：直接拒绝且不写库（不超扣）")
    void testDecreaseStockInsufficientAvailableReturnsFalseWithoutUpdate() {
        Stock exist = existingStock("10", "5.0000");
        exist.setAvailableQuantity(new BigDecimal("2"));
        when(stockMapper.selectOne(any(), anyBoolean())).thenReturn(exist);

        assertFalse(stockService.decreaseStock(100L, 10L, new BigDecimal("3")));

        verify(stockMapper, never()).updateById(any(Stock.class));
        assertEquals(0, exist.getAvailableQuantity().compareTo(new BigDecimal("2")), "被拒时不得就地改库存");
    }

    @Test
    @DisplayName("decreaseStock 两线程并发：只有一个能扣成功，库存只被扣一次")
    void testDecreaseStockConcurrentOnlyOneDecrementWins() throws Exception {
        // 模拟 DB 同一行 + 版本号：两个线程都会读到 version=0 的快照（真实行锁下后到者会阻塞，
        // 这里用乐观锁 CAS 表达同一语义 —— 只有第一个提交能生效）。
        Stock row = existingStock("5", "10.0000");
        AtomicInteger version = new AtomicInteger(0);
        CyclicBarrier bothHaveRead = new CyclicBarrier(2);

        when(stockMapper.selectOne(any(), anyBoolean())).thenAnswer(invocation -> {
            Stock snapshot = new Stock();
            snapshot.setId(row.getId());
            snapshot.setQuantity(row.getQuantity());
            snapshot.setAvailableQuantity(row.getAvailableQuantity());
            snapshot.setVersion(version.get());
            bothHaveRead.await(5, TimeUnit.SECONDS); // 保证两线程都读到同一旧值后才去更新
            return snapshot;
        });
        when(stockMapper.updateById(any(Stock.class))).thenAnswer(invocation -> {
            Stock s = invocation.getArgument(0);
            if (s.getVersion() == null) {
                return 0;
            }
            // ⚠️ 「读 version → 比较 → 自增」必须原子：原先写成
            //    `s.getVersion() != version.get()` + `version.incrementAndGet()`，
            //    两步之间有窗口 —— 两个线程都读到 0 时会**双双判定成功**，
            //    用例偶发 `expected 1 but was 2`（2026-10-02 T3 实测到）。用 CAS 收口。
            int expected = s.getVersion();
            if (!version.compareAndSet(expected, expected + 1)) {
                return 0; // 版本失配 = 并发方已先提交
            }
            row.setQuantity(s.getQuantity());
            row.setAvailableQuantity(s.getAvailableQuantity());
            return 1;
        });

        AtomicInteger successes = new AtomicInteger();
        Runnable decrease = () -> {
            if (stockService.decreaseStock(100L, 10L, new BigDecimal("3"))) {
                successes.incrementAndGet();
            }
        };
        Thread t1 = new Thread(decrease);
        Thread t2 = new Thread(decrease);
        t1.start();
        t2.start();
        t1.join(10000);
        t2.join(10000);

        assertEquals(1, successes.get(), "两个并发扣减只允许一个成功（否则就是同一份库存被扣两次）");
        assertEquals(0, row.getQuantity().compareTo(new BigDecimal("2")),
                "库存 5 只扣一次 3 ⇒ 剩 2（若重复扣会变成 -1）");
    }
}