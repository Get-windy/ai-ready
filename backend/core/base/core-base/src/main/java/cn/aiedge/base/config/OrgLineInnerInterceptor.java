package cn.aiedge.base.config;

import cn.aiedge.base.org.OrgContextHolder;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.update.Update;

/**
 * 组织维度隔离插件（B7-2）。
 *
 * <p><b>读 / 改（SELECT / UPDATE / DELETE）</b>：仅当 {@link OrgContextHolder} 非空、且表在
 * {@link MyBatisPlusConfig#isOrgDimensionTable(String)} 清单内时，注入 {@code org_id = ?}。
 * 复用 MyBatis-Plus 的 {@link TenantLineInnerInterceptor} 范式（与租户插件同款），把「组织」当作
 * 第二维租户处理，从而自动覆盖 SELECT / 子查询 / UPDATE / DELETE。</p>
 *
 * <p><b>写（INSERT）刻意不注入</b>：{@link #processInsert} 覆写为**空实现**。理由见设计书
 * §10.5 第 1、4 点 —— 单据头的 {@code org_id} 是**用户在单据上显式选的**（默认取用户默认组织，
 * 见 {@code OrgAttributionResolver}），绝不能被「当前按哪个组织筛选」的上下文偷偷改写。
 * 落库值只来自实体（= 单据头）字段，不由本插件盖章。</p>
 *
 * <p><b>无上下文 ⇒ 不注入</b>：{@link #shouldSkip()} 只看 {@link OrgContextHolder#get()}；
 * 为 null 时直接放行，行为与未引入本插件时逐字一致（可灰度、可回滚）。</p>
 *
 * <p><b>先租户、后组织</b>：本插件在拦截器链上**紧随租户插件之后**注册，租户条件由租户插件独立注入，
 * 两者叠加 ⇒ 组织过滤绝不会让 A 租户看到 B 租户的数据。</p>
 *
 * @author AI-Ready Team
 */
public class OrgLineInnerInterceptor extends TenantLineInnerInterceptor {

    public OrgLineInnerInterceptor(TenantLineHandler orgLineHandler) {
        super(orgLineHandler);
    }

    /** 无组织上下文 ⇒ 跳过（等价于「全部组织」）。 */
    private boolean shouldSkip() {
        return OrgContextHolder.get() == null;
    }

    @Override
    protected void processSelect(Select select, int index, String sql, Object obj) {
        if (shouldSkip()) {
            return;
        }
        super.processSelect(select, index, sql, obj);
    }

    @Override
    protected void processUpdate(Update update, int index, String sql, Object obj) {
        if (shouldSkip()) {
            return;
        }
        super.processUpdate(update, index, sql, obj);
    }

    @Override
    protected void processDelete(Delete delete, int index, String sql, Object obj) {
        if (shouldSkip()) {
            return;
        }
        super.processDelete(delete, index, sql, obj);
    }

    /**
     * INSERT **不注入 org_id**。
     *
     * <p>与租户插件（{@code AiReadyTenantLineInnerInterceptor#processInsert} 必须盖章）相反：
     * 组织维度的落库值来自单据头字段，不是「当前筛选上下文」。若在这里按上下文补列，
     * 就会覆盖用户在单据上选的主体 —— 那正是红线所禁止的「从全局上下文偷偷覆盖用户显式选择的值」。</p>
     */
    @Override
    protected void processInsert(Insert insert, int index, String sql, Object obj) {
        // 有意为空：写路径的 org_id 由单据头决定。
    }
}
