package cn.aiedge.dms.dispatch.service;

import cn.aiedge.dms.channel.service.ChannelOrderService;
import cn.aiedge.dms.channel.service.ChannelService;
import cn.aiedge.dms.common.constant.DmsConstants;
import cn.aiedge.dms.common.exception.DmsBusinessException;
import cn.aiedge.dms.config.service.ConfigService;
import cn.aiedge.dms.event.service.EventService;
import cn.aiedge.dms.rider.entity.DmsRider;
import cn.aiedge.dms.rider.mapper.DmsRiderMapper;
import cn.aiedge.dms.task.entity.DmsTask;
import cn.aiedge.dms.task.mapper.DmsTaskMapper;
import cn.aiedge.dms.task.service.TaskLogService;
import cn.aiedge.dms.task.service.TaskService;
import cn.aiedge.dms.verification.service.KycService;
import cn.aiedge.dms.route.service.GeoFenceService;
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
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 派单硬约束校验单元测试（{@link DispatchService#assertAssignable}）。
 *
 * <p>测的是「指派前门控」这一逻辑密集点：休息中、并接上限、载重上限、容积上限、
 * 区域分包严格模式。这些门控一旦被改坏（例如把「&gt;=」写成「&gt;」、把 strict 判定漏掉），
 * 会把超载/未绑定的配送员放进派单池，本组用例即变红。</p>
 */
@ExtendWith(MockitoExtension.class)
class DispatchServiceTest {

    /**
     * 纯 Mockito 单测没有 Spring/MyBatis 上下文，而服务内部会构造 LambdaQueryWrapper ——
     * MyBatis-Plus 的 lambda 解析依赖实体的 TableInfo 缓存，不先手工初始化就会抛
     * 「can not find lambda cache for this entity」，看着像业务异常、其实是环境缺失。
     * 范式与 agreement 模块的 AgreementContentTest 一致。
     */
    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DmsTask.class);
        TableInfoHelper.initTableInfo(assistant, DmsRider.class);
    }

    @Mock private DmsTaskMapper taskMapper;
    @Mock private DmsRiderMapper riderMapper;
    @Mock private KycService kycService;
    @Mock private GeoFenceService geoFenceService;
    @Mock private ConfigService configService;
    @Mock private EventService eventService;
    @Mock private TaskLogService taskLogService;
    @Mock private RouteRiderService routeRiderService;
    @Mock private ChannelService channelService;
    @Mock private ChannelOrderService channelOrderService;
    @Mock private TaskService taskService;

    @InjectMocks
    private DispatchService dispatchService;

    private static DmsRider rider(Long id, int status) {
        DmsRider r = new DmsRider();
        r.setId(id);
        r.setStatus(status);
        r.setRealName("骑手" + id);
        return r;
    }

    private static DmsTask task() {
        DmsTask t = new DmsTask();
        t.setId(1L);
        t.setTaskNo("T001");
        t.setStatus(DmsConstants.TASK_PENDING);
        return t;
    }

    @Test
    @DisplayName("休息中的配送员：直接拒绝指派")
    void restRiderRejected() {
        DmsRider r = rider(7L, DmsConstants.RIDER_STATUS_REST);
        DmsBusinessException ex = assertThrows(DmsBusinessException.class,
                () -> dispatchService.assertAssignable(task(), r));
        assertTrue(ex.getMessage().contains("正在休息"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("在途并接数达到上限：拒绝指派（边界用 >=，等于上限即拒）")
    void concurrentLimitRejected() {
        DmsRider r = rider(7L, DmsConstants.RIDER_STATUS_IDLE);
        // 上限 2，在途恰好 2 单 ⇒ 应拒
        when(configService.getInteger(any(), eq("dms.dispatch.max.concurrent"))).thenReturn(2);
        // 注意：在途单必须带 riderId —— 服务是「按 t.getRiderId() 归集计数」的，
        // 造数不带 riderId 会统计到 null 上，判定恒为 0、用例假绿/假红。
        DmsTask inFlightA = task();
        inFlightA.setRiderId(7L);
        DmsTask inFlightB = task();
        inFlightB.setRiderId(7L);
        when(taskMapper.selectList(any())).thenReturn(List.of(inFlightA, inFlightB));

        DmsBusinessException ex = assertThrows(DmsBusinessException.class,
                () -> dispatchService.assertAssignable(task(), r));
        assertTrue(ex.getMessage().contains("并接上限"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("任务重量超载重上限：拒绝指派")
    void overloadRejected() {
        DmsRider r = rider(7L, DmsConstants.RIDER_STATUS_IDLE);
        DmsTask t = task();
        t.setTotalWeight(new BigDecimal("3000")); // 默认上限 2000kg
        when(taskMapper.selectList(any())).thenReturn(List.of());

        DmsBusinessException ex = assertThrows(DmsBusinessException.class,
                () -> dispatchService.assertAssignable(t, r));
        assertTrue(ex.getMessage().contains("载重上限"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("任务体积超容积上限：拒绝指派")
    void overVolumeRejected() {
        DmsRider r = rider(7L, DmsConstants.RIDER_STATUS_IDLE);
        DmsTask t = task();
        t.setTotalVolume(new BigDecimal("11")); // 默认上限 10m³
        when(taskMapper.selectList(any())).thenReturn(List.of());

        DmsBusinessException ex = assertThrows(DmsBusinessException.class,
                () -> dispatchService.assertAssignable(t, r));
        assertTrue(ex.getMessage().contains("容积上限"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("区域分包严格模式：配送员未绑定任务线路则拒绝指派")
    void areaStrictUnboundRejected() {
        DmsRider r = rider(7L, DmsConstants.RIDER_STATUS_IDLE);
        DmsTask t = task();
        t.setRouteId(5L);
        when(configService.getString(any(), eq("dms.dispatch.strategy"))).thenReturn("AREA");
        when(configService.getString(any(), eq("dms.dispatch.area.strict"))).thenReturn("true");
        when(routeRiderService.boundRiderIds(5L)).thenReturn(Set.of(99L)); // 不含 7

        DmsBusinessException ex = assertThrows(DmsBusinessException.class,
                () -> dispatchService.assertAssignable(t, r));
        assertTrue(ex.getMessage().contains("未绑定任务线路"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("无损硬约束：休息/负载/载重/容积/资质全部通过则放行")
    void happyPathPassesAndChecksKyc() {
        DmsRider r = rider(7L, DmsConstants.RIDER_STATUS_IDLE);
        DmsTask t = task();
        t.setTotalWeight(new BigDecimal("100"));
        t.setTotalVolume(new BigDecimal("1"));
        when(taskMapper.selectList(any())).thenReturn(List.of());

        assertDoesNotThrow(() -> dispatchService.assertAssignable(t, r));
        verify(kycService).assertEligible(7L);
    }
}
