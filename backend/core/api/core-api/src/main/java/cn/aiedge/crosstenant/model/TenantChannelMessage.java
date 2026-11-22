package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@TableName("tenant_channel_message")
public class TenantChannelMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long channelId;
    private Long senderTenantId;
    private Long senderUserId;
    private String senderName;
    private String msgType;
    private Long refProductId;
    private String refOrderNo;
    private String refBatchNo;
    private String content;
    private String attachmentUrl;
    @TableLogic
    private Integer deleted;

    private LocalDateTime createTime;
}
