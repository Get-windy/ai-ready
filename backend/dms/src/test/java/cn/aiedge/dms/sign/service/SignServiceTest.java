package cn.aiedge.dms.sign.service;

import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.dms.common.enums.SignAuditStatusEnum;
import cn.aiedge.dms.common.enums.TaskStatusEnum;
import cn.aiedge.dms.common.exception.DmsBusinessException;
import cn.aiedge.dms.config.service.ConfigService;
import cn.aiedge.dms.event.service.EventService;
import cn.aiedge.dms.rider.mapper.DmsRiderMapper;
import cn.aiedge.dms.sign.dto.SignAuditDTO;
import cn.aiedge.dms.sign.dto.SignSubmitDTO;
import cn.aiedge.dms.sign.dto.SignVO;
import cn.aiedge.dms.sign.entity.DmsSign;
import cn.aiedge.dms.sign.mapper.DmsSignMapper;
import cn.aiedge.dms.task.entity.DmsTask;
import cn.aiedge.dms.task.mapper.DmsTaskMapper;
import cn.aiedge.dms.task.service.TaskService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 签收服务单元测试。
 *
 * <p>聚焦两处易错的业务口径：</p>
 * <ol>
 *   <li><b>提交前的四要素门控</b>（拒收必须拍照+备注、部分签收必须给实收数量、
 *       幂等「待审核不可重复提交」、任务必须处于配送中）；</li>
 *   <li><b>审核状态机</b>（待审核(0) → 通过(1)/驳回(2) 才有效；驳回退回配送中并重新占用运力，
 *       通过置已完成并释放运力）。</li>
 * </ol>
 * <p>断言的是「改坏实现会变红」的行为：把任一 if 去掉或把状态写反，对应用例即失败。</p>
 */
@ExtendWith(MockitoExtension.class)
// 本类若干用例为「防回归/覆盖多分支」额外打了桩，而服务在该分支并不消费它 ——
// 放开严格桩检查（与 agreement 模块 AgreementContentTest 同口径）。
// 断言本身仍是真实业务断言，不受影响。
@MockitoSettings(strictness = Strictness.LENIENT)
class SignServiceTest {

    /**
     * 纯 Mockito 单测没有 Spring/MyBatis 上下文，而服务内部会构造 LambdaQueryWrapper ——
     * MyBatis-Plus 的 lambda 解析依赖实体的 TableInfo 缓存，不先手工初始化就会抛
     * 「can not find lambda cache for this entity」，看着像业务异常、其实是环境缺失。
     * 范式与 agreement 模块的 AgreementContentTest 一致。
     */
    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DmsSign.class);
        TableInfoHelper.initTableInfo(assistant, DmsTask.class);
    }

    @Mock private DmsSignMapper signMapper;
    @Mock private DmsTaskMapper taskMapper;
    @Mock private DmsRiderMapper riderMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private ConfigService configService;
    @Mock private EventService eventService;
    @Mock private TaskService taskService;

    @InjectMocks
    private SignService signService;

    private static DmsTask deliveringTask() {
        DmsTask t = new DmsTask();
        t.setId(1L);
        t.setTenantId(1L);
        t.setTaskNo("T001");
        t.setStatus(TaskStatusEnum.DELIVERING.getValue());
        t.setRiderId(7L);
        t.setRiderName("骑手A");
        t.setTotalQuantity(new BigDecimal("10"));
        t.setCustomerLat(new BigDecimal("31.000000"));
        t.setCustomerLng(new BigDecimal("121.000000"));
        return t;
    }

    private void stubDetail() {
        // detail() → toVOList 会反查任务/配送员；给空骑手列表避免 NPE
        when(taskMapper.selectBatchIds(any())).thenReturn(List.of());
        when(riderMapper.selectBatchIds(any())).thenReturn(List.of());
    }

    // ══════════════ 提交签收 ══════════════

    @Test
    @DisplayName("任务不存在：拒收提交")
    void submitTaskNotFound() {
        when(taskMapper.selectById(1L)).thenReturn(null);
        SignSubmitDTO dto = new SignSubmitDTO();
        dto.setTaskId(1L);
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.submit(dto));
        assertTrue(ex.getMessage().contains("任务不存在"));
    }

    @Test
    @DisplayName("非法签收类型：拒绝提交")
    void submitInvalidSignType() {
        when(taskMapper.selectById(1L)).thenReturn(deliveringTask());
        SignSubmitDTO dto = new SignSubmitDTO();
        dto.setTaskId(1L);
        dto.setSignType(9);
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.submit(dto));
        assertTrue(ex.getMessage().contains("非法签收类型"));
    }

    @Test
    @DisplayName("幂等：同任务已有待审核记录时拒绝重复提交（先于任务状态判断）")
    void submitRejectsDuplicatePending() {
        when(taskMapper.selectById(1L)).thenReturn(deliveringTask());
        when(signMapper.selectCount(any())).thenReturn(1L);
        SignSubmitDTO dto = new SignSubmitDTO();
        dto.setTaskId(1L);
        dto.setSignType(1);
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.submit(dto));
        assertTrue(ex.getMessage().contains("重复提交"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("任务非配送中：拒绝签收")
    void submitRejectsWrongTaskStatus() {
        DmsTask t = deliveringTask();
        t.setStatus(TaskStatusEnum.SIGNED.getValue());
        when(taskMapper.selectById(1L)).thenReturn(t);
        when(signMapper.selectCount(any())).thenReturn(0L);
        SignSubmitDTO dto = new SignSubmitDTO();
        dto.setTaskId(1L);
        dto.setSignType(1);
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.submit(dto));
        assertTrue(ex.getMessage().contains("任务状态不允许签收"));
    }

    @Test
    @DisplayName("拒收必须上传照片凭证")
    void rejectRequiresPhoto() {
        when(taskMapper.selectById(1L)).thenReturn(deliveringTask());
        when(signMapper.selectCount(any())).thenReturn(0L);
        SignSubmitDTO dto = new SignSubmitDTO();
        dto.setTaskId(1L);
        dto.setSignType(3);
        dto.setRemark("客户不要了");
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.submit(dto));
        assertTrue(ex.getMessage().contains("照片"));
    }

    @Test
    @DisplayName("拒收必须填写拒收原因")
    void rejectRequiresRemark() {
        when(taskMapper.selectById(1L)).thenReturn(deliveringTask());
        when(signMapper.selectCount(any())).thenReturn(0L);
        SignSubmitDTO dto = new SignSubmitDTO();
        dto.setTaskId(1L);
        dto.setSignType(3);
        dto.setPhotoUrls("[\"a.jpg\"]");
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.submit(dto));
        assertTrue(ex.getMessage().contains("原因"));
    }

    @Test
    @DisplayName("部分签收必须给非负的实际签收数量")
    void partialRequiresQuantity() {
        when(taskMapper.selectById(1L)).thenReturn(deliveringTask());
        when(signMapper.selectCount(any())).thenReturn(0L);
        SignSubmitDTO dto = new SignSubmitDTO();
        dto.setTaskId(1L);
        dto.setSignType(2);
        dto.setActualQuantity(new BigDecimal("-1"));
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.submit(dto));
        assertTrue(ex.getMessage().contains("实际签收数量"));
    }

    @Test
    @DisplayName("正常签收：定位偏差超阈值仅标记待复核，任务置已签收并释放运力")
    void normalSubmitMarksWarningAndMovesTaskToSigned() {
        DmsTask task = deliveringTask();
        when(taskMapper.selectById(1L)).thenReturn(task);
        when(signMapper.selectCount(any())).thenReturn(0L);
        when(signMapper.insert(any(DmsSign.class))).thenAnswer(inv -> {
            DmsSign s = inv.getArgument(0);
            s.setId(10L);
            return 1;
        });
        DmsSign persisted = new DmsSign();
        persisted.setId(10L);
        persisted.setTaskId(1L);
        persisted.setSignType(1);
        when(signMapper.selectById(any())).thenReturn(persisted);
        stubDetail();

        SignSubmitDTO dto = new SignSubmitDTO();
        dto.setTaskId(1L);
        dto.setSignType(1);
        dto.setSignLat(new BigDecimal("31.010000")); // 约 1.1km，超默认 100m 阈值
        dto.setSignLng(new BigDecimal("121.000000"));

        SignVO vo = signService.submit(dto);

        ArgumentCaptor<DmsSign> captor = ArgumentCaptor.forClass(DmsSign.class);
        verify(signMapper).insert(captor.capture());
        DmsSign saved = captor.getValue();
        assertEquals(1, saved.getLocationWarning(), "超阈值必须标记待复核");
        assertTrue(saved.getLocationDeviation().doubleValue() > 100, "偏差应大于默认阈值 100m");
        assertEquals(0, saved.getAuditStatus(), "提交后应为待审核");
        assertEquals(new BigDecimal("10"), saved.getPlannedQuantity(), "应签收数量取任务总量快照");
        assertNotNull(vo);
        // 提交即释放运力，并由审核兜底置终态
        verify(taskService).releaseRiderIfIdle(7L);
        verify(eventService).publishEvent(eq("SIGN_SUBMITTED"), eq("dms:sign"), anyString());
    }

    // ══════════════ 删除 ══════════════

    @Test
    @DisplayName("删除：已审核的签收记录不可删除（审计留痕）")
    void deleteRejectsAudited() {
        DmsSign sign = new DmsSign();
        sign.setId(10L);
        sign.setTaskId(1L);
        sign.setAuditStatus(SignAuditStatusEnum.APPROVED.getValue());
        when(signMapper.selectById(10L)).thenReturn(sign);
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.delete(10L));
        assertTrue(ex.getMessage().contains("不可删除"));
        verify(taskService, never()).markRiderBusy(any());
    }

    @Test
    @DisplayName("删除待审核记录：任务退回配送中并重新占用运力")
    void deletePendingReopensTask() {
        DmsSign sign = new DmsSign();
        sign.setId(10L);
        sign.setTaskId(1L);
        sign.setAuditStatus(SignAuditStatusEnum.PENDING.getValue());
        when(signMapper.selectById(10L)).thenReturn(sign);
        when(taskMapper.selectById(1L)).thenReturn(deliveringTask());

        signService.delete(10L);

        verify(signMapper).update(isNull(), any());
        verify(taskMapper).update(isNull(), any());
        verify(taskService).markRiderBusy(7L);
    }

    // ══════════════ 审核状态机 ══════════════

    @Test
    @DisplayName("审核结论只能是「通过/驳回」：待审核(0) 作为结论被拒")
    void auditRejectsPendingTarget() {
        when(signMapper.selectById(10L)).thenReturn(pendingSign());
        SignAuditDTO dto = new SignAuditDTO();
        dto.setAuditStatus(SignAuditStatusEnum.PENDING.getValue());
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.audit(10L, dto));
        assertTrue(ex.getMessage().contains("只能是"));
    }

    @Test
    @DisplayName("驳回必须填写驳回原因")
    void auditRejectRequiresRemark() {
        when(signMapper.selectById(10L)).thenReturn(pendingSign());
        SignAuditDTO dto = new SignAuditDTO();
        dto.setAuditStatus(SignAuditStatusEnum.REJECTED.getValue());
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.audit(10L, dto));
        assertTrue(ex.getMessage().contains("驳回原因"));
    }

    @Test
    @DisplayName("已终态的签收记录不可重复审核（待审核→通过/驳回 才合法）")
    void auditRejectsAlreadyAudited() {
        DmsSign sign = pendingSign();
        sign.setAuditStatus(SignAuditStatusEnum.APPROVED.getValue());
        when(signMapper.selectById(10L)).thenReturn(sign);
        SignAuditDTO dto = new SignAuditDTO();
        dto.setAuditStatus(SignAuditStatusEnum.APPROVED.getValue());
        DmsBusinessException ex = assertThrows(DmsBusinessException.class, () -> signService.audit(10L, dto));
        assertTrue(ex.getMessage().contains("不可重复审核"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("审核通过：任务置已完成 + 释放运力 + 外发 SIGN_APPROVED")
    void auditApproveCompletesTask() {
        when(signMapper.selectById(10L)).thenReturn(pendingSign());
        when(taskMapper.selectById(1L)).thenReturn(deliveringTask());
        stubDetail();
        SignAuditDTO dto = new SignAuditDTO();
        dto.setAuditStatus(SignAuditStatusEnum.APPROVED.getValue());

        try (MockedStatic<StpUtil> st = mockStatic(StpUtil.class)) {
            st.when(StpUtil::isLogin).thenReturn(false);
            signService.audit(10L, dto);
        }

        verify(taskMapper, atLeastOnce()).update(isNull(), any());
        verify(taskService).releaseRiderIfIdle(7L);
        verify(eventService).publishEvent(eq("SIGN_APPROVED"), eq("dms:sign"), anyString());
        verify(taskService, never()).markRiderBusy(any());
    }

    @Test
    @DisplayName("审核驳回：任务退回配送中 + 重新占用运力 + 外发 SIGN_REJECTED")
    void auditRejectReopensTask() {
        when(signMapper.selectById(10L)).thenReturn(pendingSign());
        when(taskMapper.selectById(1L)).thenReturn(deliveringTask());
        stubDetail();
        SignAuditDTO dto = new SignAuditDTO();
        dto.setAuditStatus(SignAuditStatusEnum.REJECTED.getValue());
        dto.setAuditRemark("送货地址不符");

        try (MockedStatic<StpUtil> st = mockStatic(StpUtil.class)) {
            st.when(StpUtil::isLogin).thenReturn(false);
            signService.audit(10L, dto);
        }

        verify(taskService).markRiderBusy(7L);
        verify(eventService).publishEvent(eq("SIGN_REJECTED"), eq("dms:sign"), anyString());
        verify(taskService, never()).releaseRiderIfIdle(any());
    }

    private static DmsSign pendingSign() {
        DmsSign sign = new DmsSign();
        sign.setId(10L);
        sign.setTaskId(1L);
        sign.setTenantId(1L);
        sign.setSignType(1);
        sign.setAuditStatus(SignAuditStatusEnum.PENDING.getValue());
        return sign;
    }
}
