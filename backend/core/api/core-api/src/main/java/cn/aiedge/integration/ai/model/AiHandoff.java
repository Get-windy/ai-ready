package cn.aiedge.integration.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 客户询问委托（{@code ai_handoff}，迁移 {@code V11.706.0}）。
 *
 * <p>状态唯一权威在 AI-Ready：{@code PENDING → PROCESSING → REPLIED / CLOSED}。
 * 拉取方只持有租约（{@code lease_owner + lease_expires_at}），不回写第二套状态机。</p>
 */
@Data
@TableName("ai_handoff")
public class AiHandoff implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_REPLIED = "REPLIED";
    public static final String STATUS_CLOSED = "CLOSED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    /** 委托单号，回信时原样带回 */
    private String handoffNo;

    /** AI-Ready 侧会话 ID；回信必须匹配 */
    private String conversationId;

    /** 客户消息幂等键：同一消息只入一条 */
    private String messageId;

    /** 商城买家 = shop_user.id（回信投递对象） */
    private Long buyerId;

    /** ERP 客户 = biz_party.id */
    private Long customerId;

    private String customerName;

    /** 客户原话 */
    private String content;

    /** normal / urgent */
    private String priority;

    private String relatedOrderNo;

    private LocalDateTime deadlineAt;

    /** 早于该时间不投递给拉取方（AI 应答节奏）；为空表示立即可领 */
    private LocalDateTime availableAt;

    private String status;

    /** 当前租约持有者 = sys_user.id；超时后自动可被重新领取 */
    private Long leaseOwner;

    private LocalDateTime leaseExpiresAt;

    private String resultNote;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
