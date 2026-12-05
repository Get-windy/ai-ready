package cn.aiedge.integration.ipaas.mapper;

import cn.aiedge.integration.ipaas.entity.SyncConnector;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 连接器目录 Mapper（{@code sync_connector}）。
 *
 * <p><b>⚠️ 两个坑一起处理</b>：</p>
 * <ol>
 *   <li>本表<b>没有 {@code tenant_id} 列</b>且已登记在
 *       {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES}；为了不让「清单被改回」时
 *       悄悄把 SQL 注入坏，下面的查询额外标了
 *       {@code @InterceptorIgnore(tenantLine = "true")} —— 两道防线，多写一个注解换来的是
 *       「清单说漏了也不会让整页 500」。</li>
 *   <li>{@code capabilities} / {@code schema_json} 是 jsonb，这里用 {@code ::text} 显式转成
 *       字符串再交给 {@code MapJsonbTypeHandler} 反序列化 —— 驱动版本对 jsonb 的默认读法
 *       不完全一致（有的回 {@code PGobject}、有的回 {@code String}），显式转换只留一种。</li>
 * </ol>
 */
@Mapper
public interface SyncConnectorMapper extends BaseMapper<SyncConnector> {

    /**
     * 目录全量（按类型、编码排序；只取未删除的）。
     *
     * <p>连接器目录是**平台资产**：全局可见，不做租户过滤（租户能配哪个连接器由
     * {@code sync_data_source.source_type} 决定，不靠这张表隔离）。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT id, connector_code, connector_name, connector_type, adapter, version, "
            + "capabilities::text AS capabilities, schema_json::text AS schema_json, "
            + "status, create_time, update_time, deleted, version_no "
            + "FROM sync_connector WHERE deleted = 0 "
            + "ORDER BY connector_type, connector_code")
    List<SyncConnector> selectAll();

    /** 按编码取一个（目录维护/自检用；同样全局可见）。 */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT id, connector_code, connector_name, connector_type, adapter, version, "
            + "capabilities::text AS capabilities, schema_json::text AS schema_json, "
            + "status, create_time, update_time, deleted, version_no "
            + "FROM sync_connector WHERE deleted = 0 AND connector_code = #{connectorCode}")
    SyncConnector selectByCode(@Param("connectorCode") String connectorCode);
}
