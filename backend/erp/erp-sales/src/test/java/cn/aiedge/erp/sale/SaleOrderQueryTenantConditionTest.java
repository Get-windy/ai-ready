package cn.aiedge.erp.sale;

import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.service.impl.SaleOrderServiceImpl;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 销售订单分页查询的**租户条件**回归测试（2026-10-02 实机踩到的静默故障）。
 *
 * <h3>踩到的是什么</h3>
 * <p>{@code SaleOrderController#page} 上 {@code tenantId} 是
 * {@code @RequestParam(required = false)}，而 {@code buildQueryWrapper} 原先写的是
 * **无条件** {@code wrapper.eq(SaleOrder::getTenantId, tenantId)} —— 不传时生成
 * {@code tenant_id IS NULL}，与多租户拦截器注入的 {@code tenant_id = <会话租户>}
 * 相 AND 后**恒空**。</p>
 *
 * <p>症状极像"这租户没数据"：接口返回 200、{@code total=0}。实测该租户库里有 51 张订单，
 * 不传 tenantId 返回 0、显式传了才返回 51。修法是条件式
 * {@code eq(tenantId != null, ...)}，把"不传"的语义交还给租户拦截器。</p>
 *
 * <h3>判定口径</h3>
 * <p>断言「不传 tenantId 时生成的 SQL 里**不出现** tenant_id」——
 * 这是行为的直接投影，不依赖 MP 内部实现细节：
 * 一旦有人把条件式 eq 改回无条件，SQL 里就会重新出现 tenant_id，测试立刻红。</p>
 */
class SaleOrderQueryTenantConditionTest {

    /**
     * 只测 {@code buildQueryWrapper} 这个**纯函数**（拼 wrapper，不碰库）。
     * {@code SaleOrderServiceImpl} 的构造器有 30 个依赖，手写 mock 全是噪声；
     * 用 {@code CALLS_REAL_METHODS} 的 mock 可以**绕过构造器**直接跑真实方法体。
     */
    private final SaleOrderServiceImpl service =
            org.mockito.Mockito.mock(SaleOrderServiceImpl.class, org.mockito.Mockito.CALLS_REAL_METHODS);

    /**
     * Lambda wrapper 里的 `SaleOrder::getTenantId` 会在**拼 SQL 时立刻解析列名**，
     * 而列名映射来自 MP 的 TableInfo 缓存 —— 纯单测（不起 Spring、不扫 Mapper）里没有它，
     * 直接跑会抛 `can not find lambda cache for this entity`。先手动预热一次。
     */
    @BeforeAll
    static void primeLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SaleOrder.class);
    }

    private static Map<String, Object> emptyFilters() {
        Map<String, Object> filters = new HashMap<>();
        filters.put("orderNo", "");
        filters.put("customerId", null);
        filters.put("status", null);
        filters.put("startDate", "");
        filters.put("endDate", "");
        return filters;
    }

    @Test
    @DisplayName("不传 tenantId：SQL 里不得出现 tenant_id（交给租户拦截器收口，而不是变成 IS NULL 恒空）")
    void omitsTenantConditionWhenTenantIdIsNull() {
        LambdaQueryWrapper<SaleOrder> wrapper = service.buildQueryWrapper(null, emptyFilters());
        String sql = wrapper.getTargetSql();
        assertThat(sql)
                .as("tenantId 为空时不能生成租户条件——否则会与租户拦截器注入的条件相 AND 而恒空")
                .doesNotContain("tenant_id");
    }

    @Test
    @DisplayName("传了 tenantId：仍要生成租户条件（平台超管的跨租户查询能力不能被削弱）")
    void keepsTenantConditionWhenTenantIdProvided() {
        LambdaQueryWrapper<SaleOrder> wrapper = service.buildQueryWrapper(42L, emptyFilters());
        assertThat(wrapper.getTargetSql())
                .as("显式传入 tenantId 时必须按它过滤")
                .contains("tenant_id");
    }

    @Test
    @DisplayName("可选筛选条件为空时不得混进 SQL（status/customerId/日期都不传 = 不加条件）")
    void ignoresBlankOptionalFilters() {
        LambdaQueryWrapper<SaleOrder> wrapper = service.buildQueryWrapper(null, emptyFilters());
        String sql = wrapper.getTargetSql();
        assertThat(sql).doesNotContain("status");
        assertThat(sql).doesNotContain("customer_id");
        assertThat(sql).doesNotContain("order_date");
    }
}
