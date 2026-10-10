package cn.aiedge.org.mapper;

import cn.aiedge.org.entity.SysAccountingBook;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 账套 Mapper（{@code sys_accounting_book}，B7-3）。
 *
 * <p>表带 {@code tenant_id} ⇒ 由租户拦截器自动补租户条件，手写查询也**不**重复写 tenant，
 * 避免两处口径漂移（与 {@code SysOrgMapper} 同口径）。</p>
 *
 * <p>三个 count 方法刻意把「排除自身」写成可选条件，供服务层做唯一性 / 单启用校验，
 * 也让单测能用显式入参驱动（不必解析 QueryWrapper）。</p>
 */
@Mapper
public interface SysAccountingBookMapper extends BaseMapper<SysAccountingBook> {

    /** 同租户内同编码的账套数（新增传 null / 编辑传排除自身 id）。 */
    @Select("<script>"
            + "SELECT COUNT(*) FROM sys_accounting_book WHERE deleted = 0 AND code = #{code}"
            + "<if test='excludeId != null'> AND id &lt;&gt; #{excludeId}</if>"
            + "</script>")
    Long countByCodeExcluding(@Param("code") String code, @Param("excludeId") Long excludeId);

    /** 同租户内已启用的账套数（排除自身）。 */
    @Select("<script>"
            + "SELECT COUNT(*) FROM sys_accounting_book WHERE deleted = 0 AND status = 1"
            + "<if test='excludeId != null'> AND id &lt;&gt; #{excludeId}</if>"
            + "</script>")
    Long countEnabledExcluding(@Param("excludeId") Long excludeId);

    /** 同一法人下已有的账套数（排除自身）—— 一个法人至多一本账。 */
    @Select("<script>"
            + "SELECT COUNT(*) FROM sys_accounting_book WHERE deleted = 0 AND org_id = #{orgId}"
            + "<if test='excludeId != null'> AND id &lt;&gt; #{excludeId}</if>"
            + "</script>")
    Long countByOrgExcluding(@Param("orgId") Long orgId, @Param("excludeId") Long excludeId);
}
