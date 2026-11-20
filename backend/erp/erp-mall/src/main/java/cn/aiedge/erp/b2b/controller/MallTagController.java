package cn.aiedge.erp.b2b.controller;

import cn.aiedge.erp.b2b.dao.ErpProductMallMapper;
import cn.aiedge.erp.b2b.dao.MallTagOption;
import cn.aiedge.erp.b2b.dao.MallTagOptionMapper;
import cn.aiedge.erp.b2b.dto.ApiResponse;
import cn.aiedge.erp.b2b.model.ShopConfig;
import cn.aiedge.erp.b2b.support.MallGuestAccess;
import cn.dev33.satoken.annotation.SaIgnore;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 商城 C 端「商品标签」接口（分类页顶部标签栏 + 商品卡角标）。
 *
 * <p><b>2026-11-20 修正两个问题</b>：</p>
 * <ol>
 *   <li><b>串租户</b>：原先查询没有 tenant_id 条件，靠 MyBatis 租户插件兜底；
 *       但游客没有登录会话，插件取不到会话租户 ⇒ 返回了所有租户的标签
 *       （系统租户 20 条 TAG_1.. 与业务租户 39 条重名混在一起）。现在显式按
 *       {@code requireShop()} 解析出的店铺租户过滤。</li>
 *   <li><b>下发预制占位标签</b>：{@code erp_mall_tag} 是管理端字典（TAG_1..TAG_n），
 *       同步后全部 status=1，但并未被商品使用，顾客会看到「标签1/标签2」。
 *       现改为以**在售商品的 product_tag（中文标签）实际使用情况**为准，
 *       按使用次数降序下发；只有当商品完全没有标签时，才回退到管理端启用标签。</li>
 * </ol>
 *
 * <p>刻意公开（{@code @SaIgnore} + SaToken 白名单 `/api/v1/mall/**`），
 * 准入统一由 {@code MallGuestAccess.requireShop()} 负责。</p>
 */
@SaIgnore
@RestController
@RequestMapping("/api/v1/mall/tags")
@Tag(name = "商城-商品标签", description = "标签下发（游客可达，用于分类页顶部标签栏与商品卡角标）")
@RequiredArgsConstructor
public class MallTagController {

    private final MallTagOptionMapper mallTagOptionMapper;
    private final ErpProductMallMapper erpProductMallMapper;
    private final MallGuestAccess guestAccess;
    private final org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @Operation(summary = "商品标签列表", description = "优先返回在售商品实际使用的标签（按使用次数降序），无商品标签时回退管理端启用标签")
    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        // 与商品/店铺配置同一套准入：未开通游客的店铺直接 403，不泄露标签
        ShopConfig config = guestAccess.requireShop();
        Long tenantId = config.getTenantId();

        // 标签列表无个性化数据，缓存 5 分钟；商品标签变化最迟 5 分钟后体现。
        String cacheKey = "mall:meta:tags:" + tenantId;
        try {
            String cached = stringRedisTemplate.opsForValue().get(cacheKey);
            if (cached != null) {
                return ApiResponse.success(objectMapper.readValue(cached,
                        new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {}));
            }
        } catch (Exception e) {
            // 缓存故障不影响业务，继续查库
        }

        // ① 在售商品实际使用的标签（product_tag 为逗号分隔的中文标签）
        List<Map<String, Object>> usage = erpProductMallMapper.selectProductTags(tenantId);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : usage) {
            Object value = row.get("tag_value");
            if (value == null) continue;
            int cnt = row.get("cnt") instanceof Number ? ((Number) row.get("cnt")).intValue() : 1;
            for (String raw : String.valueOf(value).split("[,，]")) {
                String name = raw.trim();
                if (!name.isEmpty()) {
                    counts.merge(name, cnt, Integer::sum);
                }
            }
        }
        if (!counts.isEmpty()) {
            List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
            entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
            List<Map<String, Object>> out = new ArrayList<>(entries.size());
            for (int i = 0; i < entries.size(); i++) {
                Map<String, Object> m = new LinkedHashMap<>();
                // 中文标签既是展示名也是标识：商品卡直接用 product_tag 渲染角标
                m.put("tagCode", entries.get(i).getKey());
                m.put("tagName", entries.get(i).getKey());
                m.put("sortOrder", i);
                m.put("productCount", entries.get(i).getValue());
                out.add(m);
            }
            return cacheAndReturn(cacheKey, out);
        }

        // ② 回退：管理端维护且启用的标签（仅当前店铺）
        List<MallTagOption> tags = mallTagOptionMapper.selectList(
                new LambdaQueryWrapper<MallTagOption>()
                        .eq(MallTagOption::getTenantId, tenantId)
                        .eq(MallTagOption::getStatus, 1)
                        .orderByAsc(MallTagOption::getSortOrder)
                        .orderByAsc(MallTagOption::getId));

        List<Map<String, Object>> out = tags.stream().map(t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tagCode", t.getTagCode());
            m.put("tagName", t.getTagName());
            m.put("sortOrder", t.getSortOrder());
            return m;
        }).collect(Collectors.toList());

        return cacheAndReturn(cacheKey, out);
    }

    /** 写入 5 分钟缓存后返回；缓存失败不影响响应。 */
    private ApiResponse<List<Map<String, Object>>> cacheAndReturn(String key, List<Map<String, Object>> out) {
        try {
            stringRedisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(out),
                    300, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            // 忽略缓存写失败
        }
        return ApiResponse.success(out);
    }
}
