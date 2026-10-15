package cn.aiedge.integration.mapper;

import cn.aiedge.integration.model.SyncDataSourceConfig;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 同步数据源配置 Mapper
 */
@Mapper
public interface SyncDataSourceConfigMapper extends BaseMapper<SyncDataSourceConfig> {

    /**
     * 根据租户ID查询启用的配置
     */
    @Select("SELECT * FROM sync_data_source WHERE tenant_id = #{tenantId} AND status = 1 AND deleted = 0")
    List<SyncDataSourceConfig> selectEnabledByTenantId(@Param("tenantId") Long tenantId);

    /**
     * 根据租户和来源类型查询配置
     */
    @Select("SELECT * FROM sync_data_source WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} AND deleted = 0")
    SyncDataSourceConfig selectByTenantAndSource(@Param("tenantId") Long tenantId, @Param("sourceType") String sourceType);

    /**
     * 查询所有启用的配置（供同步引擎使用）
     */
    @Select("SELECT * FROM sync_data_source WHERE status = 1 AND deleted = 0")
    List<SyncDataSourceConfig> selectAllEnabled();

    /**
     * 扫描**仍是明文**的口令（无 {@code enc:v1:} 前缀）—— 供启动时的一次性加密迁移使用。
     *
     * <p>刻意手写 SQL 且**不带租户条件**：迁移要覆盖所有租户，而 MyBatis-Plus 的租户插件
     * 在启动阶段没有会话租户，注入进去的条件会把所有行都排除掉。</p>
     */
    @Select("SELECT id, source_password FROM sync_data_source "
            + "WHERE deleted = 0 AND source_password IS NOT NULL AND source_password <> '' "
            + "AND source_password NOT LIKE 'enc:v1:%'")
    List<SyncDataSourceConfig> selectPlaintextCredentials();

    /**
     * 把指定 id 的明文口令替换为密文。
     *
     * <p>{@code AND source_password = #{plain}} 是**乐观条件**：若期间有别的实例/请求
     * 已经把它改成密文，这里会更新 0 行 —— 而不是把用户刚改的新口令覆盖成旧密文。</p>
     */
    @Update("UPDATE sync_data_source SET source_password = #{enc}, update_time = NOW() "
            + "WHERE id = #{id} AND source_password = #{plain}")
    int updateCredentialCiphertext(@Param("id") Long id,
                                   @Param("plain") String plain,
                                   @Param("enc") String enc);
}
