package cn.aiedge.erp.batchsn.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.entity.SerialFlowRecord;
import cn.aiedge.erp.batchsn.entity.SerialNumber;
import cn.aiedge.erp.batchsn.mapper.BatchNumberMapper;
import cn.aiedge.erp.batchsn.mapper.SerialFlowRecordMapper;
import cn.aiedge.erp.batchsn.mapper.SerialNumberMapper;
import cn.aiedge.erp.batchsn.service.SerialCaptureCommand;
import cn.aiedge.erp.stock.entity.Product;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 序列号采集单测：全部 mock mapper，不连真实数据库。
 *
 * <p>覆盖入库新建、幂等重投、重复号拒绝、出库状态不符、数量不一致、
 * 未启用商品放行，以及出库核销的正常路径。</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("序列号采集服务测试")
class SerialCaptureServiceImplTest {

    @Mock
    private SerialNumberMapper serialNumberMapper;

    @Mock
    private SerialFlowRecordMapper serialFlowRecordMapper;

    @Mock
    private BatchNumberMapper batchNumberMapper;

    @InjectMocks
    private SerialCaptureServiceImpl serialCaptureService;

    @Test
    @DisplayName("采购入库 - 逐号新建序列号并写 IN 流水")
    void testCaptureInboundCreatesSerials() {
        when(serialNumberMapper.selectBySerialNo("SN-A")).thenReturn(null);
        when(serialNumberMapper.selectBySerialNo("SN-B")).thenReturn(null);

        serialCaptureService.captureInbound(inboundCommand("采购入库", 2, List.of("SN-A", "SN-B")));

        ArgumentCaptor<SerialNumber> serialCaptor = ArgumentCaptor.forClass(SerialNumber.class);
        verify(serialNumberMapper, times(2)).insert(serialCaptor.capture());
        for (SerialNumber serial : serialCaptor.getAllValues()) {
            assertEquals("AVAILABLE", serial.getSnStatus());
            assertEquals("WAREHOUSE", serial.getSnStage());
            assertEquals(Long.valueOf(100L), serial.getProductId());
            assertEquals("P-A", serial.getProductCode());
            assertEquals(Long.valueOf(8L), serial.getWarehouseId());
            assertEquals("PURCHASE_INBOUND", serial.getSourceType());
            assertEquals(Long.valueOf(30L), serial.getSourceId());
            assertEquals(Long.valueOf(40L), serial.getSourceItemId());
            assertEquals(Long.valueOf(7L), serial.getPurchaseOrderId());
            assertEquals("PO-7", serial.getPurchaseOrderNo());
        }

        ArgumentCaptor<SerialFlowRecord> flowCaptor = ArgumentCaptor.forClass(SerialFlowRecord.class);
        verify(serialFlowRecordMapper, times(2)).insert(flowCaptor.capture());
        for (SerialFlowRecord flow : flowCaptor.getAllValues()) {
            assertEquals("IN", flow.getFlowType());
            assertEquals("AVAILABLE", flow.getToStatus());
            assertEquals("WAREHOUSE", flow.getToStage());
            // flow_id 统一取来源明细行 ID（没有明细行时才退化为单据 ID），便于按行追溯。
            assertEquals(Long.valueOf(40L), flow.getFlowId());
            assertEquals("RK-30", flow.getFlowNo());
        }
    }

    @Test
    @DisplayName("采购入库 - 同一来源明细重复过账幂等跳过")
    void testCaptureInboundIdempotent() {
        SerialNumber existing = new SerialNumber();
        existing.setSerialNo("SN-A");
        existing.setSnStatus("AVAILABLE");
        existing.setSourceType("PURCHASE_INBOUND");
        existing.setSourceId(30L);
        existing.setSourceItemId(40L);
        when(serialNumberMapper.selectBySerialNo("SN-A")).thenReturn(existing);

        serialCaptureService.captureInbound(inboundCommand("采购入库", 1, List.of("SN-A")));

        verify(serialNumberMapper, never()).insert(any(SerialNumber.class));
        verify(serialFlowRecordMapper, never()).insert(any(SerialFlowRecord.class));
    }

    @Test
    @DisplayName("采购入库 - 已存在且来源不同时拒绝")
    void testCaptureInboundRejectsExistingSerial() {
        SerialNumber existing = new SerialNumber();
        existing.setSerialNo("SN-A");
        existing.setSnStatus("AVAILABLE");
        existing.setSourceItemId(99L);
        existing.setSourceType("SALE_OUTBOUND");
        when(serialNumberMapper.selectBySerialNo("SN-A")).thenReturn(existing);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> serialCaptureService.captureInbound(
                        inboundCommand("采购入库", 1, List.of("SN-A"))));

        assertTrue(ex.getMessage().contains("已存在"));
        verify(serialNumberMapper, never()).insert(any(SerialNumber.class));
    }

    @Test
    @DisplayName("销售出库 - 序列号状态不是 AVAILABLE 时拒绝")
    void testCaptureOutboundRejectsUnavailableSerial() {
        SerialNumber existing = new SerialNumber();
        existing.setSerialNo("SN-A");
        existing.setSnStatus("IN_USE");
        existing.setSourceItemId(99L);
        when(serialNumberMapper.selectBySerialNo("SN-A")).thenReturn(existing);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> serialCaptureService.captureOutbound(
                        outboundCommand(1, List.of("SN-A"))));

        assertTrue(ex.getMessage().contains("不能出库"));
        verify(serialNumberMapper, never()).updateById(any(SerialNumber.class));
    }

    @Test
    @DisplayName("数量与序列号数不一致时拒绝")
    void testQuantityMismatchRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> serialCaptureService.captureInbound(
                        inboundCommand("采购入库", 2, List.of("SN-A"))));

        assertTrue(ex.getMessage().contains("数量不一致"));
        verifyNoInteractions(serialNumberMapper, serialFlowRecordMapper, batchNumberMapper);
    }

    @Test
    @DisplayName("序列号商品未传序列号时拒绝")
    void testSerialNosRequiredForManagedProduct() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> serialCaptureService.captureInbound(
                        inboundCommand("采购入库", 1, List.of())));

        assertTrue(ex.getMessage().contains("序列号必填"));
        verifyNoInteractions(serialNumberMapper, serialFlowRecordMapper, batchNumberMapper);
    }

    @Test
    @DisplayName("销售出库 - 同一来源明细重复过账幂等跳过")
    void testCaptureOutboundIdempotent() {
        SerialNumber existing = new SerialNumber();
        existing.setSerialNo("SN-A");
        existing.setSnStatus("IN_USE");
        existing.setSourceType("SALE_OUTBOUND");
        existing.setSourceId(45L);
        existing.setSourceItemId(50L);
        when(serialNumberMapper.selectBySerialNo("SN-A")).thenReturn(existing);

        serialCaptureService.captureOutbound(outboundCommand(1, List.of("SN-A")));

        verify(serialNumberMapper, never()).updateById(any(SerialNumber.class));
        verify(serialFlowRecordMapper, never()).insert(any(SerialFlowRecord.class));
    }

    @Test
    @DisplayName("未启用序列号管理的商品直接放行")
    void testUnmanagedProductPassesThrough() {
        SerialCaptureCommand command = inboundCommand("采购入库", 5, List.of());
        command.getProduct().setIsSerialManaged(0);

        serialCaptureService.captureInbound(command);

        verifyNoInteractions(serialNumberMapper, serialFlowRecordMapper, batchNumberMapper);
    }

    @Test
    @DisplayName("销售出库 - 核销为 IN_USE / EOF_CUSTOMER 并写 OUT 流水")
    void testCaptureOutboundMarksSold() {
        SerialNumber existing = new SerialNumber();
        existing.setId(11L);
        existing.setSerialNo("SN-A");
        existing.setProductId(100L);
        existing.setProductCode("P-A");
        existing.setProductName("测试商品");
        existing.setSnStatus("AVAILABLE");
        existing.setSnStage("WAREHOUSE");
        existing.setWarehouseId(8L);
        existing.setCurrentLocation("WH-8");
        when(serialNumberMapper.selectBySerialNo("SN-A")).thenReturn(existing);

        serialCaptureService.captureOutbound(outboundCommand(1, List.of("SN-A")));

        assertEquals("IN_USE", existing.getSnStatus());
        assertEquals("EOF_CUSTOMER", existing.getSnStage());
        assertEquals(Long.valueOf(60L), existing.getSaleOrderId());
        assertEquals("SO-60", existing.getSaleOrderNo());
        assertEquals("SALE_OUTBOUND", existing.getSourceType());
        assertEquals(Long.valueOf(50L), existing.getSourceItemId());
        verify(serialNumberMapper).updateById(existing);

        ArgumentCaptor<SerialFlowRecord> flowCaptor = ArgumentCaptor.forClass(SerialFlowRecord.class);
        verify(serialFlowRecordMapper).insert(flowCaptor.capture());
        SerialFlowRecord flow = flowCaptor.getValue();
        assertEquals("OUT", flow.getFlowType());
        assertEquals("AVAILABLE", flow.getFromStatus());
        assertEquals("IN_USE", flow.getToStatus());
        assertEquals("WAREHOUSE", flow.getFromStage());
        assertEquals("EOF_CUSTOMER", flow.getToStage());
        assertEquals("WH-8", flow.getFromLocation());
        assertEquals(Long.valueOf(50L), flow.getFlowId());
    }

    /** 入库命令：数量 + 序列号 + 来源/仓库/采购订单。 */
    private SerialCaptureCommand inboundCommand(String scene, int quantity, List<String> serialNos) {
        return new SerialCaptureCommand()
                .setProduct(serialProduct())
                .setQuantity(new BigDecimal(quantity))
                .setSerialNos(serialNos)
                .setScene(scene)
                .setSourceType("PURCHASE_INBOUND")
                .setSourceId(30L)
                .setSourceItemId(40L)
                .setSourceNo("RK-30")
                .setWarehouseId(8L)
                .setWarehouseName("WH-8")
                .setLocationId(9L)
                .setLocationName("WH-8-A")
                .setPurchaseOrderId(7L)
                .setPurchaseOrderNo("PO-7")
                .setOperatorId("1")
                .setOperatorName("tester");
    }

    /** 出库命令：数量 + 序列号 + 来源/仓库/销售订单。 */
    private SerialCaptureCommand outboundCommand(int quantity, List<String> serialNos) {
        return new SerialCaptureCommand()
                .setProduct(serialProduct())
                .setQuantity(new BigDecimal(quantity))
                .setSerialNos(serialNos)
                .setScene("销售出库")
                .setSourceType("SALE_OUTBOUND")
                .setSourceId(45L)
                .setSourceItemId(50L)
                .setSourceNo("CK-45")
                .setWarehouseId(8L)
                .setWarehouseName("WH-8")
                .setLocationId(9L)
                .setLocationName("WH-8-A")
                .setSaleOrderId(60L)
                .setSaleOrderNo("SO-60")
                .setOperatorId("1")
                .setOperatorName("tester");
    }

    private Product serialProduct() {
        return new Product()
                .setId(100L)
                .setProductCode("P-A")
                .setProductName("测试商品")
                .setSpec("SPEC-A")
                .setIsSerialManaged(1);
    }
}
