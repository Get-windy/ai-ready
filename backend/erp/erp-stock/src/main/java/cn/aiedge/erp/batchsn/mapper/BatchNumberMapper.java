package cn.aiedge.erp.batchsn.mapper;

import cn.aiedge.erp.batchsn.entity.BatchNumber;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Date;
import java.util.List;

/**
 * 批次号数据访问接口
 *
 * <p>⚠️ 2026-10-01 审计：本接口的自定义方法**原先全部没有 SQL**（既无 {@code @Select}/{@code @Update}
 * 注解，全仓也不存在 {@code BatchNumberMapper.xml}），凡被调用即抛
 * {@code BindingException: Invalid bound statement (not found)} ——
 * `/api/erp/batch-sn/batches/expiring-warning` 就是这么 500 的。此处按 {@link BatchNumber}
 * 实体列名补齐。</p>
 *
 * <p>注意：自定义 SQL **不经过 MyBatis-Plus 的逻辑删除与乐观锁**，故：
 * ① 每条查询都显式写 {@code is_deleted = 0}；② 写操作显式 {@code version = version + 1} 维持版本单调。
 * {@code tenant_id} 由租户拦截器自动注入（表上有该列）。</p>
 *
 * @author team-member
 * @date 2026-04-27
 */
@Mapper
public interface BatchNumberMapper extends BaseMapper<BatchNumber> {

    /**
     * 根据批次号查询批次
     */
    @Select("SELECT * FROM batch_number WHERE batch_no = #{batchNo} AND is_deleted = 0 "
            + "ORDER BY id DESC LIMIT 1")
    BatchNumber selectByBatchNo(@Param("batchNo") String batchNo);

    /**
     * 查询即将过期的批次（临期预警）：有效期在 [今天, 今天+warningDays] 之间且还有可用量。
     *
     * @param warningDays 提前预警天数
     * @param currentTime 基准时间（用参数的日期部分，便于测试与复现）
     */
    @Select("SELECT * FROM batch_number WHERE is_deleted = 0 "
            + "AND expiration_date IS NOT NULL "
            + "AND available_quantity > 0 "
            + "AND expiration_date >= CAST(#{currentTime} AS date) "
            + "AND expiration_date <= CAST(#{currentTime} AS date) + make_interval(days => #{warningDays}) "
            + "ORDER BY expiration_date ASC")
    List<BatchNumber> selectExpiringBatches(@Param("warningDays") int warningDays,
                                            @Param("currentTime") Date currentTime);

    /**
     * 查询已过期批次（仍有可用量的才需要处置）
     */
    @Select("SELECT * FROM batch_number WHERE is_deleted = 0 "
            + "AND expiration_date IS NOT NULL "
            + "AND available_quantity > 0 "
            + "AND expiration_date < CAST(#{currentTime} AS date) "
            + "ORDER BY expiration_date ASC")
    List<BatchNumber> selectExpiredBatches(@Param("currentTime") Date currentTime);

    /**
     * 批量更新批次状态。
     *
     * <p>手工加 {@code version = version + 1}：自定义 UPDATE 不经过 {@code @Version} 插件，
     * 不自增会让并发 {@code updateById} 的版本校验基于陈旧版本。</p>
     */
    @Update("<script>UPDATE batch_number SET batch_status = #{newStatus}, "
            + "updated_by = #{updatedBy}, updated_at = NOW(), version = version + 1 "
            + "WHERE is_deleted = 0 AND id IN "
            + "<foreach collection='batchIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int updateBatchStatus(@Param("batchIds") List<Long> batchIds,
                          @Param("newStatus") String newStatus,
                          @Param("updatedBy") String updatedBy);

    /**
     * 查询批次库存汇总（按商品聚合）
     */
    @Select("SELECT product_id, product_code, product_name, "
            + "SUM(total_quantity) AS total_quantity, "
            + "SUM(available_quantity) AS available_quantity "
            + "FROM batch_number WHERE is_deleted = 0 "
            + "GROUP BY product_id, product_code, product_name "
            + "ORDER BY product_id")
    List<BatchNumber> selectStockSummary();

    /**
     * 查询产品批次历史（productId / productCode 二选一，均可为空表示不过滤）
     */
    @Select("<script>SELECT * FROM batch_number WHERE is_deleted = 0 "
            + "<if test='productId != null'> AND product_id = #{productId}</if>"
            + "<if test='productCode != null and productCode != \"\"'> AND product_code = #{productCode}</if>"
            + " ORDER BY created_at DESC</script>")
    List<BatchNumber> selectProductBatchHistory(@Param("productId") Long productId,
                                                @Param("productCode") String productCode);
}
