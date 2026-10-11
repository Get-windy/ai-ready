package cn.aiedge.base.org;

/**
 * 「组织简要信息」查询契约（B7-3 法人间内部交易）。
 *
 * <p><b>为什么契约在 core-base、实现在 core-api</b>：内部往来单位的落点在
 * {@code erp-partner}（写 {@code biz_party}），而组织主数据 {@code sys_org} 在 {@code core-api} ——
 * 且 {@code core-api} 反向依赖 {@code erp-partner}（{@code core-api/pom.xml}）⇒
 * 业务模块**不能**直接引用 {@code SysOrgService}（会成环）。故抽本接口放 core-base，
 * 由 core-api 侧实现并委托给 {@code SysOrgService}（同 {@link LegalEntityProvider} 的既有范式）。
 *
 * <p><b>可选注入</b>：消费方用 {@code ObjectProvider} 注入，实现不存在时按「取不到组织信息」处理，
 * 不硬失败。</p>
 *
 * @author AI-Ready Team
 */
public interface OrgBriefProvider {

    /**
     * 取组织简要信息。
     *
     * @param orgId 组织 id（可为 null）
     * @return 组织简要；组织为空 / 不存在时返回 {@code null}
     */
    OrgBrief findById(Long orgId);

    /**
     * 组织简要信息（只含内部往来单位生成所需的字段，避免把整张 {@code sys_org} 泄露给业务模块）。
     */
    record OrgBrief(Long id, Long tenantId, String code, String name, String orgType, Long legalEntityId) {
    }
}
