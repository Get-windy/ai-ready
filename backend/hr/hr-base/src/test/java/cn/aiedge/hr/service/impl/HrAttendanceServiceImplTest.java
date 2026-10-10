package cn.aiedge.hr.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.hr.attendance.HrAttendance;
import cn.aiedge.hr.attendance.HrAttendanceRule;
import cn.aiedge.hr.mapper.HrAttendanceMapper;
import cn.aiedge.hr.mapper.HrAttendanceRuleMapper;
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
import java.time.LocalDate;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 考勤服务单元测试：「打卡即算」的状态/迟到早退/工时判定 + 建档唯一性与月份校验。
 *
 * <p>{@code recompute} 是考勤的核心口径：迟到优先于早退、缺卡记缺勤、工时按实际打卡区间算、
 * 已休假记录不参与判定。任何一条写错（例如宽限分钟未生效、迟到与早退顺序颠倒）即变红。</p>
 */
@ExtendWith(MockitoExtension.class)
class HrAttendanceServiceImplTest {

    @Mock private HrAttendanceMapper attendanceMapper;
    @Mock private HrAttendanceRuleMapper ruleMapper;
    @Mock private HrLookupHelper lookupHelper;

    @InjectMocks
    private HrAttendanceServiceImpl attendanceService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(attendanceService, "baseMapper", attendanceMapper);
    }

    /** 默认规则（无自定义规则行时回落）：9:00-18:00、无宽限。 */
    private void useDefaultRule() {
        when(ruleMapper.selectOne(any())).thenReturn(null);
    }

    private HrAttendance captureInserted() {
        ArgumentCaptor<HrAttendance> captor = ArgumentCaptor.forClass(HrAttendance.class);
        verify(attendanceMapper).insert(captor.capture());
        return captor.getValue();
    }

    private HrAttendance input(LocalTime in, LocalTime out) {
        HrAttendance a = new HrAttendance();
        a.setEmployeeId(1L);
        a.setAttendanceDate(LocalDate.of(2026, 1, 5));
        a.setClockInTime(in);
        a.setClockOutTime(out);
        return a;
    }

    // ══════════════ recompute（经 createAttendance）══════════════

    @Test
    @DisplayName("迟到：9:30 上班 → 迟到 30 分钟、状态 LATE、工时 8.5h")
    void lateClockIn() {
        useDefaultRule();
        when(attendanceMapper.selectCount(any())).thenReturn(0L);

        attendanceService.createAttendance(input(LocalTime.of(9, 30), LocalTime.of(18, 0)));

        HrAttendance saved = captureInserted();
        assertEquals("LATE", saved.getStatus());
        assertEquals(30, saved.getLateMinutes());
        assertEquals(0, new BigDecimal("8.50").compareTo(saved.getWorkHours()));
    }

    @Test
    @DisplayName("早退：17:00 下班 → 早退 60 分钟、状态 EARLY、工时 8h")
    void earlyClockOut() {
        useDefaultRule();
        when(attendanceMapper.selectCount(any())).thenReturn(0L);

        attendanceService.createAttendance(input(LocalTime.of(9, 0), LocalTime.of(17, 0)));

        HrAttendance saved = captureInserted();
        assertEquals("EARLY", saved.getStatus());
        assertEquals(60, saved.getEarlyMinutes());
        assertEquals(0, new BigDecimal("8.00").compareTo(saved.getWorkHours()));
    }

    @Test
    @DisplayName("正常：9:00-18:00 → 无迟到早退、状态 NORMAL、工时 9h")
    void normalDay() {
        useDefaultRule();
        when(attendanceMapper.selectCount(any())).thenReturn(0L);

        attendanceService.createAttendance(input(LocalTime.of(9, 0), LocalTime.of(18, 0)));

        HrAttendance saved = captureInserted();
        assertEquals("NORMAL", saved.getStatus());
        assertEquals(0, saved.getLateMinutes());
        assertEquals(0, saved.getEarlyMinutes());
        assertEquals(0, new BigDecimal("9.00").compareTo(saved.getWorkHours()));
    }

    @Test
    @DisplayName("缺卡（上下班都没有）：状态 ABSENT、工时 0")
    void absentDay() {
        useDefaultRule();
        when(attendanceMapper.selectCount(any())).thenReturn(0L);

        attendanceService.createAttendance(input(null, null));

        HrAttendance saved = captureInserted();
        assertEquals("ABSENT", saved.getStatus());
        assertEquals(0, new BigDecimal("0").compareTo(saved.getWorkHours()));
        assertEquals(0, saved.getLateMinutes());
    }

    @Test
    @DisplayName("迟到宽限生效：宽限 15 分钟时 9:10 上班不算迟到")
    void lateGraceApplied() {
        HrAttendanceRule rule = new HrAttendanceRule();
        rule.setWorkStartTime(LocalTime.of(9, 0));
        rule.setWorkEndTime(LocalTime.of(18, 0));
        rule.setLateGraceMinutes(15);
        rule.setEarlyGraceMinutes(0);
        when(ruleMapper.selectOne(any())).thenReturn(rule);
        when(attendanceMapper.selectCount(any())).thenReturn(0L);

        attendanceService.createAttendance(input(LocalTime.of(9, 10), LocalTime.of(18, 0)));

        HrAttendance saved = captureInserted();
        assertEquals("NORMAL", saved.getStatus(), "宽限内不应判迟到");
        assertEquals(0, saved.getLateMinutes());
    }

    @Test
    @DisplayName("已休假记录不参与迟到早退/工时重算，状态保持 LEAVE")
    void leaveRecordUntouched() {
        useDefaultRule();
        when(attendanceMapper.selectCount(any())).thenReturn(0L);
        HrAttendance a = input(null, null);
        a.setStatus("LEAVE");

        attendanceService.createAttendance(a);

        HrAttendance saved = captureInserted();
        assertEquals("LEAVE", saved.getStatus());
        assertNull(saved.getLateMinutes(), "休假记录不应被重算赋值");
        assertNull(saved.getWorkHours());
    }

    // ══════════════ 建档校验 ══════════════

    @Test
    @DisplayName("建档：同员工同日已有记录则拒绝")
    void duplicateRejected() {
        when(attendanceMapper.selectCount(any())).thenReturn(1L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> attendanceService.createAttendance(input(LocalTime.of(9, 0), LocalTime.of(18, 0))));
        assertTrue(ex.getMessage().contains("已有考勤记录"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("建档：必填校验（员工/日期）")
    void createValidations() {
        HrAttendance noEmp = new HrAttendance();
        noEmp.setAttendanceDate(LocalDate.now());
        assertTrue(assertThrows(BusinessException.class,
                () -> attendanceService.createAttendance(noEmp)).getMessage().contains("员工"));

        HrAttendance noDate = new HrAttendance();
        noDate.setEmployeeId(1L);
        assertTrue(assertThrows(BusinessException.class,
                () -> attendanceService.createAttendance(noDate)).getMessage().contains("考勤日期"));
    }

    // ══════════════ 月份格式 ══════════════

    @Test
    @DisplayName("按月查询：非法月份（2026-13）直接拒绝，不做 like 模糊匹配")
    void invalidMonthRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> attendanceService.getByEmployeeAndMonth(1L, "2026-13"));
        assertTrue(ex.getMessage().contains("月份格式错误"), "实际=" + ex.getMessage());
    }
}
