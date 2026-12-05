package cn.aiedge.integration.ipaas.entity;

import cn.aiedge.integration.mapping.support.JsonbTypeHandler.MapJsonbTypeHandler;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 外链同步**连接器目录**（{@code sync_connector}，迁移 V11.754.0）。
 *
 * <p>iPaaS 语境里「连接器」= 一个已实现、已测试通过的适配器能力声明（来源或目标），
 * 例如 {@code ql361}（来肯企汇，SOURCE）与 {@code ai_ready}（目标库，TARGET）。
 * 它<b>不是租户资产</b>：租户绑定的是 {@code sync_data_source}（一条配置），
 * 目录由平台维护、全租户可读。</p>
 *
 * <p><b>⚠️ 本表登记在 {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES}</b>，而且
 * <b>表结构上就没有 {@code tenant_id} 列</b> —— 不登记忽略时，租户插件会给 SELECT 注入
 * {@code AND tenant_id = <会话租户>}（字段不存在 ⇒ SQL 报错）、给 INSERT 自动补一列
 * （同样报错，并让整个事务回滚）。所以查询请走 {@code SyncConnectorMapper}，
 * 那里用手写 SQL + {@code @InterceptorIgnore} 把这件事**显式**了结。</p>
 *
 * <p>版本列名是 {@code version_no}（不是 {@code version}）：迁移里 {@code version} 已是
 * {@code VARCHAR(32)} 的适配器版本，再加乐观锁列只能改名，见 V11.754.0 建表语句。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_connector")
public class SyncConnector {

    @TableId(type = IdType.ASSIGN_ID)
    @TableField("id")
    private Long id;

    /** 连接器编码（唯一，如 ql361 / ai_ready） */
    private String connectorCode;

    /** 展示名（如「来肯企汇 ql361」） */
    private String connectorName;

    /** SOURCE = 数据来源，TARGET = 数据目标 */
    private String connectorType;

    /** 适配器实现路径（如 adapters.sources.ql361），便于运维定位代码 */
    private String adapter;

    /** 适配器版本（VARCHAR，如 v2） */
    private String version;

    /** 能力声明（jsonb 对象）：incremental / masterData / upsert / rateLimit … */
    @TableField(value = "capabilities", typeHandler = MapJsonbTypeHandler.class)
    private Map<String, Object> capabilities;

    /** 源字段 schema 摘要（jsonb 对象；当前种子为空对象） */
    @TableField(value = "schema_json", typeHandler = MapJsonbTypeHandler.class)
    private Map<String, Object> schemaJson;

    /** 状态：1 = 可用，0 = 停用 */
    private Integer status;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    @TableField("deleted")
    private Integer deleted;

    /** 乐观锁列（迁移里是 {@code version_no}，与上面的适配器 {@code version} 是两列） */
    @TableField("version_no")
    private Integer versionNo;
}
