package cn.aiedge.erp.b2b.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * AI 同事的应答节奏（{@code mall_chat_ai_rule}，迁移 {@code V11.707.0}）。
 *
 * <p>AI 与人工同事同权限、同窗口；这里只决定「什么时候把委托交给 AI」，
 * 不改变任何鉴权或投递语义。</p>
 */
@Data
@TableName("mall_chat_ai_rule")
public class MallChatAiRule implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private Boolean enabled;

    /** HH:mm */
    private String workStart;

    private String workEnd;

    /** 上班时间：买家消息后多少秒交给 AI */
    private Integer workDelaySeconds;

    /** 下班时间：买家消息后多少秒交给 AI */
    private Integer offDelaySeconds;

    /** 人工刚回复过时，AI 至少等待这么久再接手（不抢话） */
    private Integer humanWaitSeconds;

    /** 下班自动提示语；为空则不发 */
    private String offHoursNotice;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
