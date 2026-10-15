package cn.aiedge.erp.finance.subjectmap.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 记账科目映射（业务角色 → 会计科目码）。
 *
 * <p>一行 = 某租户把某个记账角色指向某个科目。{@code tenant_id = 0} 是**全局默认行**
 * （标准科目表口径，迁移 V11.642.0 按改造前代码里的字面量播种）；租户行覆盖全局行。</p>
 *
 * <p><b>读路径必须绕过多租户插件</b>：本表有 {@code tenant_id} 列，插件会给查询注入
 * {@code tenant_id = <会话租户>}，于是 {@code tenant_id = 0} 的全局行永远读不到
 * （同 {@code sys_config} 那个 P0）。所以 Mapper 里每条 SQL 都手工
 * {@code @InterceptorIgnore(tenantLine = "true")} 并自己写 {@code tenant_id IN (0, ?)}，
 * 见 {@link cn.aiedge.erp.finance.subjectmap.mapper.AccountingSubjectMapMapper}。</p>
 */
@Data
@Accessors(chain = true)
@TableName("finance_accounting_subject_map")
public class AccountingSubjectMap {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 0 = 全局默认；≥2 = 租户覆盖行（1 是平台自用租户） */
    private Long tenantId;

    /** 记账角色，取值见 {@link cn.aiedge.erp.finance.subjectmap.AccountingSubjectRole#getKey()} */
    private String roleKey;

    /** 会计科目编码（外键语义指向 finance_account_subject.subject_code） */
    private String subjectCode;

    private String remark;

    /** 1 启用 0 停用；停用等同未配置，回落默认 */
    private Integer enabled;

    @TableLogic
    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private Long createBy;

    private Long updateBy;
}
