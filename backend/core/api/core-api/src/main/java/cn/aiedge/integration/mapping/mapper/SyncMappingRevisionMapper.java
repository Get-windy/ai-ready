package cn.aiedge.integration.mapping.mapper;

import cn.aiedge.integration.mapping.entity.SyncMappingRevision;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 发布快照 Mapper。
 *
 * <p>写入走 BaseMapper（{@code snapshot} 由 {@code JsonbTypeHandler} 按 jsonb 发送）；
 * 读取默认也走实体映射。下面的 {@code selectSnapshotsAsText} 提供显式 {@code ::text} 的读法，
 * 用于「实体映射怀疑被驱动类型干扰」时的排障路径 —— 两种读法都产出同一种结构
 * （{@code List<Map<String,Object>>}），调用方不必分叉。</p>
 */
@Mapper
public interface SyncMappingRevisionMapper extends BaseMapper<SyncMappingRevision> {

    /**
     * 方案的全部版本号（升序）。
     *
     * <p>表没有 tenant_id，归属由 profile_id 表达 —— 调用方必须先校验 profile 归属再调用。</p>
     */
    @Select("SELECT version FROM sync_mapping_revision WHERE profile_id = #{profileId} ORDER BY version ASC")
    List<Integer> selectVersions(@Param("profileId") Long profileId);

    /**
     * 以 jsonb 的文本形态读取快照（{@code snapshot::text}）。
     *
     * <p>用途：绕开「驱动把 jsonb 当成 PGobject/其它类型交给 TypeHandler」的不确定性，
     * 直接把 JSON 文本交回 Java 层反序列化。与实体读法结构一致。</p>
     */
    @Select("SELECT snapshot::text AS snapshot FROM sync_mapping_revision "
            + "WHERE profile_id = #{profileId} AND version = #{version} LIMIT 1")
    List<Map<String, Object>> selectSnapshotsAsText(@Param("profileId") Long profileId,
                                                    @Param("version") Integer version);
}
