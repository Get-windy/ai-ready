package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.dto.PartyContactRow;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyQueryParam;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.service.IService;

import java.time.LocalDate;
import java.util.List;

public interface PartyService extends IService<Party> {

    /** 往来单位身份（`biz_party.roles` 的取值；`roles` 为逗号分隔的多身份） */
    String ROLE_CUSTOMER = "CUSTOMER";
    String ROLE_SUPPLIER = "SUPPLIER";
    String ROLE_LOGISTICS = "LOGISTICS";

    Party getByPartyCode(String partyCode);

    List<Party> listByPartyType(Integer partyType);

    List<Party> listByCategoryId(Long categoryId);

    boolean checkPartyCodeExists(String partyCode);

    boolean checkPartyCodeExists(String partyCode, Long excludeId);

    boolean updatePartyStatus(Long partyId, Integer status);

    List<Party> listByPartyLevel(String partyLevel);

    List<Party> listByStatus(Integer status);

    Party getPartyDetailById(Long partyId);

    boolean hasTransactions(Long partyId);

    /**
     * **往来单位的唯一删除入口**（原三条删除路径收敛到此）。
     *
     * <p>为什么必须唯一：`biz_party` 一张表上原本有 `/api/erp/party`、`/api/erp/md/customer`、
     * `/api/supplier` 三处删除实现，其中两处是裸 `removeById`（无引用校验、无级联、不分身份），
     * 另一处（供应商）有身份语义 —— 同一实体三份权威、语义还不同。</p>
     *
     * <p>三条语义：</p>
     * <ol>
     *   <li><b>有引用则拒绝</b>：该单位已被任一业务单据引用 → 抛 400，引导改用「停用」
     *       （主数据被单据引用时删除是错的）；</li>
     *   <li><b>多身份只摘身份、单身份才软删主体</b>：避免"从客户页删一次，供应商/物流身份一起消失"；</li>
     *   <li><b>级联按归属</b>：单位级附属（联系人关联、附件）只在**整体软删**时级联；
     *       身份级附属（等级关系）在**摘该身份**时级联。联系人是独立实体，只删关联行、不删联系人。</li>
     * </ol>
     *
     * @param partyId 往来单位 ID
     * @param role    要移除的身份（{@link #ROLE_CUSTOMER}/{@link #ROLE_SUPPLIER}/{@link #ROLE_LOGISTICS}）；
     *                传 null 表示"不区分身份、直接删主体"（通用往来单位页）
     * @throws cn.aiedge.common.exception.BusinessException 主体不存在 / 不具备该身份 / 已被单据引用
     */
    void removeParty(Long partyId, String role);

    /**
     * 分页查询往来单位
     */
    IPage<Party> getPartyPage(String keyword, Integer partyType, Integer status,
                              Long categoryId, String settleType, String region,
                              String handler, String address,
                              LocalDate createTimeStart, LocalDate createTimeEnd,
                              LocalDate lastTradeStart, LocalDate lastTradeEnd,
                              Integer pageNum, Integer pageSize);

    /**
     * 分页查询往来单位（支持多重身份合并）。
     * <p>
     * showAsCustomer=true 时，除 party_type=partyType 的记录外，额外纳入
     * roles 中包含该类型身份的往来单位（对标「显示客户中的供应商」/「显示供应商中的客户」）。
     * </p>
     */
    IPage<Party> getPartyPageByRole(String keyword, Integer partyType, Integer status,
                                    Long categoryId, String settleType,
                                    LocalDate createTimeStart, LocalDate createTimeEnd,
                                    Boolean showAsCustomer, Integer pageNum, Integer pageSize);

    /**
     * 客户列表分页（资料 → 往来单位 → 客户 → 全部客户子标签，18 项查询条件全量生效）
     */
    IPage<Party> getCustomerPage(PartyQueryParam query, Integer pageNum, Integer pageSize);

    /**
     * 会员管理分页（客户 → 会员管理子标签）
     */
    IPage<Party> getMemberPage(PartyQueryParam query, Integer pageNum, Integer pageSize);

    /**
     * 全部联系人分页（客户 → 全部联系人子标签，联系人 × 归属客户联表）
     */
    IPage<PartyContactRow> getContactPage(PartyQueryParam query, Integer pageNum, Integer pageSize);

    /**
     * 搜索往来单位（下拉选择用）
     */
    List<Party> search(String keyword, Integer partyType);

    /**
     * 搜索往来单位（下拉选择用；支持携带数据权限条件 ids/regionIds/gradeIds）。
     */
    List<Party> search(PartyQueryParam query);

    /**
     * 获取往来单位列表（不分页）
     */
    List<Party> getPartyList(Integer partyType, Integer status, Integer pageSize);

    /**
     * 获取往来单位列表（不分页；支持携带数据权限条件 ids/regionIds/gradeIds）。
     */
    List<Party> getPartyList(PartyQueryParam query);

    /**
     * 根据前缀获取下一个编号序号
     */
    Integer getNextSeq(String prefix);
}
