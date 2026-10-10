package cn.aiedge.base.org;

/**
 * 「组织 → 所属法人」解析契约（B7-3）。
 *
 * <p><b>为什么契约在 core-base、实现在 core-api</b>：记账写路径在 {@code erp-finance}，
 * 而 {@code erp-finance} 被 {@code core-api} 反向依赖（{@code core-api/pom.xml}）⇒
 * 业务模块**不能**直接引用 {@code core-api} 的 {@code SysOrgService}（会成环）。
 * 因此把「解析法人」抽成本接口放在 core-base，由 core-api 侧实现并委托给
 * {@code SysOrgService#resolveLegalEntityId}。写路径用 {@code ObjectProvider} 可选注入，
 * 实现不存在时行为与改造前逐字一致（对齐 {@code TradeCreditTermProvider} 的既有范式）。</p>
 *
 * <p><b>取值口径与 {@code SysOrgService#resolveLegalEntityId} 完全一致</b>（单一事实来源在实现侧）：
 * {@code COMPANY} 节点返回自身 id；其余节点返回冗余列 {@code sys_org.legal_entity_id}；
 * 组织不存在或尚未挂到任何法人之下时返回 {@code null}。写路径**不瞎造**归属。</p>
 *
 * @author AI-Ready Team
 */
public interface LegalEntityProvider {

    /**
     * 解析某组织所属法人的 {@code sys_org.id}。
     *
     * @param orgId 组织 id（可为 null）
     * @return 所属法人 id；组织为空 / 不存在 / 未挂法人时返回 null
     */
    Long resolveLegalEntityId(Long orgId);
}
