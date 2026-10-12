package cn.aiedge.base.service.impl;

import cn.aiedge.base.entity.PermissionTemplate;
import cn.aiedge.base.entity.SysRole;
import cn.aiedge.base.mapper.PermissionTemplateMapper;
import cn.aiedge.base.service.PermissionTemplateService;
import cn.aiedge.base.service.SysRoleService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 权限模板服务实现类
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class PermissionTemplateServiceImpl extends ServiceImpl<PermissionTemplateMapper, PermissionTemplate>
        implements PermissionTemplateService {

    private final SysRoleService roleService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createTemplate(PermissionTemplate template) {
        // 检查模板编码是否已存在
        LambdaQueryWrapper<PermissionTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PermissionTemplate::getTemplateCode, template.getTemplateCode())
               .eq(PermissionTemplate::getTenantId, template.getTenantId());
        long count = count(wrapper);
        if (count > 0) {
            throw new RuntimeException("权限模板编码已存在");
        }

        // 0 = 启用。本表 status 的语义是 0/1，而 getSystemTemplates() 只认 status = 0
        // —— 原先这里写 1 是个静默 bug：经本接口创建的模板**永远不会**出现在「系统模板」列表里。
        template.setStatus(0);
        template.setCreateTime(LocalDateTime.now());
        template.setUpdateTime(LocalDateTime.now());
        template.setCreateBy(StpUtil.getLoginIdAsLong());
        save(template);
        log.info("创建权限模板成功: templateId={}, templateName={}", template.getId(), template.getTemplateName());
        return template.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateTemplate(PermissionTemplate template) {
        // 检查模板编码是否与其他模板冲突（排除自身）
        LambdaQueryWrapper<PermissionTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PermissionTemplate::getTemplateCode, template.getTemplateCode())
               .eq(PermissionTemplate::getTenantId, template.getTenantId())
               .ne(PermissionTemplate::getId, template.getId());
        long count = count(wrapper);
        if (count > 0) {
            throw new RuntimeException("权限模板编码已存在");
        }

        template.setUpdateTime(LocalDateTime.now());
        updateById(template);
        log.info("更新权限模板成功: templateId={}", template.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteTemplate(Long templateId) {
        PermissionTemplate template = getById(templateId);
        if (template == null) {
            throw new RuntimeException("权限模板不存在");
        }

        // 系统默认模板不允许删除
        if (template.getTemplateType() != null && template.getTemplateType() == 1) {
            throw new RuntimeException("系统默认模板不允许删除");
        }

        removeById(templateId);
        log.info("删除权限模板成功: templateId={}", templateId);
    }

    @Override
    public Page<PermissionTemplate> pageTemplates(Page<PermissionTemplate> page, Long tenantId,
                                                 String templateName, Integer templateType, Integer status) {
        LambdaQueryWrapper<PermissionTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(tenantId != null, PermissionTemplate::getTenantId, tenantId)
               .like(templateName != null && !templateName.isEmpty(), PermissionTemplate::getTemplateName, templateName)
               .eq(templateType != null, PermissionTemplate::getTemplateType, templateType)
               .eq(status != null, PermissionTemplate::getStatus, status)
               .orderByDesc(PermissionTemplate::getCreateTime).orderByDesc(PermissionTemplate::getId);
        return page(page, wrapper);
    }

    @Override
    public PermissionTemplate getTemplateDetail(Long templateId) {
        return getById(templateId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyTemplateToRole(Long templateId, Long roleId) {
        PermissionTemplate template = getById(templateId);
        if (template == null) {
            throw new RuntimeException("权限模板不存在");
        }

        SysRole role = roleService.getById(roleId);
        if (role == null) {
            throw new RuntimeException("角色不存在");
        }

        // 从模板中获取权限配置并应用到角色
        // 这里假设permissionConfig是一个权限ID列表
        if (template.getPermissionConfig() instanceof List) {
            @SuppressWarnings("unchecked")
            List<Long> permissionIds = (List<Long>) template.getPermissionConfig();
            roleService.assignPermissions(roleId, permissionIds);
        }

        log.info("应用权限模板到角色成功: templateId={}, roleId={}", templateId, roleId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyTemplateToUser(Long templateId, Long userId) {
        // ⚠️ 本方法**不支持**，一律明确拒绝（2026-10-12 由「假成功」改为「如实报错」）。
        //
        // 原因：本系统的权限只挂在**角色**上 —— 授权路径是
        // `sys_user_role`（用户↔角色）+ `sys_role_permission`（角色↔权限），
        // 库里**没有** `sys_user_permission` 这类用户级授权表。
        // 因此「把模板直接套到用户」在当前模型里无法实现。
        //
        // 原实现只打两行 log 就正常返回 ⇒ 接口回 200「成功」，调用方以为授了权，
        // 实际一条授权都没写。这是典型的假成功，比不支持更危险（不支持的调用方会来问，
        // 假成功的调用方会以为已经生效）。改成抛错后，前端/调用方能立刻拿到可读原因。
        // 若确实需要「按用户套模板」，应先把模板套到角色、再给用户分配该角色。
        throw cn.aiedge.common.exception.BusinessException.badRequest(
                "本系统不支持把权限模板直接套到用户：权限只挂在角色上。"
                        + "请先用 apply-to-role 把模板套到某个角色，再把该角色分配给用户。");
    }

    @Override
    public List<PermissionTemplate> getSystemTemplates() {
        LambdaQueryWrapper<PermissionTemplate> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PermissionTemplate::getTemplateType, 1) // 系统默认模板
               .eq(PermissionTemplate::getStatus, 0); // 启用状态
        return list(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateTemplateStatus(Long templateId, Integer status) {
        PermissionTemplate template = new PermissionTemplate();
        template.setId(templateId);
        template.setStatus(status);
        template.setUpdateTime(LocalDateTime.now());
        updateById(template);
        log.info("更新权限模板状态成功: templateId={}, status={}", templateId, status);
    }
}