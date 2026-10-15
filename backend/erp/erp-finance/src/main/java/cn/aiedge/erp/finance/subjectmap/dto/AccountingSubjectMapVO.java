package cn.aiedge.erp.finance.subjectmap.dto;

import lombok.Data;
import lombok.experimental.Accessors;

/**
 * 记账科目映射的一行（管理界面读写的载体）。
 *
 * <p>读时 {@code effectiveCode} 是解析后的生效值、{@code overridden} 说明它来自
 * 本租户覆盖还是默认；写时只认 {@code roleKey} + {@code subjectCode} + {@code remark}。</p>
 */
@Data
@Accessors(chain = true)
public class AccountingSubjectMapVO {

    /** 记账角色 key，见 {@link cn.aiedge.erp.finance.subjectmap.AccountingSubjectRole} */
    private String roleKey;

    /** 业务名称，如「应收账款」 */
    private String roleLabel;

    /** 这个位置代表什么（界面说明文字） */
    private String roleDesc;

    /** 改造前写死在代码里的科目码（界面上的「默认」） */
    private String defaultCode;

    /** 默认科目码对应的科目名称 */
    private String defaultCodeName;

    /** 当前生效的科目码 */
    private String effectiveCode;

    /** 当前生效科目码对应的科目名称 */
    private String effectiveCodeName;

    /** 生效值是否来自本租户的覆盖行 */
    private Boolean overridden;

    /** 覆盖行的备注（未覆盖时为空） */
    private String remark;
}
