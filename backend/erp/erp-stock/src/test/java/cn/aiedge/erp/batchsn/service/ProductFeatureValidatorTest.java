package cn.aiedge.erp.batchsn.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.entity.BatchNumber;
import cn.aiedge.erp.batchsn.entity.SerialNumber;
import cn.aiedge.erp.batchsn.mapper.BatchNumberMapper;
import cn.aiedge.erp.batchsn.mapper.SerialNumberMapper;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商品特性校验器单测：批次/效期必填、放行规则、关闭特性守卫。
 *
 * <p>全部 mock mapper，不连真实数据库。</p>
 */
@ExtendWith(MockitoExtension.class)
class ProductFeatureValidatorTest {

    @Mock
    private ProductMapper productMapper;
    @Mock
    private BatchNumberMapper batchNumberMapper;
    @Mock
    private SerialNumberMapper serialNumberMapper;

    @InjectMocks
    private ProductFeatureValidator validator;

    @BeforeAll
    static void initTableInfoCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, BatchNumber.class);
        TableInfoHelper.initTableInfo(assistant, SerialNumber.class);
    }

    // ── 库存变动校验 ────────────────────────────────────────────────

    @Test
    @DisplayName("批次管理：批次号为空时抛业务异常，文案可定位商品与场景")
    void rejectsBlankBatchNo() {
        Product product = batchManagedProduct();

        BusinessException ex = assertThrows(BusinessException.class,
                () -> validator.validateStockMovement(product, "  ", null, null, "采购入库"));

        assertTrue(ex.getMessage().contains("商品「测试商品」启用了批次管理，批次号必填（采购入库）"),
                ex.getMessage());
    }

    @Test
    @DisplayName("保质期管理：生产日期与有效期都为空时抛业务异常")
    void rejectsMissingBothDates() {
        Product product = new Product();
        product.setId(10L);
        product.setProductName("效期商品");
        product.setIsBatchExpiryManaged(1);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> validator.validateStockMovement(product, "LOT-1", null, null, "销售出库"));

        assertTrue(ex.getMessage().contains("生产日期或有效期至少填一个"), ex.getMessage());
        assertTrue(ex.getMessage().contains("销售出库"), ex.getMessage());
    }

    @Test
    @DisplayName("效期：只填生产日期或只填有效期均放行")
    void acceptsOneDate() {
        Product product = new Product();
        product.setId(10L);
        product.setProductName("效期商品");
        product.setIsBatchExpiryManaged(1);

        assertDoesNotThrow(() -> validator.validateStockMovement(
                product, "LOT-1", LocalDate.of(2026, 1, 1), null, "入库"));
        assertDoesNotThrow(() -> validator.validateStockMovement(
                product, "LOT-1", null, LocalDate.of(2027, 1, 1), "入库"));
    }

    @Test
    @DisplayName("放行：开关为 0 / 商品为空 / 商品 id 为空")
    void passesWhenNotManagedOrProductMissing() {
        Product none = new Product();
        none.setId(10L);
        none.setProductName("普通商品");
        none.setIsBatchManaged(0);
        none.setIsBatchExpiryManaged(0);
        none.setIsSerialManaged(0);

        assertDoesNotThrow(() -> validator.validateStockMovement(none, null, null, null, "入库"));
        assertDoesNotThrow(() -> validator.validateStockMovement((Product) null, null, null, null, "入库"));
        assertDoesNotThrow(() -> validator.validateStockMovement((Long) null, null, null, null, "入库"));
        verifyNoInteractions(productMapper);
    }

    @Test
    @DisplayName("放行：商品档案不存在时不阻断业务")
    void passesWhenProductNotFound() {
        when(productMapper.selectById(99L)).thenReturn(null);

        assertDoesNotThrow(() -> validator.validateStockMovement(99L, null, null, null, "出库"));
    }

    @Test
    @DisplayName("序列号：开关为 1 只告警不抛异常（采集尚未接入）")
    void serialManagedOnlyWarns() {
        Product product = new Product();
        product.setId(10L);
        product.setProductName("序列号商品");
        product.setIsSerialManaged(1);

        assertDoesNotThrow(() -> validator.validateStockMovement(product, null, null, null, "入库"));
    }

    @Test
    @DisplayName("预取：按商品 ID 集合一次查询并建立索引")
    void prefetchLoadsProductsInOneQuery() {
        Product product = batchManagedProduct();
        when(productMapper.selectByIds(any())).thenReturn(List.of(product));

        Map<Long, Product> map = validator.prefetch(java.util.Arrays.asList(10L, 10L, null));

        assertEquals(1, map.size());
        assertEquals(product, map.get(10L));
        verify(productMapper).selectByIds(List.of(10L));
    }

    // ── 关闭特性守卫 ────────────────────────────────────────────────

    @Test
    @DisplayName("关闭批次管理：仍有可用批次库存时拒绝，并给出批次数与总可用量")
    void rejectsDisablingBatchWhenStockExists() {
        Product before = new Product();
        before.setId(10L);
        before.setIsBatchManaged(1);
        Product after = new Product();
        after.setId(10L);
        after.setIsBatchManaged(0);

        when(batchNumberMapper.selectCount(any())).thenReturn(2L);
        when(batchNumberMapper.selectList(any())).thenReturn(List.of(
                batchStock(new BigDecimal("3")), batchStock(new BigDecimal("2"))));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> validator.assertCanDisableFeatures(before, after));

        assertTrue(ex.getMessage().contains("该商品还有 2 个批次共 5 件可用库存"), ex.getMessage());
        assertTrue(ex.getMessage().contains("不能关闭批次管理"), ex.getMessage());
    }

    @Test
    @DisplayName("关闭批次管理：没有可用批次库存时放行")
    void allowsDisablingBatchWhenNoStock() {
        Product before = new Product();
        before.setId(10L);
        before.setIsBatchExpiryManaged(1);
        Product after = new Product();
        after.setId(10L);
        after.setIsBatchExpiryManaged(0);

        when(batchNumberMapper.selectCount(any())).thenReturn(0L);

        assertDoesNotThrow(() -> validator.assertCanDisableFeatures(before, after));
        verify(batchNumberMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("关闭序列号管理：仍有 AVAILABLE/IN_USE 序列号时拒绝")
    void rejectsDisablingSerialWhenActiveSnExists() {
        Product before = new Product();
        before.setId(10L);
        before.setIsSerialManaged(1);
        Product after = new Product();
        after.setId(10L);
        after.setIsSerialManaged(0);

        when(serialNumberMapper.selectCount(any())).thenReturn(3L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> validator.assertCanDisableFeatures(before, after));

        assertTrue(ex.getMessage().contains("还有 3 个可用/使用中的序列号"), ex.getMessage());
        assertTrue(ex.getMessage().contains("不能关闭序列号管理"), ex.getMessage());
    }

    @Test
    @DisplayName("开启特性：旧 0 → 新 1 一律允许，不查库存、不回溯")
    void allowsEnablingFeature() {
        Product before = new Product();
        before.setId(10L);
        before.setIsBatchManaged(0);
        before.setIsSerialManaged(0);
        Product after = new Product();
        after.setId(10L);
        after.setIsBatchManaged(1);
        after.setIsSerialManaged(1);

        assertDoesNotThrow(() -> validator.assertCanDisableFeatures(before, after));
        verifyNoInteractions(batchNumberMapper, serialNumberMapper);
    }

    @Test
    @DisplayName("新值未传（null）视为不变：不做关闭校验")
    void ignoresNullNewValue() {
        Product before = new Product();
        before.setId(10L);
        before.setIsBatchManaged(1);
        before.setIsSerialManaged(1);
        Product after = new Product();
        after.setId(10L);

        assertDoesNotThrow(() -> validator.assertCanDisableFeatures(before, after));
        verifyNoInteractions(batchNumberMapper, serialNumberMapper);
    }

    @Test
    @DisplayName("旧记录不存在时不做任何校验")
    void skipsGuardWhenBeforeMissing() {
        Product after = new Product();
        after.setId(10L);
        after.setIsBatchManaged(0);

        assertDoesNotThrow(() -> validator.assertCanDisableFeatures(null, after));
        verifyNoInteractions(batchNumberMapper, serialNumberMapper);
    }

    // ── 夹具 ────────────────────────────────────────────────────────

    private static Product batchManagedProduct() {
        Product product = new Product();
        product.setId(10L);
        product.setProductCode("P-001");
        product.setProductName("测试商品");
        product.setIsBatchManaged(1);
        return product;
    }

    private static BatchNumber batchStock(BigDecimal available) {
        BatchNumber batch = new BatchNumber();
        batch.setAvailableQuantity(available);
        return batch;
    }
}
