package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.PartyCategory;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

public interface IPartyCategoryService extends IService<PartyCategory> {

    /**
     * 根据类型获取分类树
     */
    List<PartyCategory> getCategoryTree(Integer categoryType);

    /**
     * 根据类型获取分类列表
     */
    List<PartyCategory> getCategoryListByType(Integer categoryType);

    /**
     * 取「该分类 + 其全部后代分类」的 id 集合。
     *
     * <p>往来单位挂分类是**精确匹配**（`biz_party.category_id = ?`），而源系统把客户/供应商
     * 全部挂在**最末级分类**上 ⇒ 只传父分类 id 会一条都查不到（实测：点「餐饮客户」0 条、
     * 点「炸鸡小吃」307 条）。列表按分类过滤前必须先把 id 展开成「自身 + 后代」。</p>
     *
     * <p>分类表很小（本租户 74 条），所以一次取全、在内存里深度遍历，
     * <b>刻意不用递归 CTE</b> —— MyBatis-Plus 的多租户拦截器会对 CTE 注入错误别名
     * （见记忆 `user-permission-cte-tenant-interceptor-trap`）。</p>
     *
     * @return 永远非 null；categoryId 为 null 时返回空列表
     */
    List<Long> listSelfAndDescendantIds(Long categoryId);
}