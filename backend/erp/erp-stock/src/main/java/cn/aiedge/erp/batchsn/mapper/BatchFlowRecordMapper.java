package cn.aiedge.erp.batchsn.mapper;

import cn.aiedge.erp.batchsn.entity.BatchFlowRecord;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 批次流转记录数据访问接口
 *
 * <p>2026-10-16：自定义方法原先只有声明、没有 SQL（无注解、无 XML），
 * 一旦被调用即抛 {@code BindingException: Invalid bound statement (not found)}。
 * 这里按 {@link BatchFlowRecord} 实体与
 * {@code V9.34.0__Backfill_Missing_Tables.sql} 的真实列名补齐。</p>
 *
 * <p>注意：{@code batch_flow_record} 表**没有 is_deleted 列**，故查询不过滤逻辑删除；
 * {@code tenant_id} 由租户拦截器自动注入。</p>
 *
 * @author team-member
 * @date 2026-04-27
 */
@Mapper
public interface BatchFlowRecordMapper extends BaseMapper<BatchFlowRecord> {

    /**
     * 查询某个批次的全部流转记录（新的在前）。
     */
    @Select("SELECT * FROM batch_flow_record WHERE batch_id = #{batchId} "
            + "ORDER BY created_at DESC, id DESC")
    List<BatchFlowRecord> selectByBatchId(@Param("batchId") Long batchId);

    /**
     * 查询批次流转记录（条件均可为空；{@code startTime}/{@code endTime} 为时间字符串）。
     */
    @Select("<script>SELECT * FROM batch_flow_record "
            + "<where>"
            + "<if test='batchId != null'> AND batch_id = #{batchId}</if>"
            + "<if test='flowType != null and flowType != \"\"'> AND flow_type = #{flowType}</if>"
            + "<if test='startTime != null and startTime != \"\"'>"
            + " AND created_at &gt;= CAST(#{startTime} AS timestamp)</if>"
            + "<if test='endTime != null and endTime != \"\"'>"
            + " AND created_at &lt;= CAST(#{endTime} AS timestamp)</if>"
            + "</where>"
            + " ORDER BY created_at DESC, id DESC</script>")
    List<BatchFlowRecord> selectFlowRecords(
        @Param("batchId") Long batchId,
        @Param("flowType") String flowType,
        @Param("startTime") String startTime,
        @Param("endTime") String endTime
    );

    /**
     * 查询产品追溯路径：按商品 ID / 商品编码过滤（两者均可为空，表示不过滤）。
     */
    @Select("<script>SELECT * FROM batch_flow_record "
            + "<where>"
            + "<if test='productId != null'> AND product_id = #{productId}</if>"
            + "<if test='productCode != null and productCode != \"\"'>"
            + " AND product_code = #{productCode}</if>"
            + "</where>"
            + " ORDER BY created_at ASC, id ASC</script>")
    List<BatchFlowRecord> selectTraceabilityPath(
        @Param("productId") Long productId,
        @Param("productCode") String productCode
    );
}
