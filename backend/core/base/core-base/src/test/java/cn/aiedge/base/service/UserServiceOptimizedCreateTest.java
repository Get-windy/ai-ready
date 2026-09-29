package cn.aiedge.base.service;

import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.entity.SysUserTenant;
import cn.aiedge.base.mapper.SysUserTenantMapper;
import cn.aiedge.base.mapper.UserMapper;
import cn.aiedge.base.service.impl.UserServiceOptimizedImpl;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.dto.user.UserCreateRequest;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.lang.reflect.Field;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code /api/v2/user} 创建路径（{@link UserServiceOptimizedImpl#create}）的守卫测试。
 *
 * <p>为什么需要它：本类是 {@code UserService} 的 {@code @Primary} 实现，v2 的 POST 实际走这里；
 * 而 {@code UserServiceImpl#create} 被遮蔽。此前本方法只 {@code save(user)} —— 既不写
 * {@code sys_user_tenant}、也不兜底 tenantId / status，走这条路径建出来的账号一律登不进去
 * （登录门要 status=1，登录分流要 sys_user_tenant 里有一行）。</p>
 *
 * <p>tenantId 只能来自 Sa-Token 会话，故用 {@code mockStatic(SecurityUtils)} 固定会话租户。</p>
 */
@ExtendWith(MockitoExtension.class)
class UserServiceOptimizedCreateTest {

    @Mock
    private UserMapper userMapper;

    @Mock
    private SysUserTenantMapper userTenantMapper;

    @Mock
    private PasswordEncoder passwordEncoder;

    @InjectMocks
    private UserServiceOptimizedImpl userService;

    /** ServiceImpl 的 baseMapper 是父类字段，Mockito 的字段注入不覆盖它，需手动反射塞入。 */
    @BeforeEach
    void injectBaseMapper() throws Exception {
        Field field = null;
        Class<?> clazz = userService.getClass();
        while (clazz != null && field == null) {
            try {
                field = clazz.getDeclaredField("baseMapper");
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            }
        }
        if (field == null) {
            throw new IllegalStateException("未找到 baseMapper 字段");
        }
        field.setAccessible(true);
        field.set(userService, userMapper);
    }

    private UserCreateRequest request(Integer status) {
        UserCreateRequest req = new UserCreateRequest();
        req.setUsername("newbie");
        req.setPassword("Passw0rd!23");
        req.setStatus(status);
        return req;
    }

    private void stubCommon() {
        when(userMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        // 真机上主键由 MyBatis-Plus 的雪花生成器在 insert 时回填；这里同样回填，
        // 否则后续 evictUserCache(null) 会因为 Caffeine 不接受 null key 而 NPE（纯测试假象）。
        when(userMapper.insert(any(SysUser.class))).thenAnswer(invocation -> {
            ((SysUser) invocation.getArgument(0)).setId(999L);
            return 1;
        });
        when(passwordEncoder.encode(anyString())).thenReturn("ENCODED");
    }

    /** 会话租户可解析 ⇒ 必须补建 sys_user_tenant（is_default / status=1），且 status 默认启用。 */
    @Test
    void testCreate_补建租户关联并默认启用() {
        stubCommon();
        try (MockedStatic<SecurityUtils> security = org.mockito.Mockito.mockStatic(SecurityUtils.class)) {
            security.when(SecurityUtils::getCurrentTenantId).thenReturn(1L);
            userService.create(request(null));
        }

        ArgumentCaptor<SysUser> userCaptor = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).insert(userCaptor.capture());
        assertEquals(Long.valueOf(1L), userCaptor.getValue().getTenantId(), "tenantId 应回退到会话租户");
        assertEquals(Integer.valueOf(1), userCaptor.getValue().getStatus(), "未传 status 应默认启用（1）");

        ArgumentCaptor<SysUserTenant> linkCaptor = ArgumentCaptor.forClass(SysUserTenant.class);
        verify(userTenantMapper).insert(linkCaptor.capture());
        SysUserTenant link = linkCaptor.getValue();
        assertEquals(Long.valueOf(1L), link.getTenantId(), "关联的 tenant_id 应是会话租户");
        assertEquals(Boolean.TRUE, link.getIsDefault(), "首个关联应是默认企业");
        assertEquals(Integer.valueOf(1), link.getStatus(), "关联状态必须是 1（登录分流只认 status=1）");
    }

    /** 调用方显式传 status=0 ⇒ 原样保留，不被服务层改写。 */
    @Test
    void testCreate_显式传入的状态不被吞掉() {
        stubCommon();
        try (MockedStatic<SecurityUtils> security = org.mockito.Mockito.mockStatic(SecurityUtils.class)) {
            security.when(SecurityUtils::getCurrentTenantId).thenReturn(1L);
            userService.create(request(0));
        }

        ArgumentCaptor<SysUser> userCaptor = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).insert(userCaptor.capture());
        assertEquals(Integer.valueOf(0), userCaptor.getValue().getStatus(), "显式传入的 status 必须原样保留");
    }

    /** 会话租户也拿不到时：不建关联（无法编造归属），但仍会落一条警告日志。 */
    @Test
    void testCreate_无法确定租户时不建关联() {
        stubCommon();
        try (MockedStatic<SecurityUtils> security = org.mockito.Mockito.mockStatic(SecurityUtils.class)) {
            security.when(SecurityUtils::getCurrentTenantId).thenReturn(null);
            userService.create(request(null));
        }

        verify(userTenantMapper, never()).insert(any(SysUserTenant.class));
    }
}
