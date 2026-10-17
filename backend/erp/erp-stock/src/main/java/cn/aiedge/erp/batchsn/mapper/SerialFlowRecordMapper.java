package cn.aiedge.erp.batchsn.mapper;

import cn.aiedge.erp.batchsn.entity.SerialFlowRecord;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 序列号流转记录数据访问接口
 *
 * <p>⚠️ 2026-10-16 修复：本接口的自定义方法原先**全部没有 SQL**（既无 {@code @Select}
 * 注解，全仓也不存在 {@code SerialFlowRecordMapper.xml}），被调用时同样会抛
 * {@code BindingException: Invalid bound statement (not found)}。此处按 {@link SerialFlowRecord}
 * 实体列名补齐。</p>
 *
 * <p>说明：{@code serial_flow_record} 表**没有** {@code is_deleted} 列（只有 version / tenant_id），
 * 因此这里不做逻辑删除过滤；{@code tenant_id} 由租户拦截器自动注入。</p>
 *
 * @author team-member
 * @date 2026-04-27
 */
@Mapper
public interface SerialFlowRecordMapper extends BaseMapper<SerialFlowRecord> {

    /**
     * 查询序列号流转记录（按时间倒序，最新的在前）
     */
    @Select("SELECT * FROM serial_flow_record WHERE serial_id = #{serialId} "
            + "ORDER BY created_at DESC, id DESC")
    List<SerialFlowRecord> selectBySerialId(@Param("serialId") Long serialId);

    /**
     * 查询序列号完整流转历史（按时间正序，便于还原追溯路径）
     */
    @Select("SELECT * FROM serial_flow_record WHERE serial_no = #{serialNo} "
            + "ORDER BY created_at ASC, id ASC")
    List<SerialFlowRecord> selectFullHistory(@Param("serialNo") String serialNo);

    /**
     * 查询与指定状态相关的流转记录（变更前或变更后命中均算）
     */
    @Select("SELECT * FROM serial_flow_record WHERE serial_id = #{serialId} "
            + "AND (from_status = #{status} OR to_status = #{status}) "
            + "ORDER BY created_at DESC, id DESC")
    List<SerialFlowRecord> selectStatusChangeHistory(@Param("serialId") Long serialId,
                                                     @Param("status") String status);

    /**
     * 查询维修记录（flow_type = MAINTAIN，见 SerialNumberServiceImpl#recordFlow 的写入口径）
     */
    @Select("SELECT * FROM serial_flow_record WHERE serial_id = #{serialId} "
            + "AND flow_type = 'MAINTAIN' "
            + "ORDER BY created_at DESC, id DESC")
    List<SerialFlowRecord> selectMaintenanceRecords(@Param("serialId") Long serialId);
}
