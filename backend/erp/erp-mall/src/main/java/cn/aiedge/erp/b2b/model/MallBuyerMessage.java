package cn.aiedge.erp.b2b.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 商城买家消息（{@code mall_buyer_message}，迁移 {@code V11.691.0}）。
 *
 * <p>归属维度是「租户 + 买家」：{@code buyer_id} 就是当前登录会话的 {@code shop_user.id}
 * （见 {@code MallUserServiceImpl#getUserInfo} 同一取法）。买家切到另一家店时
 * {@code tenant_id} 不同，互相看不到对方的订单消息。</p>
 *
 * <p>表列名是 {@code created_at}（不是 {@code create_time}），与 {@code mall_address} 不同，
 * 因此不使用自动填充，由写入方显式赋值或由数据库默认值兜底。</p>
 */
@Data
@TableName("mall_buyer_message")
public class MallBuyerMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    /** 买家 = shop_user.id，只能取自已登录会话 */
    private Long buyerId;

    /** ORDER（订单状态）/ SYSTEM（系统通知） */
    private String type;

    private String title;

    private String content;

    /** 关联业务 ID（订单消息即订单 ID） */
    private Long businessId;

    /** 关联业务单号（订单消息即订单号） */
    private String businessNo;

    /** 0 未读 / 1 已读 */
    private Integer readFlag;

    private LocalDateTime createdAt;

    @TableLogic
    private Integer deleted;
}
