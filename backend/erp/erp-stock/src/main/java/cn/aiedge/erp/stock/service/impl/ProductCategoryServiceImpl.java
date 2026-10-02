package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.erp.stock.entity.ProductCategory;
import cn.aiedge.erp.stock.mapper.ProductCategoryMapper;
import cn.aiedge.erp.stock.service.ProductCategoryService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 产品分类Service实现
 */
@Service
@RequiredArgsConstructor
public class ProductCategoryServiceImpl extends ServiceImpl<ProductCategoryMapper, ProductCategory>
        implements ProductCategoryService {

    private final ProductCategoryMapper productCategoryMapper;

    @Override
    public List<ProductCategory> getCategoryTree() {
        // 获取所有分类,在内存中构建树
        List<ProductCategory> all = productCategoryMapper.selectAllOrdered();
        // 一次性取各分类的商品数后在内存回填，替代原先「每个节点查一次」的 N+1
        return buildTree(all, 0L, loadProductCountMap());
    }

    /**
     * 一次查询各分类下的商品数（category_id → 商品数）。
     * <p>
     * 原 buildTree 对每个节点调一次 countProductByCategory：158 个分类 = 158 次数据库往返。
     * 改为一条 GROUP BY 查询；结果中没有的分类即商品数为 0。
     */
    private Map<Long, Integer> loadProductCountMap() {
        Map<Long, Integer> counts = new HashMap<>();
        List<Map<String, Object>> rows = productCategoryMapper.countProductGroupByCategory();
        if (rows == null) {
            return counts;
        }
        for (Map<String, Object> row : rows) {
            Object categoryId = row.get("category_id");
            Object cnt = row.get("cnt");
            // category_id 为 NULL 的商品（未分类）不属于任何节点，跳过
            if (categoryId == null) {
                continue;
            }
            counts.put(((Number) categoryId).longValue(), cnt != null ? ((Number) cnt).intValue() : 0);
        }
        return counts;
    }

    @Override
    public List<ProductCategory> getChildren(Long parentId) {
        LambdaQueryWrapper<ProductCategory> wrapper = new LambdaQueryWrapper<ProductCategory>()
                .eq(ProductCategory::getParentId, parentId)
                .eq(ProductCategory::getDeleted, 0)
                .orderByAsc(ProductCategory::getSortOrder);
        return list(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean createCategory(ProductCategory category) {
        // 自动生成分类编码（如果前端未提供）
        if (category.getCategoryCode() == null || category.getCategoryCode().isBlank()) {
            category.setCategoryCode(generateCategoryCode(category.getParentId()));
        }
        // 自动计算层级
        if (category.getParentId() != null && category.getParentId() > 0) {
            ProductCategory parent = getById(category.getParentId());
            if (parent != null) {
                category.setCategoryLevel(parent.getCategoryLevel() + 1);
            } else {
                category.setCategoryLevel(1);
            }
        } else {
            category.setParentId(0L);
            category.setCategoryLevel(1);
        }
        if (category.getStatus() == null) category.setStatus(1);

        // 同级同名检查
        Long parentId = category.getParentId() != null ? category.getParentId() : 0L;
        long duplicateCount = count(new LambdaQueryWrapper<ProductCategory>()
                .eq(ProductCategory::getParentId, parentId)
                .eq(ProductCategory::getCategoryName, category.getCategoryName())
                .eq(ProductCategory::getDeleted, 0));
        if (duplicateCount > 0) {
            throw new RuntimeException("同级分类下已存在名称为「" + category.getCategoryName() + "」的分类");
        }

        return save(category);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateCategory(ProductCategory category) {
        // 如果修改了父级,重算层级
        ProductCategory old = getById(category.getId());
        if (old != null && category.getParentId() != null
                && !old.getParentId().equals(category.getParentId())) {
            if (category.getParentId() > 0) {
                ProductCategory newParent = getById(category.getParentId());
                category.setCategoryLevel(newParent != null ? newParent.getCategoryLevel() + 1 : 1);
            } else {
                category.setParentId(0L);
                category.setCategoryLevel(1);
            }
        }

        // 同级同名检查（排除自身）
        if (category.getCategoryName() != null) {
            Long parentId = category.getParentId() != null ? category.getParentId()
                    : (old != null ? old.getParentId() : 0L);
            long duplicateCount = count(new LambdaQueryWrapper<ProductCategory>()
                    .eq(ProductCategory::getParentId, parentId)
                    .eq(ProductCategory::getCategoryName, category.getCategoryName())
                    .ne(ProductCategory::getId, category.getId())
                    .eq(ProductCategory::getDeleted, 0));
            if (duplicateCount > 0) {
                throw new RuntimeException("同级分类下已存在名称为「" + category.getCategoryName() + "」的分类");
            }
        }

        return updateById(category);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteCategory(Long id) {
        // 检查是否有子分类
        long childCount = count(new LambdaQueryWrapper<ProductCategory>()
                .eq(ProductCategory::getParentId, id)
                .eq(ProductCategory::getDeleted, 0));
        if (childCount > 0) {
            throw new RuntimeException("该分类下存在子分类，无法删除");
        }
        // 检查是否有产品引用
        Integer productCount = productCategoryMapper.countProductByCategory(id);
        if (productCount != null && productCount > 0) {
            throw new RuntimeException("该分类下存在" + productCount + "个产品，无法删除");
        }
        return removeById(id);
    }

    // ── 私有方法 ──

    /**
     * 构建分类树
     *
     * @param productCountMap 各分类的商品数（由 {@link #loadProductCountMap()} 一次查出）
     */
    private List<ProductCategory> buildTree(List<ProductCategory> all, Long parentId, Map<Long, Integer> productCountMap) {
        List<ProductCategory> children = all.stream()
                .filter(c -> parentId.equals(c.getParentId()))
                .collect(Collectors.toList());

        for (ProductCategory category : children) {
            List<ProductCategory> subs = buildTree(all, category.getId(), productCountMap);
            category.setChildren(subs);
            // 统计产品数量：直接取一次 GROUP BY 的结果，缺省即 0
            Integer count = productCountMap.get(category.getId());
            category.setProductCount(count != null ? count : 0);
        }
        return children;
    }

    /**
     * 自动生成分类编码
     * 规则：根节点 CAT001, CAT002... 子节点在父节点编码后追加 .001, .002...
     */
    private String generateCategoryCode(Long parentId) {
        if (parentId == null || parentId <= 0) {
            // 根节点：统计同级节点数量，生成 CAT001, CAT002...
            long count = count(new LambdaQueryWrapper<ProductCategory>()
                    .eq(ProductCategory::getParentId, 0L)
                    .eq(ProductCategory::getDeleted, 0));
            return String.format("CAT%03d", count + 1);
        } else {
            // 子节点：基于父节点编码追加
            ProductCategory parent = getById(parentId);
            if (parent != null) {
                long count = count(new LambdaQueryWrapper<ProductCategory>()
                        .eq(ProductCategory::getParentId, parentId)
                        .eq(ProductCategory::getDeleted, 0));
                String parentCode = parent.getCategoryCode() != null ? parent.getCategoryCode() : "CAT";
                return parentCode + String.format("%03d", count + 1);
            }
            return String.format("CAT%03d", 1);
        }
    }
}
