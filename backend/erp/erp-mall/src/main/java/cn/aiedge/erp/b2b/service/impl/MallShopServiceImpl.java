package cn.aiedge.erp.b2b.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.dto.ShopConfigVO;
import cn.aiedge.erp.b2b.model.ShopConfig;
import cn.aiedge.erp.b2b.service.MallShopService;
import cn.aiedge.erp.b2b.support.MallGuestAccess;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商城 C 端店铺服务实现。
 *
 * <p>无缓存：店铺配置是单行小表（{@code tenant_shop_config}，一个租户一行），
 * 走主键/租户索引查询成本极低；加缓存反而要处理"后台改完 C 端看不到"的一致性问题。
 * 若后续压测显示需要，再做带失效的缓存。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MallShopServiceImpl implements MallShopService {

    private final MallGuestAccess guestAccess;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public ShopConfigVO currentShopConfig() {
        // 与商品列表/标签同一套准入（400 无法确定店铺 / 403 未开放游客 / fail-closed）
        ShopConfig config = guestAccess.requireShop();
        log.debug("下发店铺配置: tenantId={}, shopName={}", config.getTenantId(), config.getShopName());
        // 白名单构造：凭据类字段（appsecret / mch_key）永不出现在返回值里
        return ShopConfigVO.from(config);
    }

    @Override
    public Map<String, Object> resolveShop(String code) {
        if (code == null || code.isBlank()) {
            throw BusinessException.badRequest("请提供店铺编码");
        }
        String raw = code.trim();
        Long tenantId = null;

        // ① 纯数字 = 租户 id
        if (raw.matches("\\d+")) {
            try {
                tenantId = Long.parseLong(raw);
            } catch (NumberFormatException ignored) {
                tenantId = null;
            }
        }

        // ② 店铺编码（如 hzjd）——多租户商城的主标识，不依赖域名
        if (tenantId == null) {
            List<Long> ids = jdbcTemplate.queryForList(
                    "select tenant_id from tenant_shop_config where lower(shop_code) = lower(?) "
                            + "and deleted = 0 and status = 1 limit 1",
                    Long.class, raw);
            if (!ids.isEmpty()) {
                tenantId = ids.get(0);
            }
        }

        // ③ 租户编码（兼容旧链接，如 HZJDYPSH）
        if (tenantId == null) {
            List<Long> ids = jdbcTemplate.queryForList(
                    "select id from sys_tenant where lower(tenant_code) = lower(?) "
                            + "and deleted = 0 and status = 1 limit 1",
                    Long.class, raw);
            if (!ids.isEmpty()) {
                tenantId = ids.get(0);
            }
        }

        // ④ 商城域名（可选增强：企业租户绑定自己的域名）
        if (tenantId == null) {
            List<Long> ids = jdbcTemplate.queryForList(
                    "select tenant_id from tenant_shop_config where lower(auth_domain) = lower(?) "
                            + "and deleted = 0 and status = 1 limit 1",
                    Long.class, raw);
            if (!ids.isEmpty()) {
                tenantId = ids.get(0);
            }
        }

        if (tenantId == null) {
            throw BusinessException.badRequest("未找到店铺：" + raw);
        }

        ShopConfig config = guestAccess.shopConfig(tenantId);
        if (config == null) {
            throw BusinessException.badRequest("该店铺尚未开通商城：" + raw);
        }
        if (config.getStatus() != null && config.getStatus() != 1) {
            throw BusinessException.badRequest("该店铺已停用：" + raw);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tenantId", tenantId);
        result.put("shopName", config.getShopName());
        result.put("shopLogo", config.getShopLogo());
        result.put("allowGuest", config.getAllowGuest());
        result.put("guestShowPrice", config.getGuestShowPrice());
        result.put("shopEnabled", config.getShopEnabled());
        return result;
    }
}
