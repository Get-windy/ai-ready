package cn.aiedge.erp.printing.support;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.postgresql.util.PGobject;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * PostgreSQL jsonb 列的 String 读写器。
 *
 * <p>本仓未开 {@code stringtype=unspecified}；MyBatis-Plus 的 BaseMapper
 * {@code insert/updateById} 会把 String 当 varchar 发送，PG 直接报
 * 「column "template_json" is of type jsonb but expression is of type character varying」。
 * 这里用 {@link PGobject} 显式按 jsonb 发送，模板的创建/保存/发布/下线/版本快照
 * 才能走 BaseMapper，而不必每个入口各写一遍 {@code CAST(... AS jsonb)}。</p>
 */
public class JsonbStringTypeHandler extends BaseTypeHandler<String> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, String parameter, JdbcType jdbcType)
            throws SQLException {
        PGobject json = new PGobject();
        json.setType("jsonb");
        json.setValue(parameter);
        ps.setObject(i, json);
    }

    @Override
    public String getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return rs.getString(columnName);
    }

    @Override
    public String getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return rs.getString(columnIndex);
    }

    @Override
    public String getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return cs.getString(columnIndex);
    }
}
