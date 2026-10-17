package cn.aiedge.erp.batchsn.service.impl;

import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.erp.batchsn.entity.SerialFlowRecord;
import cn.aiedge.erp.batchsn.entity.SerialNumber;
import cn.aiedge.erp.batchsn.mapper.SerialFlowRecordMapper;
import cn.aiedge.erp.batchsn.mapper.SerialNumberMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 序列号服务单测：只用 mock，不连真实数据库。
 *
 * <p>重点覆盖两类回归：
 * ① 查询方法必须真正委托到 Mapper（此前 Mapper 无 SQL，调用即 BindingException）；
 * ② 状态流转必须同步落一条 {@code serial_flow_record}，且 from/to 取值正确。</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("序列号服务测试")
class SerialNumberServiceImplTest {

    @Mock
    private SerialNumberMapper serialNumberMapper;

    @Mock
    private SerialFlowRecordMapper serialFlowRecordMapper;

    @Mock
    private BizNumberGeneratorService bizNumberGeneratorService;

    @InjectMocks
    private SerialNumberServiceImpl serialNumberService;

    @Test
    @DisplayName("按序列号查询 - 委托 mapper")
    void testGetSerialByNo() {
        SerialNumber expected = new SerialNumber();
        expected.setSerialNo("SN20261016001");
        when(serialNumberMapper.selectBySerialNo("SN20261016001")).thenReturn(expected);

        SerialNumber actual = serialNumberService.getSerialByNo("SN20261016001");

        assertSame(expected, actual);
        verify(serialNumberMapper).selectBySerialNo("SN20261016001");
    }

    @Test
    @DisplayName("序列号是否存在 - 有/无两条分支")
    void testSerialNoExists() {
        when(serialNumberMapper.selectBySerialNo("SN-EXIST")).thenReturn(new SerialNumber());
        when(serialNumberMapper.selectBySerialNo("SN-MISSING")).thenReturn(null);

        assertTrue(serialNumberService.serialNoExists("SN-EXIST"));
        assertFalse(serialNumberService.serialNoExists("SN-MISSING"));
    }

    @Test
    @DisplayName("质保临期查询 - 透传预警天数与当前时间")
    void testGetWarrantyExpiring() {
        SerialNumber expected = new SerialNumber();
        when(serialNumberMapper.selectWarrantyExpiring(eq(15), any(Date.class)))
                .thenReturn(List.of(expected));

        List<SerialNumber> actual = serialNumberService.getWarrantyExpiring(15);

        assertEquals(1, actual.size());
        assertSame(expected, actual.get(0));
        verify(serialNumberMapper).selectWarrantyExpiring(eq(15), any(Date.class));
    }

    @Test
    @DisplayName("质保已过期查询 - 委托 mapper")
    void testGetWarrantyExpired() {
        SerialNumber expected = new SerialNumber();
        when(serialNumberMapper.selectWarrantyExpired(any(Date.class)))
                .thenReturn(List.of(expected));

        List<SerialNumber> actual = serialNumberService.getWarrantyExpired();

        assertEquals(1, actual.size());
        verify(serialNumberMapper).selectWarrantyExpired(any(Date.class));
    }

    @Test
    @DisplayName("完整流转历史 - 返回流转记录而不是 null")
    void testGetFullHistory() {
        SerialFlowRecord record = new SerialFlowRecord();
        record.setSerialId(7L);
        record.setFlowType("INBOUND");
        when(serialFlowRecordMapper.selectBySerialId(7L)).thenReturn(List.of(record));

        List<SerialFlowRecord> actual = serialNumberService.getFullHistory(7L);

        assertEquals(1, actual.size());
        assertEquals("INBOUND", actual.get(0).getFlowType());
        verify(serialFlowRecordMapper).selectBySerialId(7L);
    }

    @Test
    @DisplayName("维修历史 - 委托 mapper 的维修记录查询")
    void testGetMaintenanceHistory() {
        SerialFlowRecord record = new SerialFlowRecord();
        record.setFlowType("MAINTAIN");
        when(serialFlowRecordMapper.selectMaintenanceRecords(7L)).thenReturn(List.of(record));

        List<SerialFlowRecord> actual = serialNumberService.getMaintenanceHistory(7L);

        assertEquals(1, actual.size());
        assertEquals("MAINTAIN", actual.get(0).getFlowType());
        verify(serialFlowRecordMapper).selectMaintenanceRecords(7L);
    }

    @Test
    @DisplayName("批量改状态 - 空 ID 列表直接返回 0，不碰数据库")
    void testUpdateSerialStatusWithEmptyIds() {
        int rows = serialNumberService.updateSerialStatus(List.of(), "IN_USE", "EOF_CUSTOMER", "9");

        assertEquals(0, rows);
        verifyNoInteractions(serialNumberMapper, serialFlowRecordMapper);
    }

    @Test
    @DisplayName("批量改状态 - 非空列表委托 mapper 并返回影响行数")
    void testUpdateSerialStatus() {
        List<Long> ids = List.of(1L, 2L);
        when(serialNumberMapper.updateSerialStatus(ids, "SCRAP", "SCRAPPED", "9")).thenReturn(2);

        int rows = serialNumberService.updateSerialStatus(ids, "SCRAP", "SCRAPPED", "9");

        assertEquals(2, rows);
        verify(serialNumberMapper).updateSerialStatus(ids, "SCRAP", "SCRAPPED", "9");
    }

    @Test
    @DisplayName("单条状态更新 - 同步写一条 STATUS_CHANGE 流转记录")
    void testUpdateStatusWritesFlowRecord() {
        SerialNumber existing = new SerialNumber();
        existing.setId(5L);
        existing.setSerialNo("SN20261016005");
        existing.setSnStatus("AVAILABLE");
        existing.setSnStage("WAREHOUSE");
        existing.setCurrentLocation("A-01");
        when(serialNumberMapper.selectById(5L)).thenReturn(existing);
        when(serialNumberMapper.updateById(any(SerialNumber.class))).thenReturn(1);

        SerialNumber result = serialNumberService.updateStatus(5L, "IN_USE", "EOF_CUSTOMER");

        assertEquals("IN_USE", result.getSnStatus());
        assertEquals("EOF_CUSTOMER", result.getSnStage());
        verify(serialNumberMapper).updateById(existing);

        ArgumentCaptor<SerialFlowRecord> captor = ArgumentCaptor.forClass(SerialFlowRecord.class);
        verify(serialFlowRecordMapper).insert(captor.capture());
        SerialFlowRecord flow = captor.getValue();
        assertEquals(5L, flow.getSerialId());
        assertEquals("SN20261016005", flow.getSerialNo());
        assertEquals("STATUS_CHANGE", flow.getFlowType());
        assertEquals("AVAILABLE", flow.getFromStatus());
        assertEquals("IN_USE", flow.getToStatus());
        assertEquals("WAREHOUSE", flow.getFromStage());
        assertEquals("EOF_CUSTOMER", flow.getToStage());
        assertNotNull(flow.getCreatedAt());
    }

    @Test
    @DisplayName("单条状态更新 - stage 为空时保留原阶段")
    void testUpdateStatusKeepsStageWhenNull() {
        SerialNumber existing = new SerialNumber();
        existing.setId(6L);
        existing.setSerialNo("SN20261016006");
        existing.setSnStatus("AVAILABLE");
        existing.setSnStage("WAREHOUSE");
        when(serialNumberMapper.selectById(6L)).thenReturn(existing);
        when(serialNumberMapper.updateById(any(SerialNumber.class))).thenReturn(1);

        SerialNumber result = serialNumberService.updateStatus(6L, "MAINTAINED", null);

        assertEquals("MAINTAINED", result.getSnStatus());
        assertEquals("WAREHOUSE", result.getSnStage());

        ArgumentCaptor<SerialFlowRecord> captor = ArgumentCaptor.forClass(SerialFlowRecord.class);
        verify(serialFlowRecordMapper).insert(captor.capture());
        assertEquals("WAREHOUSE", captor.getValue().getToStage());
    }

    @Test
    @DisplayName("单条状态更新 - 序列号不存在时不写流转记录")
    void testUpdateStatusNotFound() {
        when(serialNumberMapper.selectById(anyLong())).thenReturn(null);

        RuntimeException ex = org.junit.jupiter.api.Assertions.assertThrows(
                RuntimeException.class, () -> serialNumberService.updateStatus(999L, "IN_USE", "EOF_CUSTOMER"));

        assertTrue(ex.getMessage().contains("999"));
        verify(serialNumberMapper, never()).updateById(any(SerialNumber.class));
        verify(serialFlowRecordMapper, never()).insert(any(SerialFlowRecord.class));
    }
}
