package cn.aiedge.erp.stock.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.stock.dto.StockTransferCreateDTO;
import cn.aiedge.erp.stock.dto.StockTransferItemDTO;
import cn.aiedge.erp.stock.entity.StockTransfer;
import cn.aiedge.erp.stock.entity.StockTransferItem;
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
}
