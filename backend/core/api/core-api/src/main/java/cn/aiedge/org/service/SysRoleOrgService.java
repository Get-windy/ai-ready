package cn.aiedge.org.service;

import cn.aiedge.org.entity.SysRoleOrg;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;
import java.util.Set;

/**
 * 角色组织/法人授权服务（{@code sys_role_org}，B7-3）。
 *
 * <p>与 {@code SysDataScopeService}（部门轴）**并列**的第二条数据轴，互不替代。
 * 本服务只负责「授权本身」（谁能在哪些组织/法人下作业）与「有效集合的合并」，
 * 不负责具体业务表的组织过滤（那是 OrgLineInnerInterceptor 的事）。</p>
 */
public interface SysRoleOrgService extends IService<SysRoleOrg> {

    /** 读取某角色已授权的组织（按 id 升序）。 */
    List<SysRoleOrg> listByRole(Long roleId);

    /**
     * 全量覆盖某角色的组织/法人授权。
     *
     * @param roleId 角色 id
     * @param orgIds 授权组织 id 列表（去重；空表示清空授权）
     */
    void assignRoleOrgs(Long roleId, List<Long> orgIds);

    /**
     * 解析某用户的**有效组织/法人集合** = 其所有角色的并集（本表，经 {@code sys_user_role}）
     * ∪ 用户直授（{@code sys_user_org}，B7-1）。
     *
     * <p>这是「可选法人列表」与「SQL 过滤集」的唯一来源。<b>红线</b>：结果永远在授权集合内收敛
     * —— 调用方只能拿它做**减权**过滤，绝不能用它扩权。</p>
     *
     * @param userId 用户 id；为 null 时返回空集合
     */
    Set<Long> resolveEffectiveOrgIds(Long userId);
}
