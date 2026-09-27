package cn.aiedge.permission.mapper;

import cn.aiedge.permission.entity.RecordRule;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface RecordRuleMapper extends BaseMapper<RecordRule> {

    @Select("SELECT * FROM sys_record_rule WHERE model_name = #{modelName} AND active = true AND deleted = 0")
    List<RecordRule> selectByModel(@Param("modelName") String modelName);

    @Select("SELECT * FROM sys_record_rule WHERE model_name = #{modelName} AND user_id = #{userId} AND active = true AND deleted = 0")
    List<RecordRule> selectByModelAndUser(@Param("modelName") String modelName, @Param("userId") Long userId);

    /**
     * 按模型名 + 组查规则；两个条件都可选（{@code null} 表示「不限该维度」）。
     *
     * <p>此前 SQL 把 {@code model_name = #{modelName}} 写死，导致"按组查全部模型的规则"
     * （{@code getRulesByGroup} 传 {@code modelName=null}）恒返回空集 —— 语义上静默失效。</p>
     */
    @Select("""
            <script>
            SELECT * FROM sys_record_rule
            WHERE active = true AND deleted = 0
            <if test="modelName != null and modelName != ''"> AND model_name = #{modelName} </if>
            <if test="groupId != null"> AND group_id = #{groupId} </if>
            </script>
            """)
    List<RecordRule> selectByModelAndGroup(@Param("modelName") String modelName, @Param("groupId") Long groupId);

    @Select("SELECT * FROM sys_record_rule WHERE model_name = #{modelName} AND global = true AND active = true AND deleted = 0")
    List<RecordRule> selectGlobalRules(@Param("modelName") String modelName);

    @Select("SELECT * FROM sys_record_rule WHERE user_id = #{userId} AND active = true AND deleted = 0")
    List<RecordRule> selectByUser(@Param("userId") Long userId);

    /**
     * 一次取回某模型下、命中给定组（本仓「组」即角色）的全部启用规则。
     *
     * <p>走 {@code #{} + foreach} 而非 {@code ${}} 字符串拼接：后者是 SQL 注入面，
     * 且一旦调用方漏了数字校验就没有第二道防线。参数是 {@code Collection<Long>}，
     * 类型本身即约束。</p>
     */
    @Select("""
            <script>
            SELECT * FROM sys_record_rule
            WHERE model_name = #{modelName} AND active = true AND deleted = 0
              AND group_id IN
              <foreach collection="groupIds" item="gid" open="(" separator="," close=")">#{gid}</foreach>
            </script>
            """)
    List<RecordRule> selectByModelAndGroups(@Param("modelName") String modelName,
                                            @Param("groupIds") Collection<Long> groupIds);

    /**
     * 列出「已配置启用中记录规则」的模型名（去重）。
     *
     * <p>供数据层拦截器做**零开销短路**：集合为空即「一条规则都没配」，拦截器在解析 SQL、
     * 查会话之前就返回，不影响任何查询的行为。表 0 行时本方法返回空集合。</p>
     */
    @Select("SELECT DISTINCT model_name FROM sys_record_rule WHERE active = true AND deleted = 0")
    List<String> selectActiveModelNames();
}