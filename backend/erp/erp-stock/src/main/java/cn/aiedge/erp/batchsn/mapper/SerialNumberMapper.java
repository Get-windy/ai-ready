package cn.aiedge.erp.batchsn.mapper;

import cn.aiedge.erp.batchsn.entity.SerialFlowRecord;
import cn.aiedge.erp.batchsn.entity.SerialNumber;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Date;
import java.util.List;

/**
 * 序列号数据访问接口
 *
 * <p>⚠️ 2026-10-16 修复：本接口的自定义方法原先**全部没有 SQL**（既无 {@code @Select}/{@code @Update}
 * 注解，全仓也不存在 {@code SerialNumberMapper.xml}），凡被调用即抛
 * {@code BindingException: Invalid bound statement (not found)}。此处按 {@link SerialNumber}
 * 实体列名补齐，风格与 {@link BatchNumberMapper} 保持一致。</p>
 *
 * <p>注意：自定义 SQL **不经过 MyBatis-Plus 的逻辑删除与乐观锁**，故：
 * ① 每条基于 {@code serial_number} 的查询都显式写 {@code is_deleted = 0}；
 * ② 写操作显式 {@code version = version + 1} 维持版本单调。
 * {@code tenant_id} 由租户拦截器自动注入（表上有该列，且不在 {@code IGNORE_TENANT_TABLES} 中），
 * 与 {@link BatchNumberMapper} 的处理方式一致，因此这里不再手写租户条件。</p>
 *
 * @author team-member
 * @date 2026-04-27
 */
@Mapper
public interface SerialNumberMapper extends BaseMapper<SerialNumber> {

    /**
     * 根据序列号查询（同一个序列号若存在历史软删行，取最新一条未删除记录）
     */
    @Select("SELECT * FROM serial_number WHERE serial_no = #{serialNo} AND is_deleted = 0 "
            + "ORDER BY id DESC LIMIT 1")
    SerialNumber selectBySerialNo(@Param("serialNo") String serialNo);

    /**
     * 查询质保即将到期的序列号：质保结束日期在 [今天, 今天+warningDays] 之间。
     *
     * @param warningDays 提前预警天数
     * @param currentTime 基准时间（取日期部分，便于测试与复现）
     */
    @Select("SELECT * FROM serial_number WHERE is_deleted = 0 "
            + "AND warranty_end_date IS NOT NULL "
            + "AND warranty_end_date >= CAST(#{currentTime} AS date) "
            + "AND warranty_end_date <= CAST(#{currentTime} AS date) + make_interval(days => #{warningDays}) "
            + "ORDER BY warranty_end_date ASC")
    List<SerialNumber> selectWarrantyExpiring(@Param("warningDays") int warningDays,
                                              @Param("currentTime") Date currentTime);

    /**
     * 查询质保已到期的序列号（质保结束日期早于基准日期）
     */
    @Select("SELECT * FROM serial_number WHERE is_deleted = 0 "
            + "AND warranty_end_date IS NOT NULL "
            + "AND warranty_end_date < CAST(#{currentTime} AS date) "
            + "ORDER BY warranty_end_date ASC")
    List<SerialNumber> selectWarrantyExpired(@Param("currentTime") Date currentTime);

    /**
     * 查询指定序列号的流转历史。
     *
     * <p>语义是「流转记录」而不是「序列号主表行」，故返回 {@link SerialFlowRecord}；
     * 数据来自 {@code serial_flow_record}（该表没有 {@code is_deleted} 列，不做逻辑删除过滤）。</p>
     */
    @Select("SELECT * FROM serial_flow_record WHERE serial_no = #{serialNo} "
            + "ORDER BY created_at ASC, id ASC")
    List<SerialFlowRecord> selectFlowHistory(@Param("serialNo") String serialNo);

    /**
     * 根据产品查询序列号列表
     */
    @Select("SELECT * FROM serial_number WHERE is_deleted = 0 AND product_id = #{productId} "
            + "ORDER BY created_at DESC")
    List<SerialNumber> selectByProductId(@Param("productId") Long productId);

    /**
     * 查询指定状态的序列号
     */
    @Select("SELECT * FROM serial_number WHERE is_deleted = 0 AND sn_status = #{status} "
            + "ORDER BY created_at DESC")
    List<SerialNumber> selectByStatus(@Param("status") String status);

    /**
     * 批量更新序列号状态。
     *
     * <p>{@code newStage} 为空时保留原阶段（与单条更新时 {@code stage == null} 的语义一致）。
     * 手工写 {@code version = version + 1}：自定义 UPDATE 不经过 {@code @Version} 插件。</p>
     */
    @Update("<script>UPDATE serial_number SET sn_status = #{newStatus}, "
            + "<if test='newStage != null and newStage != \"\"'>sn_stage = #{newStage}, </if>"
            + "updated_by = #{updaterId}, updated_at = NOW(), version = version + 1 "
            + "WHERE is_deleted = 0 AND id IN "
            + "<foreach collection='serialIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int updateSerialStatus(@Param("serialIds") List<Long> serialIds,
                           @Param("newStatus") String newStatus,
                           @Param("newStage") String newStage,
                           @Param("updaterId") String updaterId);
}
