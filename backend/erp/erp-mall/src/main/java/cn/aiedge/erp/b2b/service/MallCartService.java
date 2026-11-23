package cn.aiedge.erp.b2b.service;

import cn.aiedge.common.result.PageResult;
import cn.aiedge.erp.b2b.dto.CartAddRequest;
import cn.aiedge.erp.b2b.dto.CartDTO;

import java.util.List;

public interface MallCartService {

    List<CartDTO> getCart();

    /**
     * 管理端分页查询购物车（真实分页 SQL，非当前页口径）
     *
     * @param customerId     会员ID（精确，可空）
     * @param memberKeyword  会员关键字（店铺用户名/昵称/手机号/公司名，模糊，可空）
     * @param productKeyword 商品关键字（商品名称/商品编码，模糊，可空）
     */
    PageResult<CartDTO> pageCart(Integer pageNum, Integer pageSize, Long customerId,
                                 String memberKeyword, String productKeyword);

    CartDTO addToCart(CartAddRequest request);

    CartDTO updateCartItem(Long id, CartAddRequest request);

    void removeFromCart(Long id);

    /**
     * 批量删除购物车项（逻辑删除）
     *
     * @return 实际删除条数
     */
    int removeBatch(List<Long> ids);

    /**
     * 管理端：按 id 删除任意会员的购物车项（逻辑删除）。
     *
     * <p>与 {@link #removeFromCart(Long)} 的区别：**不做买家归属校验**（员工账号不是买家身份，
     * 无法满足 {@code customer_id = 当前买家}），只校验 {@code tenant_id} 与当前租户一致。</p>
     *
     * @throws cn.aiedge.common.exception.BusinessException 行不存在 → 404；跨租户 → 403
     */
    void removeFromCartForAdmin(Long id);

    /**
     * 管理端：批量删除购物车项（逻辑删除），不做买家归属校验，只保留当前租户的行。
     *
     * @return 实际删除条数（不存在的 id、其它租户的行被静默跳过）
     */
    int removeBatchForAdmin(List<Long> ids);

    void clearCart();

    void checkStock();
}
