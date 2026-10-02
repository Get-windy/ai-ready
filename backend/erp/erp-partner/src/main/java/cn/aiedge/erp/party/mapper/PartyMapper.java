package cn.aiedge.erp.party.mapper;

import cn.aiedge.erp.party.dto.PartyContactRow;
import cn.aiedge.erp.party.entity.Party;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PartyMapper extends BaseMapper<Party> {

    /**
     * 该往来单位是否已被任何**业务单据**引用（删除前的引用保护）。
     *
     * <p>⚠️ 原先这里查的是 `biz_party_transaction`（一张「交易流水」镜像表），
     * 但全仓**没有任何写入方**、实测 0 行 ⇒ 恒返回 false，"检查是否有交易记录"形同虚设。
     * 现在改为直接查真实单据表（根因修法：让方法名与实现一致）。</p>
     *
     * <p>口径三点：</p>
     * <ul>
     *   <li><b>不按租户过滤</b>：`biz_party.id` 是雪花 ID 全局唯一，单据里的外键已是全局标识；</li>
     *   <li><b>不过滤 `deleted`</b>：单据都是软删，软删的单据仍然引用着这个 id
     *       （删掉主体会让它的详情页失去主体档案），所以软删单据同样算"被引用"；</li>
     *   <li>`finance_payable.supplier_id` / `finance_receivable.customer_id` 是 <b>varchar</b>，
     *       其余 27 个引用列是 bigint ⇒ 只对这两处做 {@code ::text} 转换，避免全表隐式转换丢索引。</li>
     * </ul>
     */
    @Select("""
            SELECT EXISTS (
                -- 销售域
                SELECT 1 FROM erp_sale_order            WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_sale_outbound   WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_sale_exchange   WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_sale_pre_order  WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_sale_return     WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_sale_return_doc WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_retail_order    WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_customer_product_price WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_sale_price_track WHERE partner_id = #{partyId}
                -- 采购域
                UNION ALL SELECT 1 FROM erp_purchase_order     WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_purchase_inbound   WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_purchase_exchange  WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_purchase_return    WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_inquiry_quotation  WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM purchase_contract      WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_cost_sharing       WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_purchase_price_track WHERE partner_id = #{partyId}
                -- 资金 / 财务域
                UNION ALL SELECT 1 FROM erp_receipt          WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_pre_receipt      WHERE customer_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_payment          WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_pre_payment      WHERE supplier_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_ar_ap_adjust     WHERE partner_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_commission_record WHERE partner_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_expense_doc      WHERE partner_id = #{partyId}
                UNION ALL SELECT 1 FROM finance_receivable   WHERE customer_id = #{partyId}::text
                UNION ALL SELECT 1 FROM finance_payable      WHERE supplier_id = #{partyId}::text
                -- 库存 / 配送
                UNION ALL SELECT 1 FROM erp_stock_in   WHERE partner_id = #{partyId}
                UNION ALL SELECT 1 FROM erp_stock_out  WHERE partner_id = #{partyId}
                UNION ALL SELECT 1 FROM dms_task       WHERE customer_id = #{partyId}
            )
            """)
    boolean hasTransactions(@Param("partyId") Long partyId);

    /**
     * 客户列表分页（资料 → 往来单位 → 客户 → 全部客户子标签）
     * 覆盖对标 18 项查询条件：筛选条件 / 联系地址 / 新增日期 / 最近交易 / 结款方式 /
     * 客户级别 / 默认经手人 / 推广人 / 所属仓库 / 所属区域 / 客户来源 / 显示状态 /
     * 显示供应商中的客户 / 只显示开通商城账号 / 只显示无销售记录客户。
     */
    IPage<Party> selectCustomerPage(Page<Party> page, @Param("q") PartyQueryParam q);

    /**
     * 会员管理分页（会员名称 / 联系电话 / 客户 / 客户经手人 / 最近交易 /
     * 会员级别 / 会员卡状态 / 生日 / 年龄 / 当前积分）。
     */
    IPage<Party> selectMemberPage(Page<Party> page, @Param("q") PartyQueryParam q);

    /**
     * 全部联系人分页（联系人 × 归属客户联表）。
     */
    IPage<PartyContactRow> selectContactPage(Page<PartyContactRow> page, @Param("q") PartyQueryParam q);
}
