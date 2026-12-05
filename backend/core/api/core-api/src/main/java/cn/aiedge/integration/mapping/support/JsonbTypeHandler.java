package cn.aiedge.integration.mapping.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.lang.reflect.Method;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * PostgreSQL <b>jsonb</b> 列的 Java 对象读写器（MyBatis TypeHandler）。
 *
 * <p><b>为什么必须要它</b>：本仓的 JDBC 连接没有开 {@code stringtype=unspecified}。
 * MyBatis-Plus 的 {@code insert/updateById} 会把 Java 值送成 varchar / 未知类型，
 * PG 对 jsonb 列直接拒绝：
 * {@code column "transform_config" is of type jsonb but expression is of type character varying}。
 * 这里用一个 {@code type=jsonb} 的 {@code PGobject} 显式发送，让 BaseMapper 的常规写入可用，
 * 而不必在每个入口手写 {@code CAST(? AS jsonb)}。</p>
 *
 * <p><b>驱动依赖用反射拿</b>：PG 驱动在本仓是 {@code runtime} 作用域，本模块编译期看不到
 * {@code org.postgresql.util.PGobject}，故构造段走反射（见 {@code pgJsonb}）。</p>
 *
 * <p><b>支持的类型</b>（按实体字段声明选择）：</p>
 * <ul>
 *   <li>{@code Map<String, Object>} —— 对象型配置（transform_config、items_json）；</li>
 *   <li>{@code List<Map<String, Object>>} 及任意 {@code List}/{@code Collection} —— 数组型快照（snapshot）；</li>
 *   <li>{@code Object} —— 值域不定时兜底（写时按运行时类型序列化）。</li>
 * </ul>
 *
 * <p><b>读取</b>：统一先取字符串再按目标类型反序列化；空串 / {@code null} 返回 {@code null}
 * （由调用方决定是否给默认值），非法 JSON 抛 {@link SQLException} 而不是静默返回 null ——
 * 静默吞掉会把「数据坏了」表现成「配置丢了」，事后无从归因。</p>
 */
@MappedTypes({Object.class})
public class JsonbTypeHandler extends BaseTypeHandler<Object> {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 写入前把 Java 对象序列化成 JSON 文本（按 jsonb 类型发送） */
    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, Object parameter, JdbcType jdbcType)
            throws SQLException {
        ps.setObject(i, pgJsonb(write(parameter)));
    }

    /**
     * 构造 {@code org.postgresql.util.PGobject}（{@code type=jsonb}）。
     *
     * <p><b>为什么用反射而不是直接 import</b>：PG 驱动在本仓是 {@code runtime} 作用域
     * （{@code core-base/pom.xml}），本模块编译期看不到 {@code org.postgresql.*}。
     * 编译期直接 import 会编译失败（实测：「程序包 org.postgresql.util 不存在」）；
     * 而给本模块加一个 compile 依赖又会让「驱动只由一处引入」的口径被打散。
     * 反射只在**运行期**解析（驱动必然在 classpath 上），编译期零依赖，方法签名也没变。</p>
     */
    private static Object pgJsonb(String json) throws SQLException {
        try {
            Class<?> pgObjectClass = Class.forName("org.postgresql.util.PGobject");
            Object pgObject = pgObjectClass.getDeclaredConstructor().newInstance();
            Method setType = pgObjectClass.getMethod("setType", String.class);
            Method setValue = pgObjectClass.getMethod("setValue", String.class);
            setType.invoke(pgObject, "jsonb");
            setValue.invoke(pgObject, json);
            return pgObject;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new SQLException(
                    "无法构造 PGobject(jsonb)：请确认 PostgreSQL JDBC 驱动在运行期 classpath 上", e);
        }
    }

    @Override
    public Object getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return read(rs.getString(columnName), Object.class);
    }

    @Override
    public Object getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return read(rs.getString(columnIndex), Object.class);
    }

    @Override
    public Object getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return read(cs.getString(columnIndex), Object.class);
    }

    // ==================== 集合型字段的读法（map / list of map） ====================

    /**
     * 读成 {@code Map<String,Object>}。
     *
     * <p>单独提供是因为 MyBatis 对 {@code Map} 有内建 {@code MapTypeHandler} 的匹配优先级问题：
     * 实体字段声明为 {@code Map<String,Object>} 时若只挂基类，部分版本会走到内建处理器导致
     * 「jsonb 字符串原样塞进 map」。让实体字段直接用它，类型确定。</p>
     */
    public static class MapJsonbTypeHandler extends BaseTypeHandler<Map<String, Object>> {

        @Override
        public void setNonNullParameter(PreparedStatement ps, int i, Map<String, Object> parameter, JdbcType jdbcType)
                throws SQLException {
            new JsonbTypeHandler().setNonNullParameter(ps, i, parameter, jdbcType);
        }

        @Override
        public Map<String, Object> getNullableResult(ResultSet rs, String columnName) throws SQLException {
            return readMap(rs.getString(columnName));
        }

        @Override
        public Map<String, Object> getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
            return readMap(rs.getString(columnIndex));
        }

        @Override
        public Map<String, Object> getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
            return readMap(cs.getString(columnIndex));
        }
    }

    /** 读成 {@code List<Map<String,Object>>}（快照数组列） */
    public static class ListJsonbTypeHandler extends BaseTypeHandler<List<Map<String, Object>>> {

        @Override
        public void setNonNullParameter(PreparedStatement ps, int i, List<Map<String, Object>> parameter,
                                        JdbcType jdbcType) throws SQLException {
            new JsonbTypeHandler().setNonNullParameter(ps, i, parameter, jdbcType);
        }

        @Override
        public List<Map<String, Object>> getNullableResult(ResultSet rs, String columnName) throws SQLException {
            return readListOfMap(rs.getString(columnName));
        }

        @Override
        public List<Map<String, Object>> getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
            return readListOfMap(rs.getString(columnIndex));
        }

        @Override
        public List<Map<String, Object>> getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
            return readListOfMap(cs.getString(columnIndex));
        }
    }

    // ==================== 供实体/服务复用的静态工具 ====================

    /** 序列化为 JSON 文本；{@code null} → {@code "null"}（jsonb 里就是 JSON null） */
    public static String write(Object value) throws SQLException {
        if (value == null) {
            return "null";
        }
        if (value instanceof String text) {
            // 已经是 JSON 文本（快照反序列化后再写回等场景）：原样发送
            return text;
        }
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new SQLException("jsonb 序列化失败: " + value.getClass().getName(), e);
        }
    }

    /** 反序列化为目标类型；空值返回 {@code null} */
    public static <T> T read(String json, Class<T> type) throws SQLException {
        if (json == null || json.isBlank() || "null".equals(json)) {
            return null;
        }
        try {
            return MAPPER.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new SQLException("jsonb 反序列化失败: " + preview(json), e);
        }
    }

    /** 读成 {@code Map<String,Object>}（对象型 jsonb 列） */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> readMap(String json) throws SQLException {
        Object value = read(json, Object.class);
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return null;
    }

    /** 读成 {@code List<Map<String,Object>>}（数组型 jsonb 列，如 revision.snapshot） */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> readListOfMap(String json) throws SQLException {
        Object value = read(json, Object.class);
        if (value instanceof List<?> list) {
            return (List<Map<String, Object>>) list;
        }
        return null;
    }

    private static String preview(String json) {
        return json.length() > 120 ? json.substring(0, 120) + "…" : json;
    }
}
