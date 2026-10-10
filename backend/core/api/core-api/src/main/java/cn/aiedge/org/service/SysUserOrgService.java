package cn.aiedge.org.service;

import cn.aiedge.org.dto.MyOrgOptionVO;
import cn.aiedge.org.dto.UserOrgAuthVO;
import cn.aiedge.org.entity.SysUserOrg;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 用户组织授权服务（{@code sys_user_org}，B7-1）。
 */
public interface SysUserOrgService extends IService<SysUserOrg> {

    /** 读取某用户的组织授权（多选 + 默认组织）。 */
    UserOrgAuthVO getUserOrgs(Long userId);

    /**
     * 「我的组织」下拉选项（B7-2）：当前用户可选的业务组织。
     *
     * <p>取该用户在 {@code sys_user_org} 的授权组织；若一条授权都没有（如平台超管、
     * 尚未配置授权的租户），回退到本租户全部启用组织 —— 保证选择器不为空。</p>
     *
     * @param userId 当前用户 id；为 null 时按「无授权」处理（走回退）
     */
    List<MyOrgOptionVO> listMyOrgs(Long userId);

    /**
     * 全量覆盖某用户的组织授权。
     *
     * @param userId       用户 id
     * @param orgIds       授权组织 id 列表（去重；空表示清空授权）
     * @param defaultOrgId 默认组织 id；不传且 orgIds 非空时取第一个
     */
    void assignUserOrgs(Long userId, List<Long> orgIds, Long defaultOrgId);
}
