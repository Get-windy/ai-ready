package cn.aiedge.erp.finance.subjectmap.service;

import cn.aiedge.erp.finance.subjectmap.AccountingSubjectRole;
import cn.aiedge.erp.finance.subjectmap.dto.AccountingSubjectMapVO;

import java.util.List;

/**
 * 记账科目映射：管理端读写 + 记账时的科目解析。
 */
public interface AccountingSubjectMapService {

    /**
     * 记账时取某角色当前生效的科目码。
     *
     * <p>取数优先级：**本租户覆盖行 → 全局默认行(tenant_id=0) → 代码默认值**
     * （{@link AccountingSubjectRole#getDefaultCode()}）。最后那层回落是刻意留的：
     * 配置表被清空、迁移没跑、租户恢复过默认，都不该让单据记不了账 —— 回落值就是
     * 本次改造前写死在代码里的那一个，结果与改造前一致。</p>
     *
     * <p>无会话租户（平台超管未选定租户、调度线程）时只按全局行 + 代码默认解析。</p>
     */
    String codeOf(AccountingSubjectRole role);

    /**
     * 管理界面用：列出全部记账角色 + 当前生效科目码 + 是否被本租户覆盖。
     */
    List<AccountingSubjectMapVO> list();

    /**
     * 保存本租户的覆盖配置（只处理传上来的角色，其余不动）。
     *
     * <p>每个科目码都会校验「在该租户的会计科目档案里存在」—— 不校验的话，
     * 配错一个码会让**后续每一张单据**在生成凭证时抛「科目编码不存在」，
     * 而那段代码的语义是「记账失败不阻断单据」，故障会以「单据正常但账上没有」
     * 这种最难查的形态出现。</p>
     */
    void save(List<AccountingSubjectMapVO> items);

    /** 恢复默认：删掉本租户该角色的覆盖行，回落全局行/代码默认 */
    void reset(String roleKey);
}
