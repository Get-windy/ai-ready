package cn.aiedge.org.service;

import cn.aiedge.org.dto.SysAccountingBookVO;
import cn.aiedge.org.entity.SysAccountingBook;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 账套服务（{@code sys_accounting_book}，B7-3 启用）。
 *
 * <p>红线：账套必须绑在法人（COMPANY）节点上；当前阶段一个租户只允许启用 1 个账套，
 * 其余先建结构、置为未启用。</p>
 */
public interface SysAccountingBookService extends IService<SysAccountingBook> {

    /**
     * 账套列表（单人单法人阶段通常仅 1 行；含只读的「所属法人名称」）。
     *
     * @param status 状态过滤（1 启用 / 0 停用）；null 不过滤
     */
    List<SysAccountingBookVO> listBooks(Integer status);

    /** 账套详情。 */
    SysAccountingBookVO getDetail(Long id);

    /** 新增账套，返回新 id。 */
    Long create(SysAccountingBookVO request);

    /** 编辑账套。 */
    void update(Long id, SysAccountingBookVO request);

    /**
     * 启停。启用时校验「当前阶段只允许启用 1 个账套」。
     */
    void updateStatus(Long id, Integer status);

    /** 删除账套（逻辑删除）。 */
    void delete(Long id);
}
