package cn.aiedge.erp.finance.subjectmap.mapper;

import cn.aiedge.erp.finance.subjectmap.entity.AccountingSubjectMap;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 记账科目映射 Mapper。
 *
 * <p><b>为什么全部手写 SQL 且逐条 {@code @InterceptorIgnore(tenantLine = "true")}</b>：
 * 本表的设计口径是「{@code tenant_id = 0} 全局默认行 + 租户覆盖行」，而多租户插件
 * 会给查询注入 {@code tenant_id = <会话租户>} ⇒ 全局行永远读不到（同 {@code SysConfigMapper}
 * 踩过的那个 P0）。所以这里统一关掉插件、在 SQL 里自己写 {@code tenant_id IN (0, ?)}。</p>
 *
 * <p>写入同理：{@code MyBatisPlusConfig} 的租户拦截器会给 INSERT 补 {@code tenant_id} 列，
 * 与「要显式写 0 的全局行」相冲，故写路径一律显式给 {@code tenant_id}。</p>
 *
 * <p>主键由调用方用 {@code IdWorker.getId()} 生成后传入 —— 本表不带序列。</p>
 */
@Mapper
public interface AccountingSubjectMapMapper extends com.baomidou.mybatisplus.core.mapper.BaseMapper<AccountingSubjectMap> {

    /** 列别名 = 实体属性名，不依赖 map-underscore-to-camel-case */
    String COLS = "id, tenant_id AS \"tenantId\", role_key AS \"roleKey\", subject_code AS \"subjectCode\", "
            + "remark, enabled, deleted, create_time AS \"createTime\", update_time AS \"updateTime\", "
            + "create_by AS \"createBy\", update_by AS \"updateBy\"";

    /**
     * 取某个租户的**有效行集**：全局默认行 + 该租户自己的行。
     *
     * <p>按 {@code tenant_id} 升序返回 ⇒ 后面的行（租户行）覆盖前面的（全局行）。
     * 调用方按顺序折叠即可，不用再判优先级。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT " + COLS + " FROM finance_accounting_subject_map "
            + "WHERE deleted = 0 AND enabled = 1 AND tenant_id IN (0, #{tenantId}) "
            + "ORDER BY tenant_id ASC")
    List<AccountingSubjectMap> listEffective(@Param("tenantId") Long tenantId);

    /** 取某个租户自己配过的行（不含全局行），供管理界面区分「已覆盖 / 用默认」 */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT " + COLS + " FROM finance_accounting_subject_map "
            + "WHERE deleted = 0 AND tenant_id = #{tenantId}")
    List<AccountingSubjectMap> listByTenant(@Param("tenantId") Long tenantId);

    /** 单行取（用于 upsert 判存） */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT " + COLS + " FROM finance_accounting_subject_map "
            + "WHERE deleted = 0 AND tenant_id = #{tenantId} AND role_key = #{roleKey} LIMIT 1")
    AccountingSubjectMap findOne(@Param("tenantId") Long tenantId, @Param("roleKey") String roleKey);

    @InterceptorIgnore(tenantLine = "true")
    @Insert("INSERT INTO finance_accounting_subject_map "
            + "(id, tenant_id, role_key, subject_code, remark, enabled, deleted, create_time, update_time, create_by, update_by) "
            + "VALUES (#{id}, #{tenantId}, #{roleKey}, #{subjectCode}, #{remark}, 1, 0, now(), now(), #{createBy}, #{updateBy})")
    int insertRow(AccountingSubjectMap row);

    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE finance_accounting_subject_map "
            + "SET subject_code = #{subjectCode}, remark = #{remark}, enabled = 1, "
            + "update_time = now(), update_by = #{updateBy} "
            + "WHERE deleted = 0 AND tenant_id = #{tenantId} AND role_key = #{roleKey}")
    int updateRow(AccountingSubjectMap row);

    /** 「恢复默认」= 软删租户覆盖行，让它回落全局行/代码默认 */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE finance_accounting_subject_map SET deleted = 1, update_time = now(), update_by = #{updateBy} "
            + "WHERE deleted = 0 AND tenant_id = #{tenantId} AND role_key = #{roleKey}")
    int deleteByRole(@Param("tenantId") Long tenantId, @Param("roleKey") String roleKey,
                     @Param("updateBy") Long updateBy);
}
