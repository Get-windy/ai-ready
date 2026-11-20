package cn.aiedge.erp.b2b.service;

import cn.aiedge.erp.b2b.dto.ShopConfigVO;

import java.util.Map;

/**
 * 商城 C 端「店铺」服务。
 *
 * <p>只服务买家侧只读接口；管理端的店铺配置读写在 {@link MallAdminService}。</p>
 */
public interface MallShopService {

    /**
     * 当前访问店铺的对外配置（白名单字段）。
     *
     * <p>走 {@code MallGuestAccess.requireShop()} 统一准入：取不到店铺报 400、
     * 未开放游客报 403、无配置行 fail-closed。</p>
     */
    ShopConfigVO currentShopConfig();

    /**
     * 按「店铺编码」解析店铺（游客入口页 / 分享链接 / 二维码使用）。
     *
     * <p>编码支持三种写法，按顺序匹配：
     * ① 纯数字 = 租户 id；② {@code sys_tenant.tenant_code}（如 HZJDYPSH）；
     * ③ {@code tenant_shop_config.auth_domain}（如 mall.example.com）。</p>
     *
     * <p>返回 tenantId / shopName / allowGuest / guestShowPrice，供前端记住店铺后再发业务请求。
     * 找不到或店铺停用一律明确报错，不回落任何默认租户。</p>
     */
    Map<String, Object> resolveShop(String code);
}
