package cn.aiedge.integration.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 同步死信（sync_dead_letter）
 *
 * <p>这张表由 sync-engine 写入（{@code core/dead_letter.py} 的 {@code record_failure}），
 * 是「哪条数据一直同步不成功」的唯一载体；Java 侧只做两件事：<b>读</b>与<b>重投</b>，
 * 绝不写 {@code attempts/error_*}（那些是引擎的账）。</p>
 *
 * <p><b>没有 BaseEntity 那套字段</b>：建表（V11.571.0）只有 {@code created_at} 时间戳，
 * 没有 {@code create_by/update_by/deleted}。所以本实体不挂统一基类、也不带
 * {@code @TableLogic} —— 死信只按状态走（pending/retrying/dead/resolved），不做软删。</p>
 *
 * <p>{@code id} 是库侧 BIGSERIAL 自增（不是雪花 ID），故 {@code IdType.AUTO}。</p>
 */
@Data
@Accessors(chain = true)
@TableName("sync_dead_letter")
public class SyncDeadLetter {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 稳定指纹 sha1(租户|配置|单据类型|页|单号)，同一条失败累加 attempts 而不是插新行 */
    private String fingerprint;

    private Long tenantId;

    /** 归属的同步配置（可能为空，例如还没落到具体配置就失败） */
    private Long configId;

    /** 单据类型（与 sync_history.bill_type 同口径） */
    private String billType;

    private Integer pageNo;

    /** 单据号（页级失败时可能为空） */
    private String billId;

    /** 失败摘要（表格里显示这一条） */
    private String errorMessage;

    /** 明细（最多 50 条错误，弹窗里看） */
    private String errorDetail;

    /** 累计失败次数，达到引擎的 DEAD_LETTER_MAX_ATTEMPTS（默认 5）即转 dead */
    private Integer attempts;

    /** pending=待重投 / retrying=重投中 / dead=超过上限已放弃 / resolved=已恢复 */
    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime lastAttemptAt;

    /** 下次可重投时间；置空表示「立刻可重投」（这就是人工重投做的事） */
    private LocalDateTime nextRetryAt;

    private LocalDateTime resolvedAt;
}
