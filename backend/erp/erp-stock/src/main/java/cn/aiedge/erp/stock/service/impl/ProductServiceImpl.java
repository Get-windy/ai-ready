package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.base.security.UserDataScopeFilter;
import cn.aiedge.base.service.SysConfigService;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.stock.dto.BatchPriceUpdateDTO;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.enums.InventoryModeDefaults;
import cn.aiedge.erp.stock.entity.ProductCategory;
import cn.aiedge.erp.stock.entity.ProductGradePrice;
import cn.aiedge.erp.stock.entity.ProductUnit;
import cn.aiedge.erp.stock.mapper.ProductCategoryMapper;
import cn.aiedge.erp.stock.mapper.ProductGradePriceMapper;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.ProductUnitMapper;
import cn.aiedge.erp.stock.service.ProductService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 产品ServiceImpl
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProductServiceImpl extends ServiceImpl<ProductMapper, Product> implements ProductService {

    private final ProductCategoryMapper productCategoryMapper;
    private final ProductGradePriceMapper productGradePriceMapper;
    private final ProductUnitMapper productUnitMapper;
    private final cn.aiedge.erp.stock.service.ProductShieldService productShieldService;
    private final cn.aiedge.erp.stock.mapper.ProductImageMapper productImageMapper;
    private final cn.aiedge.erp.stock.service.ProductImageStorageService productImageStorageService;
    /** 审计 E3：删除前的引用检查需要按 information_schema 动态拼查引用表，走原生 SQL */
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    /** 租户配置：inventory.mode 作为「新建商品」的默认特性来源（不回溯存量商品） */
    private final SysConfigService sysConfigService;
    /** 商品特性守卫：关闭批次/序列号特性前检查是否还有存量库存 */
    private final ProductFeatureValidator productFeatureValidator;
    /** 操作员对象级数据权限（product 维度：能看/能选哪些商品） */
    private final UserDataScopeFilter userDataScopeFilter;

    @Override
    public List<Product> getProductList() {
        QueryWrapper<Product> wrapper = new QueryWrapper<Product>()
                .eq("deleted", 0);
        // 商品数据权限：product 维度配置了授权清单时只返回被授权的商品；
        // 未配置（allowedIds 返回 null）或清单为空 ⇒ 不加任何条件，避免把列表打成空。
        List<Long> allowedProductIds = productScopeIds();
        if (!allowedProductIds.isEmpty()) {
            wrapper.in("id", allowedProductIds);
        }
        wrapper.orderByDesc("create_time").orderByDesc("id");
        return this.list(wrapper);
    }

    /**
     * 当前登录操作员在 product 维度被授权的商品 ID。
     *
     * <p><b>返回空集合 = 不限制</b>：{@link UserDataScopeFilter#allowedIds(String)} 在该维度
     * 未配置时返回 {@code null}，配置了空清单同样按「未配置」处理 —— 调用方只有拿到非空集合
     * 才追加 {@code id IN (...)}，否则绝不能把商品列表（或分页 total）打成空。</p>
     */
    private List<Long> productScopeIds() {
        Set<String> allowed = userDataScopeFilter.allowedIds("product");
        if (allowed == null || allowed.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> ids = new ArrayList<>(allowed.size());
        for (String raw : allowed) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                ids.add(Long.valueOf(raw.trim()));
            } catch (NumberFormatException e) {
                // 配置里的脏值跳过：不能让一行非法 id 把整个商品列表打成 500
                log.warn("[商品数据权限] 忽略非法商品ID: {}", raw);
            }
        }
        return ids;
    }

    @Override
    public IPage<Product> getProductPage(Long categoryId, String keyword, String status,
                                          String brand, String industryCategory,
                                          String createTimeStart, String createTimeEnd,
                                          Integer useCoupon, Integer isStandardProduct,
                                          String productType, Integer mallShelfStatus,
                                          String productTag, String unitDisplayType, Integer unitDisplay,
                                          Integer pageNum, Integer pageSize) {
        Page<Product> page = new Page<>(pageNum != null ? pageNum : 1, pageSize != null ? pageSize : 20);

        QueryWrapper<Product> wrapper = new QueryWrapper<Product>();

        // 分类筛选（包含所有子分类）
        if (categoryId != null && categoryId > 0) {
            List<Long> categoryIds = collectDescendantCategoryIds(categoryId);
            if (categoryIds.size() == 1) {
                wrapper.eq("p.category_id", categoryIds.get(0));
            } else {
                wrapper.in("p.category_id", categoryIds);
            }
        }

        // 关键字搜索(单框多字段：商品名称/货号/条码/规格/型号，对标查询区口径)
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like("p.product_name", keyword)
                    .or()
                    .like("p.product_code_alias", keyword)
                    .or()
                    .like("p.product_code", keyword)
                    .or()
                    .like("p.barcode", keyword)
                    .or()
                    .like("p.spec", keyword)
                    .or()
                    .like("p.model", keyword)
                    .or()
                    .like("p.brand", keyword));
        }

        // 状态筛选
        if (StringUtils.hasText(status)) {
            // 前端口径是 ENABLED/DISABLED，而 erp_product.status 存的是 '1'/'0' —— 必须翻译。
            // 不翻译的表现是**静默查不到**：列表传 status=ENABLED 时命中 0 行，
            // 而库里 enabled 的行有 2199 条（2026-10-14 实测），界面上就是"筛选一下列表就空了"。
            wrapper.eq("p.status", productStatusOf(status));
        }

        // 品牌筛选
        if (StringUtils.hasText(brand)) {
            wrapper.like("p.brand", brand);
        }

        // 行业类别筛选
        if (StringUtils.hasText(industryCategory)) {
            wrapper.eq("p.industry_category", industryCategory);
        }

        // 创建日期范围筛选
        if (StringUtils.hasText(createTimeStart)) {
            wrapper.ge("p.create_time", parseLocalDateToStartOfDay(createTimeStart));
        }
        if (StringUtils.hasText(createTimeEnd)) {
            wrapper.lt("p.create_time", parseLocalDateToNextDayStart(createTimeEnd));
        }

        // 使用优惠券筛选
        if (useCoupon != null) {
            wrapper.eq("p.use_coupon", useCoupon);
        }

        // 是否标品筛选
        if (isStandardProduct != null) {
            wrapper.eq("p.is_standard_product", isStandardProduct);
        }

        // 产品类型筛选
        if (StringUtils.hasText(productType)) {
            wrapper.eq("p.product_type", productType);
        }

        // 商城上架状态筛选
        if (mallShelfStatus != null) {
            wrapper.eq("p.mall_shelf_status", mallShelfStatus);
        }

        // 商品标签筛选（对标查询区固定项）：erp_product.mall_tags 是逗号分隔的槽位编码串
        // （TAG_1..TAG_20，见 V11.161.0），按「整槽位包含」匹配 ——
        // 刻意不用裸 LIKE '%TAG_1%'：那会误命中 TAG_10..TAG_19（20 槽位下 10/19 概率）。
        // 表达式内无拼接用户输入，值走 {0} 参数绑定。
        if (StringUtils.hasText(productTag)) {
            wrapper.apply("(',' || REPLACE(COALESCE(p.mall_tags, ''), ' ', '') || ',') LIKE {0}",
                    "%," + productTag.trim() + ",%");
        }

        // 单位显示类型筛选（对标查询区固定项）：**单位粒度**类型
        // erp_product_unit.unit_display_type（V11.361.8 建列 / V11.361.9 按对标实测改正取值口径：
        // -1=全部 / 0=只显示常用单位 / 1=只显示小单位 / 2=只显示中/大单位）。
        // 先反查命中单位所属商品ID集合，再 IN 到商品主表。
        if (StringUtils.hasText(unitDisplayType)) {
            String normalizedType = normalizeUnitDisplayType(unitDisplayType);
            if (normalizedType == null) {
                // 兼容历史二元写法：SHOW≈-1（全部单位显示）；HIDE 在单位粒度 4 值域中无对应（不编造枚举）
                Boolean legacyFlag = parseLegacyDisplayFlag(unitDisplayType);
                if (Boolean.TRUE.equals(legacyFlag)) {
                    normalizedType = UNIT_DISPLAY_TYPE_ALL;
                } else if (Boolean.FALSE.equals(legacyFlag)) {
                    throw new IllegalArgumentException(
                            "单位显示类型不支持 HIDE/隐藏（单位粒度 4 值域无「隐藏」项）；"
                                    + "「是否在商城显示」请用商品级「单位显示」条件 unitDisplay=0");
                }
            }
            if (normalizedType == null) {
                throw new IllegalArgumentException(
                        "单位显示类型取值非法: " + unitDisplayType + "（仅支持 -1/0/1/2）");
            }
            // -1=全部：不额外加粒度条件（保留 NULL=未显式设置 的行，与对标下拉「全部」语义一致）
            if (!UNIT_DISPLAY_TYPE_ALL.equals(normalizedType)) {
                LambdaQueryWrapper<ProductUnit> hitUnits = new LambdaQueryWrapper<>();
                hitUnits.select(ProductUnit::getProductId);
                hitUnits.eq(ProductUnit::getUnitDisplayType, normalizedType);
                hitUnits.eq(ProductUnit::getDeleted, 0);
                List<Long> hitProductIds = productUnitMapper.selectList(hitUnits).stream()
                        .map(ProductUnit::getProductId)
                        .filter(java.util.Objects::nonNull)
                        .distinct()
                        .collect(Collectors.toList());
                if (hitProductIds.isEmpty()) {
                    // 无任何单位命中：直接返回空页，避免 IN () 触发 SQL 语法错误，也省一次主表查询
                    page.setRecords(Collections.emptyList());
                    page.setTotal(0);
                    return page;
                }
                wrapper.in("p.id", hitProductIds);
            }
        }

        // 单位显示（商品级整品开关）筛选：erp_product.unit_display（V11.361.3）
        if (unitDisplay != null) {
            wrapper.eq("p.unit_display", unitDisplay);
        }

        // 商品数据权限（查询层过滤）：product 维度配置了授权清单时追加 p.id IN (...)，
        // 条件由 wrapper 带入分页 SQL 的 COUNT，因此 total 与列表口径一致；
        // 未配置（allowedIds 返回 null）或清单为空 ⇒ 不加任何条件（见 UserDataScopeFilter）。
        List<Long> allowedProductIds = productScopeIds();
        if (!allowedProductIds.isEmpty()) {
            wrapper.in("p.id", allowedProductIds);
        }

        IPage<Product> result = baseMapper.selectProductPage(page, wrapper);
        fillStockSummary(result.getRecords());
        fillGradePriceMap(result);
        fillUnitDerivedFields(result.getRecords());
        fillProductImage(result.getRecords());
        return result;
    }

    /** 图片视图URL前缀（与图片管理模块 ProductImageServiceImpl.VIEW_PREFIX 保持一致） */
    private static final String IMAGE_VIEW_PREFIX = "/api/erp/md/image/view/";

    /**
     * 补齐当前页商品的可用库存汇总。
     * <p>
     * 原实现把汇总放在分页 SQL 的派生表里（对 erp_stock **全表** GROUP BY），每次请求都要
     * 聚合整张库存表；改为只对当前页商品 ID 批量查一次，聚合行数从「全表」降到「当前页 20 个商品」。
     * 口径与原派生表一致：SUM 为空取 0，默认仓库名取可用量最大那条库存的仓库名（无库存行时为 null）。
     */
    private void fillStockSummary(List<Product> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        List<Long> productIds = new ArrayList<>();
        Map<Long, Product> productById = new HashMap<>();
        for (Product p : records) {
            productIds.add(p.getId());
            productById.put(p.getId(), p);
            // 与原 SQL 的 COALESCE(st.available_stock, 0) 对齐：无库存行时可用量为 0
            p.setAvailableStock(BigDecimal.ZERO);
            p.setDefaultWarehouseName(null);
        }

        List<Map<String, Object>> rows = baseMapper.selectStockSummaryByProductIds(productIds);
        if (rows == null) {
            return;
        }
        for (Map<String, Object> row : rows) {
            Object pid = row.get("product_id");
            Object stock = row.get("available_stock");
            Object warehouse = row.get("default_warehouse_name");
            if (pid == null) {
                continue;
            }
            Product product = productById.get(((Number) pid).longValue());
            if (product == null) {
                continue;
            }
            product.setAvailableStock(stock == null ? BigDecimal.ZERO : new BigDecimal(stock.toString()));
            product.setDefaultWarehouseName(warehouse != null ? warehouse.toString() : null);
        }
    }

    /**
     * 修正商品图片列：image_url 指向的图片若已被删除/不存在，则回退到该商品当前有效的主图（其次任意有效图），
     * 都没有则置空。避免前端 img 直接 404（图片管理里删除/更换图片不会回写 product.image_url）。
     */
    private void fillProductImage(List<Product> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        // 1) 当前 image_url 指向的图片（需同时满足：记录未软删 + 物理文件存在）
        Map<Long, Long> productToImageId = new HashMap<>();
        List<Long> imageIds = new ArrayList<>();
        for (Product p : records) {
            Long imageId = parseViewImageId(p.getImageUrl());
            if (imageId != null) {
                productToImageId.put(p.getId(), imageId);
                imageIds.add(imageId);
            }
        }
        Set<Long> usableImageIds = new HashSet<>();
        if (!imageIds.isEmpty()) {
            for (cn.aiedge.erp.stock.entity.ProductImage img : loadImagesByIds(imageIds)) {
                if (productImageStorageService.exists(img.getFilePath())) {
                    usableImageIds.add(img.getId());
                }
            }
        }

        // 2) 需要回退的商品（url 为空 / 图片已软删 / 文件已被清理）
        List<Long> needFallback = new ArrayList<>();
        for (Product p : records) {
            Long imageId = productToImageId.get(p.getId());
            if (imageId == null || !usableImageIds.contains(imageId)) {
                needFallback.add(p.getId());
            }
        }

        // 3) 回退候选：优先主图，其次按排序取第一个物理文件存在的图片
        Map<Long, Long> fallbackImageId = new HashMap<>();
        if (!needFallback.isEmpty()) {
            Map<Long, List<cn.aiedge.erp.stock.entity.ProductImage>> byProduct = new HashMap<>();
            for (cn.aiedge.erp.stock.entity.ProductImage img : loadImagesByProductIds(needFallback)) {
                byProduct.computeIfAbsent(img.getProductId(), k -> new ArrayList<>()).add(img);
            }
            for (Map.Entry<Long, List<cn.aiedge.erp.stock.entity.ProductImage>> e : byProduct.entrySet()) {
                for (cn.aiedge.erp.stock.entity.ProductImage img : e.getValue()) {
                    if (productImageStorageService.exists(img.getFilePath())) {
                        fallbackImageId.put(e.getKey(), img.getId());
                        break;
                    }
                }
            }
        }

        // 4) 写回：无效引用一律置空或替换为可用图，保证列表里不会出现必然 404 的地址
        for (Product p : records) {
            Long imageId = productToImageId.get(p.getId());
            if (imageId != null && usableImageIds.contains(imageId)) {
                continue;
            }
            Long fallbackId = fallbackImageId.get(p.getId());
            p.setImageUrl(fallbackId == null ? null : IMAGE_VIEW_PREFIX + fallbackId);
        }
    }

    private List<cn.aiedge.erp.stock.entity.ProductImage> loadImagesByIds(List<Long> imageIds) {
        LambdaQueryWrapper<cn.aiedge.erp.stock.entity.ProductImage> w = new LambdaQueryWrapper<>();
        w.in(cn.aiedge.erp.stock.entity.ProductImage::getId, imageIds);
        w.eq(cn.aiedge.erp.stock.entity.ProductImage::getDeleted, 0);
        return productImageMapper.selectList(w);
    }

    private List<cn.aiedge.erp.stock.entity.ProductImage> loadImagesByProductIds(List<Long> productIds) {
        LambdaQueryWrapper<cn.aiedge.erp.stock.entity.ProductImage> fw = new LambdaQueryWrapper<>();
        fw.in(cn.aiedge.erp.stock.entity.ProductImage::getProductId, productIds);
        fw.eq(cn.aiedge.erp.stock.entity.ProductImage::getDeleted, 0);
        fw.orderByDesc(cn.aiedge.erp.stock.entity.ProductImage::getIsMain);
        fw.orderByAsc(cn.aiedge.erp.stock.entity.ProductImage::getSortNo);
        fw.orderByDesc(cn.aiedge.erp.stock.entity.ProductImage::getId);
        return productImageMapper.selectList(fw);
    }

    /** 从 /api/erp/md/image/view/{id} 形式的地址中解析图片ID，非该形式返回 null */
    private static Long parseViewImageId(String imageUrl) {
        if (imageUrl == null || !imageUrl.contains(IMAGE_VIEW_PREFIX)) {
            return null;
        }
        String tail = imageUrl.substring(imageUrl.indexOf(IMAGE_VIEW_PREFIX) + IMAGE_VIEW_PREFIX.length());
        int slash = tail.indexOf('/');
        if (slash >= 0) {
            tail = tail.substring(0, slash);
        }
        int q = tail.indexOf('?');
        if (q >= 0) {
            tail = tail.substring(0, q);
        }
        try {
            return Long.valueOf(tail.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 批量填充**单位维度派生字段**（一次查询取回分页内所有商品的单位行）：
     *
     * <ol>
     *   <li>单位换算关系描述（如 "1箱=12袋；1中包=6袋"）—— 列表「换算关系」列；</li>
     *   <li>「预设进价」(presetPurchasePrice) —— 取**基本单位**的
     *       erp_product_unit.preset_purchase_price；无基本单位行时取 sort_order 最小的单位行；
     *       该值仍为空时回退商品级 erp_product.purchase_price（商品导入/档案维护写的商品级值）。</li>
     *   <li>「单位显示类型」(unitDisplayType) —— 取**基本单位**的
     *       erp_product_unit.unit_display_type（-1=全部 / 0=只显示常用单位 / 1=只显示小单位 /
     *       2=只显示中/大单位，V11.361.8 建列、V11.361.9 按对标实测改正）；多单位时以基本单位为
     *       代表值回显，各单位真实取值仍独立存储。</li>
     * </ol>
     */
    private void fillUnitDerivedFields(List<Product> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        List<Long> productIds = new ArrayList<>();
        for (Product p : records) {
            productIds.add(p.getId());
        }
        LambdaQueryWrapper<ProductUnit> unitWrapper = new LambdaQueryWrapper<>();
        unitWrapper.in(ProductUnit::getProductId, productIds);
        unitWrapper.eq(ProductUnit::getDeleted, 0);
        unitWrapper.orderByAsc(ProductUnit::getSortOrder);
        List<ProductUnit> units = productUnitMapper.selectList(unitWrapper);

        Map<Long, List<ProductUnit>> byProduct = new HashMap<>();
        for (ProductUnit u : units) {
            byProduct.computeIfAbsent(u.getProductId(), k -> new ArrayList<>()).add(u);
        }
        for (Product p : records) {
            List<ProductUnit> list = byProduct.get(p.getId());
            if (list == null || list.isEmpty()) {
                p.setConversionRelation(null);
                if (p.getUnit() == null) {
                    p.setUnit(null);
                }
                // 无单位行：预设进价回退商品级，单位显示类型置空（前端按商品级 unit_display 兜底）
                p.setPresetPurchasePrice(p.getPurchasePrice());
                p.setUnitDisplayType(null);
                continue;
            }
            ProductUnit baseUnit = null;
            for (ProductUnit u : list) {
                if (u.getIsBaseUnit() != null && u.getIsBaseUnit() == 1) {
                    baseUnit = u;
                    break;
                }
            }
            if (baseUnit == null) {
                baseUnit = list.get(0);
            }
            String baseName = baseUnit.getUnitName();
            if (p.getUnit() == null || p.getUnit().isEmpty()) {
                p.setUnit(baseName);
            }
            StringBuilder sb = new StringBuilder();
            for (ProductUnit u : list) {
                if (u.getIsBaseUnit() != null && u.getIsBaseUnit() == 1) {
                    continue;
                }
                if (u.getUnitName() == null) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("；");
                }
                BigDecimal rate = u.getConversionRate() != null ? u.getConversionRate() : BigDecimal.ONE;
                sb.append("1").append(u.getUnitName()).append("=")
                        .append(rate.stripTrailingZeros().toPlainString()).append(baseName);
            }
            p.setConversionRelation(sb.length() > 0 ? sb.toString() : "1" + baseName);

            // 预设进价：基本单位优先，空则回退商品级 purchase_price
            BigDecimal preset = baseUnit.getPresetPurchasePrice();
            p.setPresetPurchasePrice(preset != null ? preset : p.getPurchasePrice());
            // 单位显示类型：基本单位的单位级取值（可为 NULL，前端按商品级兜底）
            p.setUnitDisplayType(baseUnit.getUnitDisplayType());
        }
    }

    /**
     * 为分页结果批量填充等级价格。
     * 优先取产品级别价格（unitId IS NULL），若没有则取基本单位（isBaseUnit=1）的价格。
     */
    private void fillGradePriceMap(IPage<Product> pageResult) {
        List<Product> records = pageResult.getRecords();
        if (records == null || records.isEmpty()) {
            return;
        }

        List<Long> productIds = new ArrayList<>();
        for (Product p : records) {
            productIds.add(p.getId());
        }

        // 1) 查询产品级别等级价格（unitId IS NULL）
        LambdaQueryWrapper<ProductGradePrice> levelWrapper = new LambdaQueryWrapper<>();
        levelWrapper.in(ProductGradePrice::getProductId, productIds);
        levelWrapper.eq(ProductGradePrice::getDeleted, 0);
        levelWrapper.eq(ProductGradePrice::getIsActive, 1);
        levelWrapper.isNull(ProductGradePrice::getUnitId);
        List<ProductGradePrice> productLevelPrices = productGradePriceMapper.selectList(levelWrapper);

        Map<Long, Map<String, BigDecimal>> priceMap = new HashMap<>();
        for (ProductGradePrice gp : productLevelPrices) {
            priceMap.computeIfAbsent(gp.getProductId(), k -> new HashMap<>())
                    .putIfAbsent(gp.getGradeCode(),
                            gp.getGradePrice() != null ? gp.getGradePrice() : BigDecimal.ZERO);
        }

        // 2) 查询基本单位（含单位标准等级价列，作为最终回退口径）
        LambdaQueryWrapper<ProductUnit> unitWrapper = new LambdaQueryWrapper<>();
        unitWrapper.in(ProductUnit::getProductId, productIds);
        unitWrapper.eq(ProductUnit::getIsBaseUnit, 1);
        unitWrapper.eq(ProductUnit::getDeleted, 0);
        unitWrapper.select(ProductUnit::getId, ProductUnit::getProductId,
                ProductUnit::getGradePrice1, ProductUnit::getGradePrice2,
                ProductUnit::getGradePrice3, ProductUnit::getGradePrice4,
                ProductUnit::getGradePrice5, ProductUnit::getGradePrice6,
                ProductUnit::getGradePrice7, ProductUnit::getGradePrice8);
        List<ProductUnit> baseUnits = productUnitMapper.selectList(unitWrapper);

        List<Long> needFallback = new ArrayList<>();
        Map<Long, Long> productIdToBaseUnitId = new HashMap<>();
        Map<Long, ProductUnit> productIdToBaseUnit = new HashMap<>();
        for (ProductUnit bu : baseUnits) {
            productIdToBaseUnitId.put(bu.getProductId(), bu.getId());
            productIdToBaseUnit.put(bu.getProductId(), bu);
            if (!priceMap.containsKey(bu.getProductId())) {
                needFallback.add(bu.getProductId());
            }
        }

        // 3) 回退：查询基本单位的等级价格
        if (!needFallback.isEmpty()) {
            List<Long> relevantUnitIds = new ArrayList<>();
            for (Long pid : needFallback) {
                Long uid = productIdToBaseUnitId.get(pid);
                if (uid != null) {
                    relevantUnitIds.add(uid);
                }
            }

            if (!relevantUnitIds.isEmpty()) {
                LambdaQueryWrapper<ProductGradePrice> buWrapper = new LambdaQueryWrapper<>();
                buWrapper.in(ProductGradePrice::getUnitId, relevantUnitIds);
                buWrapper.eq(ProductGradePrice::getDeleted, 0);
                buWrapper.eq(ProductGradePrice::getIsActive, 1);
                List<ProductGradePrice> baseUnitPrices = productGradePriceMapper.selectList(buWrapper);

                Map<Long, Long> unitIdToProductId = new HashMap<>();
                for (Map.Entry<Long, Long> entry : productIdToBaseUnitId.entrySet()) {
                    unitIdToProductId.put(entry.getValue(), entry.getKey());
                }

                for (ProductGradePrice gp : baseUnitPrices) {
                    Long pid = unitIdToProductId.get(gp.getUnitId());
                    if (pid != null) {
                        Map<String, BigDecimal> m = priceMap.get(pid);
                        if (m == null) {
                            m = new HashMap<>();
                            priceMap.put(pid, m);
                        }
                        m.putIfAbsent(gp.getGradeCode(),
                                gp.getGradePrice() != null ? gp.getGradePrice() : BigDecimal.ZERO);
                    }
                }
            }
        }

        // 4) 最终回退：基本单位表的单位标准等级价列（商品表单「商品单位」维护）
        for (Product product : records) {
            Map<String, BigDecimal> m = priceMap.get(product.getId());
            if (m == null || m.isEmpty()) {
                ProductUnit bu = productIdToBaseUnit.get(product.getId());
                if (bu != null) {
                    m = baseUnitGradePrices(bu);
                }
            }
            product.setGradePriceMap(m != null ? m : Collections.<String, BigDecimal>emptyMap());
        }
    }

    /** 从基本单位的 grade_price_1..8 列构造等级价 Map（key=GRADE_1..8） */
    private Map<String, BigDecimal> baseUnitGradePrices(ProductUnit unit) {
        BigDecimal[] prices = new BigDecimal[]{
                unit.getGradePrice1(), unit.getGradePrice2(), unit.getGradePrice3(), unit.getGradePrice4(),
                unit.getGradePrice5(), unit.getGradePrice6(), unit.getGradePrice7(), unit.getGradePrice8()
        };
        Map<String, BigDecimal> map = new HashMap<>();
        for (int i = 0; i < prices.length; i++) {
            if (prices[i] != null) {
                map.put("GRADE_" + (i + 1), prices[i]);
            }
        }
        return map;
    }

    @Override
    public Product getProductDetail(Long id) {
        Product product = baseMapper.selectProductDetail(id);
        if (product != null) {
            fillProductImage(java.util.Collections.singletonList(product));
        }
        return product;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean createProduct(Product product) {
        if (product.getStatus() == null) {
            product.setStatus("ENABLED");
        }
        if (product.getProductType() == null) {
            product.setProductType("SINGLE");
        }
        // 租户「库存管理模式」只作为**新建商品**的默认特性来源：
        // 仅在三个开关为 null 时填充，显式传值（含显式 0）一律尊重；
        // update 路径不调用本方法，因此绝不回溯修改存量商品。
        // 非法/空配置由 InventoryModeDefaults 退化为 SKU 并记录 warning。
        InventoryModeDefaults.apply(product, sysConfigService.getValue("inventory.mode", "SKU"));
        // 货号为空时按对标规则自动生成 SP + 时间戳36进制大写
        if (!StringUtils.hasText(product.getProductCodeAlias())) {
            product.setProductCodeAlias("SP" + Long.toString(System.currentTimeMillis(), 36).toUpperCase());
        }
        // product_code 为库表 NOT NULL 列：未传时取货号
        if (!StringUtils.hasText(product.getProductCode())) {
            product.setProductCode(product.getProductCodeAlias());
        }
        // 审计 E1（P0）：交互式建档**不再「重名即静默追加 -2 / -3 后缀」**。
        // 取舍理由（按优先级）：
        // ① 编码是用户可见、可被外部系统（条码/对账/接口）引用的业务主键，"唯一"是它的语义；
        //    静默改写会让用户以为建的是 A、库里却是 A-2，且把编码唯一性失效这件事藏起来。
        // ② 用户输入不可被系统偷偷改掉 —— 因此交互路径改为**明确拒绝**（400），
        //    错误文案直接给出冲突的编码，由用户自己决定换编码还是去改已有档案。
        // ③ 批量/导入建档（importFromExcel / importFromCsv）**与交互路径同口径**：
        //    编码冲突即拒绝、该行不落库，由调用方把"第 N 行：编码 X 已存在"计入 errors 回传。
        //    2026-10-02 口径返工（第二批指令 T3 / V11.584）：**不再自动追加 -2/-3 后缀** ——
        //    静默改名会把"编码重复"这个应当暴露的问题掩盖成一批脏编码（本库已产生 44 条）。
        // ⚠️ 唯一性以「同租户 + 未删除」为准：本 count 走 MyBatis-Plus，
        //    租户插件会自动注入 tenant_id = 会话租户，与下方 V11.584.0 的部分唯一索引同口径。
        assertProductCodeAvailable(product.getProductCode());
        // 验证分类是否存在
        if (product.getCategoryId() != null && product.getCategoryId() > 0) {
            ProductCategory category = productCategoryMapper.selectById(product.getCategoryId());
            if (category == null || category.getDeleted() != 0) {
                throw new RuntimeException("所属分类不存在或已删除");
            }
        }
        return save(product);
    }

    /**
     * 商品编码占用校验（审计 E1）：编码已存在即抛 400，**绝不静默改写用户输入**。
     *
     * <p>校验口径 = 同租户 + 未删除。{@code count} 经 MyBatis-Plus 执行，租户插件会自动补
     * {@code tenant_id = 会话租户}；与 {@code V11.584.0} 的部分唯一索引
     * {@code (tenant_id, product_code) WHERE deleted = 0} 完全一致，不存在"应用层查不到、
     * 数据库层撞键"的口径差。</p>
     *
     * <p>⚠️ 已知边界：当编码与货号**都**为空、由系统按 {@code SP + 时间戳36进制} 生成时，
     * 同一毫秒内的两次建档可能撞同一个生成值。此时同样报 400（提示该编码已存在），
     * 用户改一下编码即可 —— 宁可让用户看见并重试，也不要在用户不知情的情况下换掉编码。</p>
     */
    private void assertProductCodeAvailable(String code) {
        if (!StringUtils.hasText(code)) {
            return;
        }
        if (this.count(new QueryWrapper<Product>().eq("product_code", code).eq("deleted", 0)) > 0) {
            throw BusinessException.badRequest("编码 " + code + " 已存在，请更换商品编码或货号");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateProduct(Product product) {
        // 中途关闭特性守卫（2026-10-16）：
        // 旧记录仍开着批次/序列号管理、本次明确传 0 时，若还有批次可用量或活跃序列号，
        // 拒绝关闭，避免"特性已关、批次账/序列号仍在"的孤儿数据。
        // 只比较非 null 的新值（未传 = 不修改）；旧 0 → 新 1 一律允许，不回溯。
        if (product != null && product.getId() != null) {
            Product before = getById(product.getId());
            productFeatureValidator.assertCanDisableFeatures(before, product);
        }
        return updateById(product);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateProductStatus(Long id, String status) {
        Product product = new Product();
        product.setId(id);
        // 落库前归一成 '1'/'0'：否则前端传 ENABLED 就会写进一个非规范值，
        // 与库里的 '1' 并存 —— 之后按 ENABLED 筛选（读侧已翻译成 '1'）就找不到它。
        // 认不出来的值仍原样落库，不改写既有调用方的语义。
        product.setStatus(productStatusOf(status));
        return updateById(product);
    }

    @Override
    public List<Product> exportList(Long categoryId, String keyword, String status,
                                      String brand, String industryCategory,
                                      String createTimeStart, String createTimeEnd,
                                      Integer useCoupon, Integer isStandardProduct) {
        QueryWrapper<Product> wrapper = new QueryWrapper<Product>()
                .eq("deleted", 0);

        if (categoryId != null && categoryId > 0) {
            List<Long> categoryIds = collectDescendantCategoryIds(categoryId);
            wrapper.in("category_id", categoryIds);
        }

        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like("product_code", keyword)
                    .or()
                    .like("product_name", keyword)
                    .or()
                    .like("spec", keyword)
                    .or()
                    .like("barcode", keyword));
        }

        if (StringUtils.hasText(status)) {
            wrapper.eq("status", productStatusOf(status));
        }

        if (StringUtils.hasText(brand)) {
            wrapper.like("brand", brand);
        }

        if (StringUtils.hasText(industryCategory)) {
            wrapper.eq("industry_category", industryCategory);
        }

        if (StringUtils.hasText(createTimeStart)) {
            wrapper.ge("create_time", parseLocalDateToStartOfDay(createTimeStart));
        }
        if (StringUtils.hasText(createTimeEnd)) {
            wrapper.lt("create_time", parseLocalDateToNextDayStart(createTimeEnd));
        }

        if (useCoupon != null) {
            wrapper.eq("use_coupon", useCoupon);
        }

        if (isStandardProduct != null) {
            wrapper.eq("is_standard_product", isStandardProduct);
        }

        // 商品数据权限：导出同样只导出被授权的商品（未配置 / 清单为空 ⇒ 全量）
        List<Long> allowedProductIds = productScopeIds();
        if (!allowedProductIds.isEmpty()) {
            wrapper.in("id", allowedProductIds);
        }

        wrapper.orderByDesc("create_time").orderByDesc("id");
        List<Product> rows = this.list(wrapper);
        fillProductImage(rows);
        return rows;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean batchUpdateStatus(List<Long> ids, String status) {
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        // 商城上架/下架：商品上架页批量按钮以 ON_SHELF / OFF_SHELF 调用本端点，
        // 落 erp_product.mall_shelf_status（1上架 / 0下架），与 /batch-shelf 同口径，不新增列
        Integer shelfStatus = shelfStatusOf(status);
        if (shelfStatus != null) {
            return batchUpdateShelfStatus(ids, shelfStatus) > 0;
        }
        List<Product> batch = ids.stream().map(id -> {
            Product p = new Product();
            p.setId(id);
            // 同 updateProductStatus：归一成 '1'/'0'，别把 ENABLED 这种前端口径写进库里
            p.setStatus(productStatusOf(status));
            return p;
        }).collect(Collectors.toList());
        return updateBatchById(batch);
    }

    /** 上架/下架语义识别：识别不到返回 null（按商品档案状态处理） */
    private static Integer shelfStatusOf(String status) {
        if (status == null) {
            return null;
        }
        return switch (status.trim().toUpperCase()) {
            case "ON_SHELF", "ON_SALE", "SHELF_ON", "上架" -> 1;
            case "OFF_SHELF", "OFF_SALE", "SHELF_OFF", "下架" -> 0;
            default -> null;
        };
    }

    /**
     * 前端状态口径（ENABLED / DISABLED）→ {@code erp_product.status} 的存储值（'1' / '0'）。
     *
     * <p>为什么需要翻译：前端一律用 ENABLED/DISABLED 表达启用停用，**这是全站约定**
     * —— 客户模块专门做了一层转换（{@code MdCustomerController:1394}
     * "status Integer → String (兼容前端 ENABLED/DISABLED)"，查询侧见同文件 :114 的
     * {@code "ENABLED".equalsIgnoreCase(status) → 1}）。商品模块此前把 status 原样塞进
     * {@code wrapper.eq}，于是 ENABLED 永远匹配不上库里存的 '1'。</p>
     *
     * <p>认不出来的一律原样传下去：直接传 '1'/'0' 的老调用方（以及将来可能出现的其它
     * 状态码）行为不变，不做静默改写。</p>
     */
    private static String productStatusOf(String status) {
        if (status == null) {
            return null;
        }
        return switch (status.trim().toUpperCase()) {
            case "ENABLED", "ENABLE", "ON", "1" -> "1";
            case "DISABLED", "DISABLE", "OFF", "0" -> "0";
            default -> status;
        };
    }

    // ══════════════════ 引用保护（审计 E3）：被引用的商品不得裸删 ══════════════════
    //
    // 统一判据（主数据通用）：
    //   主数据只要被**任何业务表**引用 ⇒ 拒绝删除，抛 400 业务异常并说明"被谁引用"；
    //   只有"零引用"的干净档案才允许删。想停用请走「停用」，不要删（删了就再也查不到历史归属）。
    //
    // 为什么是"动态发现"而不是手写清单：引用列由 information_schema 反查
    // （全部 base table 的 product_id / product_code），施工期实测 79 张表、134 个引用列；
    // 后续新增业务表会自动纳入保护，避免"新表忘了加校验"这类漏网。
    //
    // ⚠️ 排除两类，否则会误伤/误拦：
    //   ① 视图（table_type <> 'BASE TABLE'）—— 视图不是数据，不构成引用；
    //   ② 商品自身的附属子表（表名以 erp_product_ 开头：单位/条码/图片/等级价/属性/推荐/
    //      关联/附件/屏蔽/组套/库位）—— 它们随主档同生共死，属于"商品的一部分"而非"引用商品"。
    //
    // ⚠️ 定位口径：product_id 是雪花 id（全局唯一）⇒ 直接按 id 查；
    //    product_code 只在**租户内**唯一（见 V11.584.0 的部分唯一索引）⇒ 必须带 tenant_id 限定，
    //    否则会被别的租户的同名编码挡住。施工期实测：带 product_code 的表都有 tenant_id，
    //    所以这条限定永远能加上；product_id 列则无需限定。

    /** 商品自身的附属子表前缀（随主档同生共死，不作为"被引用"的阻断理由） */
    private static final String PRODUCT_CHILD_TABLE_PREFIX = "erp_product_";

    /** 合法标识符（防止元数据被污染时拼出非法 SQL），与 MdCustomerController 同口径 */
    private static final java.util.regex.Pattern REF_IDENT =
            java.util.regex.Pattern.compile("^[a-z_][a-z0-9_]*$");

    /** 阻断文案里最多列出多少个引用来源（其余折叠成"等"，避免一条报错刷满屏） */
    private static final int REF_HIT_DISPLAY_LIMIT = 8;

    /**
     * 删除前校验：商品是否仍被业务数据引用；被引用即抛 400（阻断删除）。
     *
     * @param product 待删除商品（需要 id / product_code / tenant_id）
     */
    private void assertProductNotReferenced(Product product) {
        if (product == null || product.getId() == null) {
            return;
        }
        Long tenantId = product.getTenantId();
        String code = product.getProductCode();

        // ⚠️ 必须把引用列与 tenant_id 列的**实际类型**一起查出来：本库历史原因下有部分
        //    product_id 建成了 varchar（实测 mall_product / mall_cart / erp_price_calculation_request），
        //    直接绑 Long 会报 "operator does not exist: character varying = bigint"（500），
        //    必须按列类型传参（varchar 列传字符串）。
        List<Map<String, Object>> refs = jdbcTemplate.queryForList(
                "SELECT c.table_name, c.column_name, c.data_type AS col_type, t.data_type AS tenant_type "
                        + "FROM information_schema.columns c "
                        + "JOIN information_schema.tables tb ON tb.table_schema = c.table_schema "
                        + "  AND tb.table_name = c.table_name AND tb.table_type = 'BASE TABLE' "
                        + "LEFT JOIN information_schema.columns t ON t.table_schema = 'public' "
                        + "  AND t.table_name = c.table_name AND t.column_name = 'tenant_id' "
                        + "WHERE c.table_schema = 'public' AND c.table_name <> 'erp_product' "
                        + "AND c.column_name IN ('product_id','product_code')");

        List<String> hits = new ArrayList<>();
        for (Map<String, Object> ref : refs) {
            String table = String.valueOf(ref.get("table_name"));
            String column = String.valueOf(ref.get("column_name"));
            if (!REF_IDENT.matcher(table).matches() || !REF_IDENT.matcher(column).matches()) {
                continue;
            }
            if (table.startsWith(PRODUCT_CHILD_TABLE_PREFIX)) {
                continue;
            }
            StringBuilder sql = new StringBuilder("SELECT count(*) FROM ").append(table)
                    .append(" WHERE ").append(column).append(" = ?");
            List<Object> args = new ArrayList<>();
            if ("product_id".equals(column)) {
                args.add(castRefValue(String.valueOf(ref.get("col_type")), product.getId()));
            } else {
                if (!StringUtils.hasText(code)) {
                    continue;
                }
                args.add(code);
                Object tenantType = ref.get("tenant_type");
                if (tenantType == null || tenantId == null) {
                    // 没有 tenant_id 列就没法把编码限定在本租户内 ⇒ 按编码比会跨租户误拦，跳过该列
                    continue;
                }
                sql.append(" AND tenant_id = ?");
                args.add(castRefValue(String.valueOf(tenantType), tenantId));
            }
            Integer n = jdbcTemplate.queryForObject(sql.toString(), Integer.class, args.toArray());
            if (n != null && n > 0) {
                hits.add(table + "（" + n + " 条）");
            }
        }
        if (!hits.isEmpty()) {
            String who = hits.size() > REF_HIT_DISPLAY_LIMIT
                    ? String.join("、", hits.subList(0, REF_HIT_DISPLAY_LIMIT)) + " 等 " + hits.size() + " 处"
                    : String.join("、", hits);
            throw BusinessException.badRequest("商品「" + (code == null ? "" : code + " ")
                    + (product.getProductName() == null ? "" : product.getProductName())
                    + "」已被业务数据引用，不能删除；请改用「停用」。引用来源：" + who.trim());
        }
    }

    /** 按列的**实际类型**把主键/租户 id 转成可绑定参数（历史库里可能建成 varchar） */
    private static Object castRefValue(String dataType, Long id) {
        String type = dataType == null ? "" : dataType.toLowerCase();
        boolean textual = type.contains("char") || type.contains("text");
        return textual ? String.valueOf(id) : id;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean batchDelete(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        // 审计 E3：先整体校验引用，任一条被引用即整体拒绝（不静默跳过、不做半截删除）
        for (Product p : listByIds(ids)) {
            assertProductNotReferenced(p);
        }
        boolean ok = removeByIds(ids);
        // 级联软删商品授权（屏蔽客户）关系，避免商品授权子标签出现孤儿行
        if (ok) {
            productShieldService.cancelByProductIds(ids);
        }
        return ok;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeById(java.io.Serializable id) {
        // 审计 E3：被业务数据引用的商品一律拒绝裸删（本方法即 DELETE /erp/product/{id} 的唯一入口）
        if (id != null) {
            assertProductNotReferenced(getById(Long.valueOf(String.valueOf(id))));
        }
        boolean ok = super.removeById(id);
        if (ok && id != null) {
            productShieldService.cancelByProductIds(
                    Collections.singletonList(Long.valueOf(String.valueOf(id))));
        }
        return ok;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean batchUpdatePrices(List<BatchPriceUpdateDTO.PriceItem> items) {
        if (items == null || items.isEmpty()) {
            log.warn("[批量价格] 更新列表为空，跳过");
            return true;
        }
        List<Product> batch = new ArrayList<>(items.size());
        for (BatchPriceUpdateDTO.PriceItem item : items) {
            if (item.getId() == null) {
                log.warn("[批量价格] 跳过无效项: id为null");
                continue;
            }
            Product product = new Product();
            product.setId(item.getId());
            if (item.getCostPrice() != null) product.setCostPrice(item.getCostPrice());
            if (item.getStandardPrice() != null) product.setStandardPrice(item.getStandardPrice());
            if (item.getWholesalePrice() != null) product.setWholesalePrice(item.getWholesalePrice());
            batch.add(product);
        }
        if (batch.isEmpty()) {
            log.warn("[批量价格] 无有效项需更新");
            return true;
        }
        log.info("[批量价格] 批量更新 {} 条记录", batch.size());
        return updateBatchById(batch);
    }

    /**
     * 递归收集分类及其所有子孙分类的ID列表
     */
    private List<Long> collectDescendantCategoryIds(Long parentId) {
        List<Long> ids = new ArrayList<>();
        ids.add(parentId);
        List<ProductCategory> children = productCategoryMapper.selectList(
                new QueryWrapper<ProductCategory>()
                        .eq("parent_id", parentId)
                        .eq("deleted", 0)
                        .select("id")
        );
        for (ProductCategory child : children) {
            ids.addAll(collectDescendantCategoryIds(child.getId()));
        }
        return ids;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int batchMoveCategory(List<Long> ids, Long categoryId) {
        if (ids == null || ids.isEmpty() || categoryId == null) {
            return 0;
        }
        ProductCategory category = productCategoryMapper.selectById(categoryId);
        if (category == null || Integer.valueOf(1).equals(category.getDeleted())) {
            throw new RuntimeException("目标分类不存在或已删除");
        }
        List<Product> batch = new ArrayList<>();
        for (Long id : ids) {
            Product p = new Product();
            p.setId(id);
            p.setCategoryId(categoryId);
            p.setCategory(category.getCategoryName());
            batch.add(p);
        }
        updateBatchById(batch);
        return batch.size();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int batchUpdateFields(List<Long> ids, Map<String, Object> fields) {
        if (ids == null || ids.isEmpty() || fields == null || fields.isEmpty()) {
            return 0;
        }
        List<Product> batch = new ArrayList<>();
        for (Long id : ids) {
            Product p = new Product();
            p.setId(id);
            if (fields.containsKey("brand")) {
                p.setBrand(String.valueOf(fields.get("brand")));
            }
            if (fields.containsKey("industryCategory")) {
                p.setIndustryCategory(String.valueOf(fields.get("industryCategory")));
            }
            if (fields.containsKey("categoryId")) {
                p.setCategoryId(Long.valueOf(String.valueOf(fields.get("categoryId"))));
            }
            if (fields.containsKey("isStandardProduct")) {
                p.setIsStandardProduct(Integer.valueOf(String.valueOf(fields.get("isStandardProduct"))));
            }
            if (fields.containsKey("useCoupon")) {
                p.setUseCoupon(Integer.valueOf(String.valueOf(fields.get("useCoupon"))));
            }
            batch.add(p);
        }
        updateBatchById(batch);
        return batch.size();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int batchUpdateShelfStatus(List<Long> ids, Integer mallShelfStatus) {
        if (ids == null || ids.isEmpty() || mallShelfStatus == null) {
            return 0;
        }
        List<Product> batch = new ArrayList<>();
        for (Long id : ids) {
            Product p = new Product();
            p.setId(id);
            p.setMallShelfStatus(mallShelfStatus);
            batch.add(p);
        }
        updateBatchById(batch);
        return batch.size();
    }

    /**
     * 批量设置**单位粒度显示类型**（商城 → 基础业务 → 单位显示 页查询区「单位显示类型」条件的可写侧）。
     *
     * <p>取值口径（对标 ql361 实测，2026-09-14）：{@code -1}=全部 / {@code 0}=只显示常用单位 /
     * {@code 1}=只显示小单位 / {@code 2}=只显示中/大单位；见 Flyway V11.361.9。</p>
     *
     * <ol>
     *   <li><b>单位级</b> erp_product_unit.unit_display_type：写该商品**全部有效单位**，
     *       使单位粒度数据真实落库，商品表单等其他入口仍可对单个单位分别设置；</li>
     *   <li><b>商品级</b> erp_product.unit_display：四种粒度均属"显示"，故同步置 1（显示）。
     *       注意「显示/隐藏」是**另一个概念**，见 {@link #batchUpdateUnitDisplayFlag}。</li>
     * </ol>
     *
     * <p>兼容：历史二元写法 SHOW/DISPLAY/显示 视为 {@code -1}（全部，语义最接近）；
     * HIDE/HIDDEN/隐藏 在 4 值域中无对应，不编造枚举，改走商品级布尔开关
     * （只写 erp_product.unit_display，不动单位粒度列），保证旧前端不静默写坏数据。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public int batchUpdateUnitDisplay(List<Long> ids, String unitDisplayType) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        String normalized = normalizeUnitDisplayType(unitDisplayType);
        if (normalized == null) {
            // 历史二元写法兼容：SHOW=显示（≈-1 全部）/ HIDE=隐藏（粒度域无对应项 → 只写商品级开关）
            Boolean legacyFlag = parseLegacyDisplayFlag(unitDisplayType);
            if (legacyFlag == null) {
                throw new IllegalArgumentException(
                        "单位显示类型取值非法: " + unitDisplayType + "（仅支持 -1/0/1/2）");
            }
            return batchUpdateUnitDisplayFlag(ids, legacyFlag ? 1 : 0);
        }
        // 1) 单位级：该商品全部有效单位写 unit_display_type（单位粒度类型）
        LambdaUpdateWrapper<ProductUnit> unitUpdate = new LambdaUpdateWrapper<>();
        unitUpdate.in(ProductUnit::getProductId, ids);
        unitUpdate.eq(ProductUnit::getDeleted, 0);
        unitUpdate.set(ProductUnit::getUnitDisplayType, normalized);
        productUnitMapper.update(null, unitUpdate);
        // 2) 商品级整品开关联动：四种粒度都属"显示"→ 1
        List<Product> batch = new ArrayList<>();
        for (Long id : ids) {
            Product p = new Product();
            p.setId(id);
            p.setUnitDisplay(1);
            batch.add(p);
        }
        updateBatchById(batch);
        return batch.size();
    }

    /**
     * 批量设置「单位显示」**布尔开关** = 商品级整品开关 erp_product.unit_display（1显示/0隐藏）。
     *
     * <p>本页「单位显示」列的 √/× 勾选与「批量显示 / 批量隐藏」走本方法：语义是
     * 「该商品（含其全部单位）是否在商城显示」，即对标查询区「单位显示」条件
     * （实测 全部(-1)/是(1)/否(2)），**不是**「单位显示类型」（-1/0/1/2 的单位粒度类型），
     * 因此只写商品级列，不改 erp_product_unit.unit_display_type。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public int batchUpdateUnitDisplayFlag(List<Long> ids, Integer unitDisplay) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        if (unitDisplay == null || (unitDisplay != 0 && unitDisplay != 1)) {
            throw new IllegalArgumentException("单位显示取值非法: " + unitDisplay + "（仅支持 1=显示 / 0=隐藏）");
        }
        List<Product> batch = new ArrayList<>();
        for (Long id : ids) {
            Product p = new Product();
            p.setId(id);
            p.setUnitDisplay(unitDisplay);
            batch.add(p);
        }
        updateBatchById(batch);
        return batch.size();
    }

    /** 「单位显示类型」= -1 全部（对标下拉第一项；查询侧视为"不加粒度条件"） */
    private static final String UNIT_DISPLAY_TYPE_ALL = "-1";

    /**
     * 单位显示类型（**单位粒度**）归一化 —— 对标 ql361 查询区「单位显示类型」下拉 DOM 实测口径
     * （2026-09-14，Flyway V11.361.9 改正）：
     * {@code -1}=全部 / {@code 0}=只显示常用单位 / {@code 1}=只显示小单位 / {@code 2}=只显示中/大单位。
     *
     * <p>兼容中文文案与常见英文别名；未识别或空返回 null（调用方决定报错还是忽略）。
     * 注意：历史二元口径 SHOW/HIDE **不在此归一**（见 {@link #parseLegacyDisplayFlag}），
     * 避免把"显示/隐藏"硬套成 4 值域中的某一粒度。</p>
     */
    private static String normalizeUnitDisplayType(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toUpperCase()) {
            case "-1", "ALL", "全部", "只显示全部单位" -> "-1";
            case "0", "COMMON", "常用", "常用单位", "只显示常用单位" -> "0";
            case "1", "SMALL", "小单位", "只显示小单位" -> "1";
            case "2", "MEDIUM_LARGE", "MEDIUM/LARGE", "中大单位", "中/大单位", "只显示中/大单位" -> "2";
            default -> null;
        };
    }

    /**
     * 历史二元开关写法解析（V11.361.8 的猜测口径，已废止，仅作兼容）：
     * SHOW/DISPLAY/VISIBLE/显示 → true；HIDE/HIDDEN/INVISIBLE/隐藏 → false；其它返回 null。
     *
     * <p>刻意不解析数字 {@code 1/0}：新口径下 {@code 1}=只显示小单位、{@code 0}=只显示常用单位，
     * 数字必须按 4 值域解释，不能再当作 SHOW/HIDE。</p>
     */
    private static Boolean parseLegacyDisplayFlag(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toUpperCase()) {
            case "SHOW", "DISPLAY", "VISIBLE", "显示" -> Boolean.TRUE;
            case "HIDE", "HIDDEN", "INVISIBLE", "隐藏" -> Boolean.FALSE;
            default -> null;
        };
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int setMallSortType(String sortType) {
        Product update = new Product();
        update.setMallSortType(sortType == null || sortType.isEmpty() ? "DEFAULT" : sortType);
        boolean ok = this.lambdaUpdate()
                .eq(Product::getDeleted, 0)
                .set(Product::getMallSortType, update.getMallSortType())
                .update();
        return ok ? 1 : 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> importFromExcel(org.springframework.web.multipart.MultipartFile file) {
        Map<String, Object> result = new HashMap<>();
        List<String> errors = new ArrayList<>();
        int count = 0;
        int skipped = 0;
        if (file == null || file.isEmpty()) {
            result.put("count", 0);
            result.put("skipped", 0);
            result.put("errors", java.util.Collections.singletonList("请选择要导入的文件"));
            return result;
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        try {
            if (name.endsWith(".csv")) {
                return importFromCsv(file, errors);
            }
            try (org.apache.poi.ss.usermodel.Workbook workbook =
                         new org.apache.poi.xssf.usermodel.XSSFWorkbook(file.getInputStream())) {
                org.apache.poi.ss.usermodel.Sheet sheet = workbook.getSheetAt(0);
                if (sheet == null) {
                    result.put("count", 0);
                    result.put("skipped", 0);
                    result.put("errors", java.util.Collections.singletonList("Excel 中没有可读工作表"));
                    return result;
                }
                org.apache.poi.ss.usermodel.Row headRow = sheet.getRow(sheet.getFirstRowNum());
                if (headRow == null) {
                    result.put("count", 0);
                    result.put("skipped", 0);
                    result.put("errors", java.util.Collections.singletonList("Excel 表头为空"));
                    return result;
                }
                Map<String, Integer> headIndex = new HashMap<>();
                for (int i = 0; i < headRow.getLastCellNum(); i++) {
                    String h = cellText(headRow.getCell(i));
                    if (!h.isEmpty()) {
                        headIndex.put(h.replace("*", "").trim(), i);
                    }
                }
                if (!headIndex.containsKey("商品名称")) {
                    result.put("count", 0);
                    result.put("skipped", 0);
                    result.put("errors", java.util.Collections.singletonList("表头缺少必填列：商品名称"));
                    return result;
                }
                for (int r = sheet.getFirstRowNum() + 1; r <= sheet.getLastRowNum(); r++) {
                    org.apache.poi.ss.usermodel.Row row = sheet.getRow(r);
                    if (row == null) {
                        continue;
                    }
                    String productName = cellText(row.getCell(headIndex.get("商品名称"))).trim();
                    if (productName.isEmpty()) {
                        continue;
                    }
                    try {
                        LambdaQueryWrapper<Product> dup = new LambdaQueryWrapper<>();
                        dup.eq(Product::getProductName, productName);
                        dup.eq(Product::getDeleted, 0);
                        if (this.count(dup) > 0) {
                            skipped++;
                            continue;
                        }
                        createImportedProduct(row, headIndex, productName);
                        count++;
                    } catch (Exception ex) {
                        errors.add("第" + (r + 1) + "行：" + ex.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            log.error("[商品导入] 失败", e);
            errors.add("解析失败：" + e.getMessage());
        }
        result.put("count", count);
        result.put("skipped", skipped);
        result.put("errors", errors);
        return result;
    }

    /**
     * 按表头构建一行商品 + 基本单位。
     *
     * <p>⚠️ 审计 E1 修正：本方法原先把 {@code 货号} 直接写进 {@code product_code} 且**不做任何查重**
     * （CSV 路径有查重、Excel 路径没有）——同一份 Excel 里出现重复货号时会直接落下重复编码，
     * 而重复编码会让"按编码查商品"这类外部契约失效。现改为与 CSV 路径共用同一条规则
     * {@link #assertProductCodeAvailable}：编码冲突即拒绝本行（不再自动追加 -2/-3 后缀），
     * 由调用方计入 {@code errors} 回传给用户。</p>
     */
    private void createImportedProduct(org.apache.poi.ss.usermodel.Row row,
                                       Map<String, Integer> headIndex, String productName) {
        Product product = new Product();
        product.setProductName(productName);
        product.setProductCodeAlias(pick(row, headIndex, "货号"));
        product.setSpec(pick(row, headIndex, "规格"));
        product.setModel(pick(row, headIndex, "型号"));
        product.setOrigin(pick(row, headIndex, "产地"));
        product.setBrand(pick(row, headIndex, "品牌"));
        product.setBarcode(pick(row, headIndex, "条码"));
        String unitName = pick(row, headIndex, "单位");
        product.setUnit(unitName.isEmpty() ? "件" : unitName);
        String industry = pick(row, headIndex, "所属行业类别");
        product.setIndustryCategory(industry.isEmpty() ? "其他" : industry);
        product.setRetailPrice(decimalOf(pick(row, headIndex, "零售价")));
        product.setWholesalePrice(decimalOf(pick(row, headIndex, "批发价")));
        product.setPurchasePrice(decimalOf(pick(row, headIndex, "预设进价")));
        product.setRemark(pick(row, headIndex, "备注"));
        String shelfLife = pick(row, headIndex, "保质期天数");
        if (!shelfLife.isEmpty()) {
            try {
                product.setShelfLifeDays((int) Double.parseDouble(shelfLife));
            } catch (NumberFormatException ignore) {
                // 非数字忽略
            }
        }
        if (product.getProductCodeAlias() == null || product.getProductCodeAlias().isEmpty()) {
            product.setProductCodeAlias("SP" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase());
        }
        // 2026-10-02 口径返工：冲突即拒绝（不再自动追加 -2/-3 后缀）
        assertProductCodeAvailable(product.getProductCodeAlias());
        product.setProductCode(product.getProductCodeAlias());
        product.setProductType("SINGLE");
        product.setStatus("ENABLED");
        product.setMallShelfStatus(0);
        product.setIsStandardProduct(1);
        this.save(product);

        ProductUnit baseUnit = new ProductUnit();
        baseUnit.setProductId(product.getId());
        baseUnit.setUnitName(product.getUnit());
        baseUnit.setIsBaseUnit(1);
        baseUnit.setConversionRate(BigDecimal.ONE);
        baseUnit.setBarcode(product.getBarcode());
        baseUnit.setSortOrder(0);
        baseUnit.setPresetPurchasePrice(product.getPurchasePrice());
        baseUnit.setWholesalePrice(product.getWholesalePrice());
        baseUnit.setRetailPrice(product.getRetailPrice());
        productUnitMapper.insert(baseUnit);

        Product patch = new Product();
        patch.setId(product.getId());
        patch.setDefaultSalesUnitId(baseUnit.getId());
        patch.setDefaultPurchaseUnitId(baseUnit.getId());
        patch.setDefaultStockUnitId(baseUnit.getId());
        this.updateById(patch);
    }

    /** CSV 导入（UTF-8，首行表头，逗号分隔） */
    private Map<String, Object> importFromCsv(org.springframework.web.multipart.MultipartFile file, List<String> errors) {
        Map<String, Object> result = new HashMap<>();
        int count = 0;
        int skipped = 0;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(file.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            String headLine = reader.readLine();
            if (headLine == null) {
                result.put("count", 0);
                result.put("skipped", 0);
                result.put("errors", java.util.Collections.singletonList("CSV 内容为空"));
                return result;
            }
            String[] heads = headLine.split(",");
            Map<String, Integer> headIndex = new HashMap<>();
            for (int i = 0; i < heads.length; i++) {
                headIndex.put(heads[i].replace("*", "").replace("\uFEFF", "").trim(), i);
            }
            if (!headIndex.containsKey("商品名称")) {
                result.put("count", 0);
                result.put("skipped", 0);
                result.put("errors", java.util.Collections.singletonList("表头缺少必填列：商品名称"));
                return result;
            }
            String line;
            int lineNo = 1;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.trim().isEmpty()) {
                    continue;
                }
                String[] cells = line.split(",", -1);
                String productName = csvPick(cells, headIndex, "商品名称");
                if (productName.isEmpty()) {
                    continue;
                }
                try {
                    LambdaQueryWrapper<Product> dup = new LambdaQueryWrapper<>();
                    dup.eq(Product::getProductName, productName);
                    dup.eq(Product::getDeleted, 0);
                    if (this.count(dup) > 0) {
                        skipped++;
                        continue;
                    }
                    Product product = new Product();
                    product.setProductName(productName);
                    product.setProductCodeAlias(csvPick(cells, headIndex, "货号"));
                    product.setSpec(csvPick(cells, headIndex, "规格"));
                    product.setModel(csvPick(cells, headIndex, "型号"));
                    product.setOrigin(csvPick(cells, headIndex, "产地"));
                    product.setBrand(csvPick(cells, headIndex, "品牌"));
                    product.setBarcode(csvPick(cells, headIndex, "条码"));
                    String unitName = csvPick(cells, headIndex, "单位");
                    product.setUnit(unitName.isEmpty() ? "件" : unitName);
                    String industry = csvPick(cells, headIndex, "所属行业类别");
                    product.setIndustryCategory(industry.isEmpty() ? "其他" : industry);
                    product.setRetailPrice(decimalOf(csvPick(cells, headIndex, "零售价")));
                    product.setWholesalePrice(decimalOf(csvPick(cells, headIndex, "批发价")));
                    product.setPurchasePrice(decimalOf(csvPick(cells, headIndex, "预设进价")));
                    product.setRemark(csvPick(cells, headIndex, "备注"));
                    String shelfLifeCsv = csvPick(cells, headIndex, "保质期天数");
                    if (!shelfLifeCsv.isEmpty()) {
                        try {
                            product.setShelfLifeDays((int) Double.parseDouble(shelfLifeCsv));
                        } catch (NumberFormatException ignore) {
                            // 非数字忽略
                        }
                    }
                    if (!StringUtils.hasText(product.getProductCodeAlias())) {
                        product.setProductCodeAlias("SP" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase());
                    }
                    // 2026-10-02 口径返工：冲突即拒绝（不再自动追加 -2/-3 后缀）
                    assertProductCodeAvailable(product.getProductCodeAlias());
                    product.setProductCode(product.getProductCodeAlias());
                    product.setProductType("SINGLE");
                    product.setStatus("ENABLED");
                    product.setMallShelfStatus(0);
                    product.setIsStandardProduct(1);
                    this.save(product);

                    ProductUnit baseUnit = new ProductUnit();
                    baseUnit.setProductId(product.getId());
                    baseUnit.setUnitName(product.getUnit());
                    baseUnit.setIsBaseUnit(1);
                    baseUnit.setConversionRate(BigDecimal.ONE);
                    baseUnit.setSortOrder(0);
                    baseUnit.setBarcode(product.getBarcode());
                    baseUnit.setPresetPurchasePrice(product.getPurchasePrice());
                    baseUnit.setWholesalePrice(product.getWholesalePrice());
                    baseUnit.setRetailPrice(product.getRetailPrice());
                    productUnitMapper.insert(baseUnit);

                    Product patch = new Product();
                    patch.setId(product.getId());
                    patch.setDefaultSalesUnitId(baseUnit.getId());
                    patch.setDefaultPurchaseUnitId(baseUnit.getId());
                    patch.setDefaultStockUnitId(baseUnit.getId());
                    this.updateById(patch);
                    count++;
                } catch (Exception ex) {
                    errors.add("第" + lineNo + "行：" + ex.getMessage());
                }
            }
        } catch (Exception e) {
            errors.add("解析失败：" + e.getMessage());
        }
        result.put("count", count);
        result.put("skipped", skipped);
        result.put("errors", errors);
        return result;
    }

    private static String csvPick(String[] cells, Map<String, Integer> headIndex, String head) {
        Integer idx = headIndex.get(head);
        if (idx == null || idx >= cells.length) {
            return "";
        }
        return cells[idx] == null ? "" : cells[idx].trim();
    }

    private static String pick(org.apache.poi.ss.usermodel.Row row, Map<String, Integer> headIndex, String head) {
        Integer idx = headIndex.get(head);
        if (idx == null) {
            return "";
        }
        return cellText(row.getCell(idx)).trim();
    }

    private static String cellText(org.apache.poi.ss.usermodel.Cell cell) {
        if (cell == null) {
            return "";
        }
        switch (cell.getCellType()) {
            case STRING:
                return cell.getStringCellValue();
            case NUMERIC:
                if (org.apache.poi.ss.usermodel.DateUtil.isCellDateFormatted(cell)) {
                    return cell.getLocalDateTimeCellValue().toLocalDate().toString();
                }
                double d = cell.getNumericCellValue();
                if (d == Math.floor(d) && !Double.isInfinite(d)) {
                    return String.valueOf((long) d);
                }
                return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
            case BOOLEAN:
                return String.valueOf(cell.getBooleanCellValue());
            case FORMULA:
                try {
                    return cell.getStringCellValue();
                } catch (Exception e) {
                    return String.valueOf(cell.getNumericCellValue());
                }
            default:
                return "";
        }
    }

    private static BigDecimal decimalOf(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(s.replace(",", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public List<String> getDistinctIndustryCategories() {
        QueryWrapper<Product> wrapper = new QueryWrapper<Product>()
                .select("DISTINCT industry_category")
                .eq("deleted", 0)
                .isNotNull("industry_category")
                .ne("industry_category", "")
                .orderByAsc("industry_category");
        List<Product> list = this.list(wrapper);
        return list.stream().map(Product::getIndustryCategory).collect(Collectors.toList());
    }

    @Override
    public List<String> getDistinctBrands() {
        QueryWrapper<Product> wrapper = new QueryWrapper<Product>()
                .select("DISTINCT brand")
                .eq("deleted", 0)
                .isNotNull("brand")
                .ne("brand", "")
                .orderByAsc("brand");
        List<Product> list = this.list(wrapper);
        return list.stream().map(Product::getBrand).collect(Collectors.toList());
    }

    @Override
    public List<String> getDistinctMallTags() {
        // 商品标签字典：商品主数据 erp_product.mall_tags 已打标的槽位编码去重集合
        // （逗号分隔串，见 V11.161.0；显示名昵称由「商品辅助资料 → 商品标签」维护）
        QueryWrapper<Product> wrapper = new QueryWrapper<Product>()
                .select("DISTINCT mall_tags")
                .eq("deleted", 0)
                .isNotNull("mall_tags")
                .ne("mall_tags", "");
        java.util.TreeSet<String> distinct = new java.util.TreeSet<>();
        for (Product p : this.list(wrapper)) {
            for (String code : String.valueOf(p.getMallTags()).split(",")) {
                String v = code.trim();
                if (!v.isEmpty()) {
                    distinct.add(v);
                }
            }
        }
        return new ArrayList<>(distinct);
    }

    /**
     * 把 {@code yyyy-MM-dd} 解析成当日起点。
     *
     * <p><b>为什么必须返回 {@link LocalDateTime} 而不是 String</b>（2026-10-14 实测）：
     * 原实现返回 {@code LocalDate.parse(s).atStartOfDay().toString()}，即字符串
     * {@code "2026-10-08T00:00"}。它被塞进 {@code wrapper.ge("p.create_time", ...)} 后，
     * MyBatis 按 **varchar** 绑定，而 {@code erp_product.create_time} 是 timestamp ——
     * PostgreSQL 是强类型的，直接拒绝隐式转换：</p>
     * <pre>
     * PSQLException: 操作符不存在: timestamp without time zone &gt;= character varying
     *     SQL: ... WHERE p.create_time &gt;= ? AND p.create_time &lt;= ?
     * </pre>
     * <p>表现是商品列表一带「创建时间」筛选就 **500**（不带该筛选时正常，所以静态读码很难发现）。
     * 返回时间类型后 JDBC 绑的是 Timestamp，比较自然成立。</p>
     */
    private LocalDateTime parseLocalDateToStartOfDay(String dateString) {
        if (dateString == null || dateString.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(dateString).atStartOfDay();
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid date format: " + dateString + ". Expected format: yyyy-MM-dd");
        }
    }

    /**
     * 把 {@code yyyy-MM-dd} 解析成**次日零点**，作为「含当天」的半开区间上界
     * （调用方一律用 {@code lt} 比较，见 AI_DEVELOPER_RULES.md §12.2）。
     *
     * <p>为什么不用 {@code <= 当日 23:59:59}：{@code create_time} 是带微秒的 timestamp，
     * {@code <= 23:59:59} 会漏掉当天 23:59:59.000001 ~ .999999 的行。</p>
     */
    private LocalDateTime parseLocalDateToNextDayStart(String dateString) {
        if (dateString == null || dateString.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(dateString).plusDays(1).atStartOfDay();
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid date format: " + dateString + ". Expected format: yyyy-MM-dd");
        }
    }
}
