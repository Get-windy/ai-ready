package cn.aiedge.erp.stock.mapper;

import cn.aiedge.erp.stock.entity.Product;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Constants;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 产品Mapper
 */
public interface ProductMapper extends BaseMapper<Product> {

    /**
     * 分页查询产品(带分类名/等级名)
     * <p>
     * ⚠️ 可用库存/默认仓库名**不再**在这里用派生表 LEFT JOIN 汇总 —— 原写法
     * `LEFT JOIN (SELECT ... FROM erp_stock WHERE deleted = 0 GROUP BY product_id) st`
     * 会让**每次分页请求**都对 erp_stock 全表聚合（实测执行 29ms + 计划 13ms，且随库存行数线性增长），
     * 而页面其实只需要当前页 20 个商品的汇总。
     * 现改为两段式：本查询只出商品+分类+等级（LIMIT 下推到当前页），
     * 库存汇总由 {@link #selectStockSummaryByProductIds} 按当前页商品 ID 批量查一次（见 ProductServiceImpl#fillStockSummary）。
     */
    @Select("<script>" +
            "SELECT p.*, pc.category_name, pg.grade_name " +
            "FROM erp_product p " +
            "LEFT JOIN erp_product_category pc ON p.category_id = pc.id AND pc.deleted = 0 " +
            "LEFT JOIN erp_product_grade pg ON p.product_grade_id = pg.id AND pg.deleted = 0 " +
            "WHERE p.deleted = 0 " +
            "<if test='ew != null and ew.sqlSegment != null and ew.sqlSegment != \"\"'>" +
            "AND ${ew.sqlSegment}" +
            "</if>" +
            // 分页必须带 id 次键：create_time 只到秒，并列组内顺序不确定，
            // 仅按它排序时 PostgreSQL 翻页会重复/漏行（与 2b20943b 的全局排序口径一致）。
            "ORDER BY p.create_time DESC, p.id DESC" +
            "</script>")
    @Results(id = "productWithRelation", value = {
            @Result(column = "id", property = "id"),
            @Result(column = "category_name", property = "categoryName"),
            @Result(column = "grade_name", property = "gradeName")
    })
    IPage<Product> selectProductPage(IPage<Product> page, @Param(Constants.WRAPPER) Wrapper<Product> wrapper);

    /**
     * 按商品 ID 集合批量汇总可用库存（只对传入的 ID 聚合，即当前页商品）
     * <p>
     * 口径与原分页 SQL 的派生表完全一致：
     * <ul>
     *   <li>available_stock = SUM(COALESCE(available_quantity, 0))，无库存行时由调用方补 0</li>
     *   <li>default_warehouse_name = 可用量最大的那条库存行的 warehouse_name（可用量相同时取任意一条，
     *       与原 ARRAY_AGG ... [1] 的排序口径一致）</li>
     * </ul>
     * 返回 HashMap：product_id / available_stock / default_warehouse_name（列名由 PG 统一小写）。
     */
    @Select("<script>" +
            "SELECT s.product_id, SUM(COALESCE(s.available_quantity, 0)) AS available_stock, " +
            "(ARRAY_AGG(s.warehouse_name ORDER BY COALESCE(s.available_quantity, 0) DESC))[1] AS default_warehouse_name " +
            "FROM erp_stock s " +
            "WHERE s.deleted = 0 AND s.product_id IN " +
            "<foreach collection='ids' item='pid' open='(' separator=',' close=')'>#{pid}</foreach>" +
            " GROUP BY s.product_id" +
            "</script>")
    List<Map<String, Object>> selectStockSummaryByProductIds(@Param("ids") List<Long> ids);

    /**
     * 查询产品详情(带关联信息)
     */
    @Select("SELECT p.*, pc.category_name, pg.grade_name, " +
            "COALESCE(st.available_stock, 0) AS available_stock " +
            "FROM erp_product p " +
            "LEFT JOIN erp_product_category pc ON p.category_id = pc.id AND pc.deleted = 0 " +
            "LEFT JOIN erp_product_grade pg ON p.product_grade_id = pg.id AND pg.deleted = 0 " +
            "LEFT JOIN (SELECT product_id, SUM(COALESCE(available_quantity, 0)) AS available_stock " +
            "           FROM erp_stock WHERE deleted = 0 GROUP BY product_id) st ON st.product_id = p.id " +
            "WHERE p.id = #{id} AND p.deleted = 0")
    @Results({
            @Result(column = "category_name", property = "categoryName"),
            @Result(column = "grade_name", property = "gradeName"),
            @Result(column = "available_stock", property = "availableStock")
    })
    Product selectProductDetail(@Param("id") Long id);
}
