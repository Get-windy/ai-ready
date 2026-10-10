package cn.aiedge.org.service;

import cn.aiedge.common.result.PageResult;
import cn.aiedge.org.dto.OrgTreeNodeVO;
import cn.aiedge.org.dto.SysOrgQueryRequest;
import cn.aiedge.org.dto.SysOrgVO;
import cn.aiedge.org.entity.SysOrg;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 组织主数据服务（{@code sys_org}，B7-1）。
 */
public interface SysOrgService extends IService<SysOrg> {

    /** 组织分页列表（{@code pageNum/pageSize}）。 */
    PageResult<SysOrgVO> pageList(SysOrgQueryRequest request);

    /**
     * 组织树（仅 {@code sys_org}）。
     *
     * @param status 状态过滤（1 启用 / 0 停用）；null 不过滤
     */
    List<SysOrgVO> listTree(Integer status);

    /** 组织详情（含只读的「所属法人」名称）。 */
    SysOrgVO getDetail(Long id);

    /** 新建组织，返回新 id。 */
    Long create(SysOrgVO request);

    /** 更新组织（含改类型 / 改上级时的法人归属与层级路径级联维护）。 */
    void update(Long id, SysOrgVO request);

    /** 删除组织（引用保护：有子组织或已绑定用户则拒绝，改用停用）。 */
    void delete(Long id);

    /** 启停。 */
    void updateStatus(Long id, Integer status);

    /** 排序号。 */
    void updateSort(Long id, Integer sortNo);

    /** 移动组织到新的上级之下（防环 + 级联）。 */
    void move(Long id, Long targetParentId);

    /**
     * 法人归属解析：返回该组织所属法人的 {@code sys_org.id}。
     *
     * <p><b>一条查询定死、不靠遍历祖先猜</b>：{@code sys_org.legal_entity_id} 是服务端
     * 冗余维护好的列（新建 / 改父子关系时级联刷新），因此这里只读一行。
     * {@code COMPANY} 节点本身就是法人 ⇒ 返回自身 id。</p>
     *
     * @return 所属法人 id；组织处于任何法人之下时返回 null（顶层尚未挂 COMPANY）
     */
    Long resolveLegalEntityId(Long orgId);

    /**
     * 「组织 + 部门」合并树（A 案）。
     *
     * <p>两表各有自己的父子关系、且 {@code sys_department} 保持不动 ⇒ 合并树用一个
     * 虚拟根，其下同时挂「组织子树」与「部门子树」；返回单元素列表（根节点）。</p>
     *
     * @param status 组织状态过滤（仅作用于组织子树的根，null 不过滤）
     */
    List<OrgTreeNodeVO> mergedTree(Integer status);

    /** 编码是否已存在（新增校验）。 */
    boolean checkCodeExists(String code);

    /** 编码是否已存在（更新校验，排除自身）。 */
    boolean checkCodeExists(String code, Long excludeId);

    /** 直接子组织数（删除前的引用保护）。 */
    long countChildren(Long id);
}
