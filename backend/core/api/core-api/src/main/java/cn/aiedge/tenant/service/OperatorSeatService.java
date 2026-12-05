package cn.aiedge.tenant.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.tenant.mapper.SysTenantPackageMapper;
import cn.aiedge.tenant.mapper.SysTenantQuotaMapper;
import cn.aiedge.tenant.model.SysTenantPackage;
import cn.aiedge.tenant.model.SysTenantQuota;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 操作员席位校验：启用账号数不得超过「套餐包含席位 + 已购额外席位」。
 *
 * <p>口径（2026-12-05）：基础版 5 个，专业版 10 个，企业版 30 个；
 * 超出后 100 元/人/年，年中按剩余天数折算。离职可停用/删除账号释放席位，
 * 新操作员直接使用释放出的席位（额度可转让）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OperatorSeatService {

    private static final long SYSTEM_TENANT_ID = 1L;

    private final SysTenantQuotaMapper quotaMapper;
    private final SysTenantPackageMapper packageMapper;
    private final SysUserMapper userMapper;
    private final TenantMapper tenantMapper;

    /** 创建操作员前校验。 */
    public void assertCanAddUser(Long tenantId) {
        assertWithinSeats(tenantId, null);
    }

    /** 启用已停用账号前校验（停用状态不占席位）。 */
    public void assertCanEnableUser(Long tenantId, Long userId) {
        assertWithinSeats(tenantId, userId);
    }

    private void assertWithinSeats(Long tenantId, Long enablingUserId) {
        if (tenantId == null || tenantId == SYSTEM_TENANT_ID) {
            return;
        }

        if (enablingUserId != null) {
            SysUser target = userMapper.selectById(enablingUserId);
            if (target == null || Integer.valueOf(1).equals(target.getStatus())) {
                return;
            }
        }

        Integer maxUsers = resolveMaxUsers(tenantId);
        if (maxUsers == null || maxUsers <= 0) {
            // 没有配额/套餐时不拦截，避免把存量租户锁死
            return;
        }

        Long active = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId)
                .eq(SysUser::getStatus, 1));
        if (active != null && active >= maxUsers) {
            throw BusinessException.badRequest(
                    "操作员席位已满（" + active + "/" + maxUsers + "）。"
                            + "请先停用或删除离职账号释放席位，或购买额外操作员"
                            + "（100 元/人/年，年中按剩余时间折算）。");
        }
    }

    private Integer resolveMaxUsers(Long tenantId) {
        SysTenantQuota quota = quotaMapper.selectOne(
                new LambdaQueryWrapper<SysTenantQuota>().eq(SysTenantQuota::getTenantId, tenantId));
        if (quota != null && quota.getMaxUsers() != null) {
            return quota.getMaxUsers();
        }
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null) {
            return null;
        }
        String level = tenant.getLevel() == null || tenant.getLevel().isBlank()
                ? "basic" : tenant.getLevel();
        SysTenantPackage pkg = packageMapper.selectByCodeIgnoreTenant(level);
        return pkg == null ? null : pkg.getMaxUsers();
    }
}
