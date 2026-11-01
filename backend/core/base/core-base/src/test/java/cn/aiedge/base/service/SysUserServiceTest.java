package cn.aiedge.base.service;

import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.entity.SysUserTenant;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.SysUserTenantMapper;
import cn.aiedge.base.service.impl.SysUserServiceImpl;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 用户服务单元测试
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@ExtendWith(MockitoExtension.class)
class SysUserServiceTest {

    @Mock
    private SysUserMapper userMapper;

    @Mock
    private SysUserTenantMapper userTenantMapper;

    @Mock
    private AdminRoleGuard adminRoleGuard;

    @InjectMocks
    private SysUserServiceImpl userService;

    private SysUser testUser;

    @BeforeEach
    void setUp() throws Exception {
        // 使用反射设置父类的 baseMapper 字段（遍历继承链查找）
        Field baseMapperField = null;
        Class<?> clazz = userService.getClass();
        while (clazz != null && baseMapperField == null) {
            try {
                baseMapperField = clazz.getDeclaredField("baseMapper");
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            }
        }
        if (baseMapperField != null) {
            baseMapperField.setAccessible(true);
            baseMapperField.set(userService, userMapper);
        }
        
        testUser = new SysUser();
        testUser.setId(1L);
        testUser.setTenantId(1L);
        testUser.setUsername("testuser");
        testUser.setPassword(BCrypt.hashpw("password123", BCrypt.gensalt()));
        testUser.setNickname("测试用户");
        testUser.setEmail("test@test.com");
        testUser.setPhone("13800138000");
        testUser.setStatus(0);
        testUser.setCreateTime(LocalDateTime.now());
        testUser.setUpdateTime(LocalDateTime.now());
    }

    @Test
    void testCreateUser_Success() {
        // given
        // createUser 固定用 tenantId=null 查全局唯一；mock 默认返回 null 即“未重复”，
        // 无需再打一个等价的空桩 —— 改为在 then 段断言查询参数（见下）。
        when(userMapper.insert(any(SysUser.class))).thenReturn(1);

        // when
        Long userId = userService.createUser(testUser);

        // then
        assertNotNull(userId);
        verify(userMapper).selectByUsername("testuser", null);
        verify(userMapper).insert(any(SysUser.class));
    }

    /**
     * 未显式传 status ⇒ 默认「启用」（1），并补建 sys_user_tenant 关联。
     *
     * <p>两条都是「新建用户能登录」的必要条件：登录门要求 {@code status == 1}，
     * 登录分流要求 {@code sys_user_tenant(status=1)} 里有一行。此前 createUser 无条件写 0
     * 且不建关联，新建账号怎么都登不进去（2026-09-28 修）。</p>
     */
    @Test
    void testCreateUser_未传状态时默认启用并补建租户关联() {
        // given：密码需满足复杂度策略（大小写 + 数字 + 特殊，≥8 位）
        SysUser newUser = new SysUser()
                .setTenantId(1L)
                .setUsername("brandnew")
                .setPassword("Passw0rd!23");
        when(userMapper.insert(any(SysUser.class))).thenReturn(1);

        // when
        userService.createUser(newUser);

        // then
        assertEquals(Integer.valueOf(1), newUser.getStatus(), "未显式传 status 时应默认启用（1）");
        verify(userMapper).selectByUsername("brandnew", null);
        verify(userTenantMapper).insert(any(SysUserTenant.class));
    }

    /** 调用方显式传了 status ⇒ 原样保留，不被服务层改写（表单里的「状态」单选项不该被吞掉） */
    @Test
    void testCreateUser_显式传入的状态不被吞掉() {
        SysUser newUser = new SysUser()
                .setTenantId(1L)
                .setUsername("disabled_one")
                .setPassword("Passw0rd!23")
                .setStatus(0);
        when(userMapper.insert(any(SysUser.class))).thenReturn(1);

        userService.createUser(newUser);

        assertEquals(Integer.valueOf(0), newUser.getStatus(), "显式传入的 status 必须原样保留");
        verify(userMapper).selectByUsername("disabled_one", null);
    }

    @Test
    void testCreateUser_UsernameExists() {
        // given
        when(userMapper.selectByUsername("testuser", null)).thenReturn(testUser);

        // when & then
        RuntimeException exception = assertThrows(RuntimeException.class, () -> {
            userService.createUser(testUser);
        });
        assertTrue(exception.getMessage().contains("用户名已存在"), "实际提示: " + exception.getMessage());
    }

    @Test
    void testUpdateUser_Success() {
        // given：updateUser 先 getById 校验存在性（2026-09-28 加固），mock 必须提供该行
        when(userMapper.selectById(1L)).thenReturn(testUser);
        when(userMapper.updateById(any(SysUser.class))).thenReturn(1);

        // when
        userService.updateUser(testUser);

        // then
        verify(userMapper).updateById(any(SysUser.class));
    }

    @Test
    void testDeleteUser_Success() {
        // given：deleteUser 先 getById，再查超管/租户超管角色（adminRoleGuard 默认返回 false）
        when(userMapper.selectById(1L)).thenReturn(testUser);
        when(userMapper.deleteById(anyLong())).thenReturn(1);

        // when
        userService.deleteUser(1L);

        // then
        verify(userMapper).deleteById(1L);
    }

    @Test
    void testBatchDeleteUsers_Success() {
        // given：batchDeleteUsers 用 listByIds 取回全部行再逐个查角色，行数必须对得上
        List<Long> userIds = Arrays.asList(1L, 2L, 3L);
        when(userMapper.selectByIds(anyList())).thenReturn(Arrays.asList(
                new SysUser().setId(1L), new SysUser().setId(2L), new SysUser().setId(3L)));
        when(userMapper.deleteByIds(anyList())).thenReturn(3);

        // when
        userService.batchDeleteUsers(userIds);

        // then
        verify(userMapper).deleteByIds(userIds);
    }

    @Test
    void testResetPassword_Success() {
        // given：resetPassword 先 getById，再查是否平台超管（默认 false）
        when(userMapper.selectById(1L)).thenReturn(testUser);
        when(userMapper.updateById(any(SysUser.class))).thenReturn(1);

        // when
        userService.resetPassword(1L, "newPassword123");

        // then
        verify(userMapper).updateById(any(SysUser.class));
    }

    @Test
    void testChangePassword_Success() {
        // given
        when(userMapper.selectById(anyLong())).thenReturn(testUser);
        when(userMapper.updateById(any(SysUser.class))).thenReturn(1);

        // when
        userService.changePassword(1L, "password123", "newPassword123");

        // then：changePassword 自己 getById 一次、委托 resetPassword 再 getById 一次 ⇒ 共 2 次
        verify(userMapper, times(2)).selectById(1L);
        verify(userMapper, times(1)).updateById(any(SysUser.class));
    }

    @Test
    void testChangePassword_WrongOldPassword() {
        // given
        when(userMapper.selectById(anyLong())).thenReturn(testUser);

        // when & then
        RuntimeException exception = assertThrows(RuntimeException.class, () -> {
            userService.changePassword(1L, "wrongPassword", "newPassword123");
        });
        assertEquals("原密码错误", exception.getMessage());
    }

    @Test
    void testPageUsers() {
        // given：pageUsers 会把「调用方传入的租户」收敛到**会话租户**（非平台超管时忽略入参），
        //        取不到会话租户即 fail-fast 拒绝（2026-10-02 加固）。用 mockStatic 固定会话租户。
        Page<SysUser> page = new Page<>(1, 10);
        when(userMapper.selectUserPage(any(Page.class), anyLong(), any(), any(), any()))
                .thenReturn(page);

        try (MockedStatic<SecurityUtils> security = mockStatic(SecurityUtils.class)) {
            security.when(SecurityUtils::getCurrentTenantId).thenReturn(1L);

            // when
            Page<SysUser> result = userService.pageUsers(page, 1L, "test", 0, null);

            // then
            assertNotNull(result);
            verify(userMapper).selectUserPage(page, 1L, "test", 0, null);
        }
    }

    @Test
    void testGetUserDetail() {
        // given
        when(userMapper.selectById(anyLong())).thenReturn(testUser);

        // when
        SysUser result = userService.getUserDetail(1L);

        // then
        assertNotNull(result);
        assertEquals("testuser", result.getUsername());
    }

    @Test
    void testUpdateUserStatus() {
        // given：先 getById 校验存在性；非管理员（adminRoleGuard 默认 false）直接放行
        when(userMapper.selectById(1L)).thenReturn(testUser);
        when(userMapper.updateById(any(SysUser.class))).thenReturn(1);

        // when
        userService.updateUserStatus(1L, 1);

        // then
        verify(userMapper).updateById(any(SysUser.class));
    }

    /**
     * 管理员守卫按「1=启用」判定：请求**停用**（0）必须被拒，请求启用（1）放行。
     *
     * <p>此前守卫写成 {@code status != 0}（旧约定「0=正常」），方向与登录门相反 ——
     * 传 0 停用租户管理员时守卫不触发，人就被真的停掉了；而传 1 反而被误拒。</p>
     */
    @Test
    void testUpdateUserStatus_租户管理员不可被停用() {
        SysUser existing = new SysUser().setId(1L).setUsername("tenantadmin").setStatus(1);
        when(userMapper.selectById(1L)).thenReturn(existing);
        when(adminRoleGuard.isTenantAdmin(1L)).thenReturn(true);
        when(userMapper.updateById(any(SysUser.class))).thenReturn(1);

        // 停用（0）被拒
        BusinessException denied = assertThrows(BusinessException.class,
                () -> userService.updateUserStatus(1L, 0));
        assertTrue(denied.getMessage().contains("不可禁用"), "实际提示: " + denied.getMessage());

        // 启用（1）放行
        userService.updateUserStatus(1L, 1);
        verify(userMapper).updateById(any(SysUser.class));
    }
}
