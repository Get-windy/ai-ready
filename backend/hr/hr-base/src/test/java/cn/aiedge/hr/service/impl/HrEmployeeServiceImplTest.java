package cn.aiedge.hr.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.hr.change.HrEmployeeChange;
import cn.aiedge.hr.employee.HrEmployee;
import cn.aiedge.hr.mapper.HrEmployeeChangeMapper;
import cn.aiedge.hr.mapper.HrEmployeeMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 员工档案服务单元测试：入职建档 + 状态机（试用→在职→离职，离职为终态）+ 删除前置。
 *
 * <p>覆盖三处业务红线：</p>
 * <ol>
 *   <li>新建一律进试用期、工号唯一；（入职）</li>
 *   <li>状态迁移矩阵：试用(2)→在职(1)、在职(1)→离职(0)、试用(2)→离职(0)；
 *       离职(0) 是终态，不能经通用状态端点改回在职，只能走「复职」；（离职）</li>
 *   <li>只有已离职员工才能删除（在职/试用删除会留下孤儿关联行）。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class HrEmployeeServiceImplTest {

    @Mock private HrEmployeeMapper employeeMapper;
    @Mock private HrEmployeeChangeMapper changeMapper;
    @Mock private HrLookupHelper lookupHelper;
    @Mock private HrPositionServiceImpl positionService;
    @Mock private BizNumberGeneratorService numberGenerator;

    @InjectMocks
    private HrEmployeeServiceImpl employeeService;

    @BeforeEach
    void setUp() {
        // LambdaUpdateWrapper.set 会立即解析列名（转正/离职走 update(wrapper)），
        // 纯单测没有 MyBatis-Plus 的实体扫描，需先预热 TableInfo 缓存，否则报
        // 「can not find lambda cache for this entity」。
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), HrEmployee.class);
        ReflectionTestUtils.setField(employeeService, "baseMapper", employeeMapper);
    }

    /** 状态：离职 0 / 在职 1 / 试用 2 */
    private static HrEmployee employee(int status) {
        HrEmployee e = new HrEmployee();
        e.setId(1L);
        e.setTenantId(1L);
        e.setEmployeeName("员工甲");
        e.setEmployeeNo("EMP0001");
        e.setStatus(status);
        return e;
    }

    // ══════════════ 入职建档 ══════════════

    @Test
    @DisplayName("建档：未填工号走号段生成，且状态强制为试用(2)")
    void createAssignsProbationAndGeneratedNo() {
        HrEmployee input = new HrEmployee();
        input.setEmployeeName("员工甲");
        when(numberGenerator.nextNumber(eq("EMP"), any())).thenReturn("EMP0007");

        employeeService.createEmployee(input);

        ArgumentCaptor<HrEmployee> captor = ArgumentCaptor.forClass(HrEmployee.class);
        verify(employeeMapper).insert(captor.capture());
        HrEmployee saved = captor.getValue();
        assertEquals("EMP0007", saved.getEmployeeNo());
        assertEquals(2, saved.getStatus(), "新建必须进试用期");
        assertEquals(1, saved.getEmployeeType(), "默认员工类型");
        assertNotNull(saved.getHireDate(), "未填入职日期应默认今天");
        verify(changeMapper).insert(any(HrEmployeeChange.class));
        verify(positionService).refreshCurrentCount(any());
    }

    @Test
    @DisplayName("建档：姓名必填")
    void createRejectsBlankName() {
        HrEmployee input = new HrEmployee();
        BusinessException ex = assertThrows(BusinessException.class,
                () -> employeeService.createEmployee(input));
        assertTrue(ex.getMessage().contains("姓名"));
    }

    @Test
    @DisplayName("建档：手填工号重复则拒绝")
    void createRejectsDuplicateNo() {
        HrEmployee input = new HrEmployee();
        input.setEmployeeName("员工甲");
        input.setEmployeeNo("EMP0001");
        when(employeeMapper.selectCount(any())).thenReturn(1L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> employeeService.createEmployee(input));
        assertTrue(ex.getMessage().contains("工号已存在"), "实际=" + ex.getMessage());
    }

    // ══════════════ 状态机 ══════════════

    @Test
    @DisplayName("状态迁移：试用(2)→在职(1) 走转正")
    void probationToActiveRegularizes() {
        when(employeeMapper.selectById(1L)).thenReturn(employee(2));

        assertDoesNotThrow(() -> employeeService.updateStatus(1L, 1));

        verify(employeeMapper).update(isNull(), any());
        verify(changeMapper).insert(any(HrEmployeeChange.class)); // 转正异动留痕
    }

    @Test
    @DisplayName("状态迁移：在职(1)→离职(0) 走离职")
    void activeToResignedResigns() {
        when(employeeMapper.selectById(1L)).thenReturn(employee(1));

        assertDoesNotThrow(() -> employeeService.updateStatus(1L, 0));

        verify(employeeMapper).update(isNull(), any());
        verify(positionService).refreshCurrentCount(any());
    }

    @Test
    @DisplayName("状态迁移：离职(0) 是终态，不能经通用端点改回在职")
    void resignedIsTerminal() {
        when(employeeMapper.selectById(1L)).thenReturn(employee(0));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> employeeService.updateStatus(1L, 1));
        assertTrue(ex.getMessage().contains("复职"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("状态迁移：非法迁移（在职→在职）拒绝")
    void sameStatusRejected() {
        when(employeeMapper.selectById(1L)).thenReturn(employee(1));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> employeeService.updateStatus(1L, 1));
        assertTrue(ex.getMessage().contains("非法的状态迁移"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("状态迁移：状态为空拒绝")
    void nullStatusRejected() {
        assertThrows(BusinessException.class, () -> employeeService.updateStatus(1L, null));
    }

    @Test
    @DisplayName("转正：非试用状态拒绝")
    void regularizeRejectsNonProbation() {
        when(employeeMapper.selectById(1L)).thenReturn(employee(1));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> employeeService.regularize(1L, null, null));
        assertTrue(ex.getMessage().contains("试用"), "实际=" + ex.getMessage());
    }

    @Test
    @DisplayName("离职：已离职员工不能重复办理")
    void resignRejectsAlreadyResigned() {
        when(employeeMapper.selectById(1L)).thenReturn(employee(0));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> employeeService.resign(1L, null, null, null));
        assertTrue(ex.getMessage().contains("已是离职"), "实际=" + ex.getMessage());
    }

    // ══════════════ 删除前置 ══════════════

    @Test
    @DisplayName("删除：在职员工拒绝删除（须先办离职）")
    void removeRejectsActive() {
        when(employeeMapper.selectById(1L)).thenReturn(employee(1));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> employeeService.removeEmployee(1L));
        assertTrue(ex.getMessage().contains("离职"), "实际=" + ex.getMessage());
        verify(employeeMapper, never()).deleteById(any(Long.class));
    }

    @Test
    @DisplayName("删除：已离职员工可归档删除")
    void removeResignedDeletes() {
        when(employeeMapper.selectById(1L)).thenReturn(employee(0));

        employeeService.removeEmployee(1L);

        verify(employeeMapper).deleteById(1L);
        verify(positionService).refreshCurrentCount(any());
    }
}
