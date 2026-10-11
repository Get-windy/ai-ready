package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.Party;

/**
 * 内部往来单位服务（B7-3 法人间内部交易）。
 *
 * <p>法人 A 的组织调货给法人 B 的组织 = **A 视同销售、B 视同采购**（不同纳税主体，须开票计税，
 * 不是同法人调拨那种"只挪库存"）。于是两边各需一个客户/供应商主体 —— 这个主体就是**对方法人**，
 * 由本服务按法人生成并维护一条虚拟往来单位（{@code biz_party.is_internal = 1}，
 * {@code roles = CUSTOMER,SUPPLIER} 既是客户又是供应商）。</p>
 *
 * <p><b>不手工删</b>：内部单位由系统生成，删除会破坏已开单据的往来主体引用；
 * 需要停用时走法人/组织的停用，而不是删这条记录。</p>
 */
public interface InternalPartyService {

    /**
     * 确保某法人的内部往来单位存在，返回它（**幂等**）。
     *
     * <p>已存在则直接返回；不存在则按组织信息生成一条。并发下由
     * {@code uk_biz_party_internal_org}（部分唯一索引）兜底，撞键则回读已存在的那条。</p>
     *
     * @param legalEntityOrgId 法人组织 id（{@code sys_org.id}，{@code org_type = COMPANY}）
     * @return 内部往来单位；参数为空或组织不存在时抛业务异常（调用方是写路径，须显式失败）
     */
    Party ensureInternalParty(Long legalEntityOrgId);

    /**
     * 取某法人的内部往来单位；不存在时返回 {@code null}（**只读、不创建**）。
     *
     * @param legalEntityOrgId 法人组织 id；为 null 时返回 null
     */
    Party getInternalParty(Long legalEntityOrgId);
}
