package cn.aiedge.erp.stock.mapper;

import cn.aiedge.erp.stock.entity.ProductCategory;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 产品分类Mapper
 */
public interface ProductCategoryMapper extends BaseMapper<ProductCategory> {

    /**
     * 获取完整的分类树(按排序)
     */
    @Select("SELECT * FROM erp_product_category WHERE deleted = 0 ORDER BY parent_id, sort_order")
    List<ProductCategory> selectAllOrdered();

    /**
     * 统计某分类下的产品数量
     */
    @Select("SELECT COUNT(*) FROM erp_product WHERE category_id = #{categoryId} AND deleted = 0")
    Integer countProductByCategory(Long categoryId);

    /**
     * 一次统计**所有**分类下的产品数量（分类树用）。
     * <p>
     * 原先分类树的每个节点都要单独调一次 {@link #countProductByCategory}（158 个节点 = 158 次往返，
     * 实测 /tree 耗时 1250~1561ms）；改为这一条 GROUP BY 查询后在内存里回填，
     * 一个请求的 SQL 条数从 1(全表) + 158(逐节点计数) 降到 1 + 1。
     * 返回 HashMap：category_id / cnt（PG 列名统一小写）。
     */
    @Select("SELECT category_id, COUNT(*) AS cnt FROM erp_product WHERE deleted = 0 GROUP BY category_id")
    List<Map<String, Object>> countProductGroupByCategory();
}
