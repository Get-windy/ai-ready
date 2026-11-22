package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@TableName("service_case_participant")
public class ServiceCaseParticipant implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long caseId;
    private Long tenantId;
    private String role;
    private Long invitedByTenant;
    private LocalDateTime joinedAt;
    @TableLogic
    private Integer deleted;
}
