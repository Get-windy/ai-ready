package cn.aiedge.erp.b2b.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 买家消息（C 端下发对象）。
 *
 * <p>只下发买家需要看的字段，不含 {@code tenant_id / buyer_id / deleted}。
 * {@code id} 由全局 Jackson 配置序列化为字符串（雪花 ID 超出 JS 安全整数范围）。</p>
 */
@Data
public class MallMessageVO {

    private Long id;

    /** ORDER 订单状态 / SYSTEM 系统通知 */
    private String type;

    private String title;

    private String content;

    private Long businessId;

    private String businessNo;

    /** true 已读 / false 未读（表列是 read_flag 0/1） */
    private Boolean read;

    private LocalDateTime createdAt;
}
