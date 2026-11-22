package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@TableName("service_case_message")
public class ServiceCaseMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long caseId;
    private Long senderTenantId;
    private Long senderUserId;
    private String senderName;
    private String msgType;
    private String content;
    private String attachmentUrl;
    private LocalDateTime createTime;
    @TableLogic
    private Integer deleted;
}
