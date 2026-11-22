package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 串货告警（{@code diversion_alert}）：只留证，不自动处罚。 */
@Data
@TableName("diversion_alert")
public class DiversionAlert {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sellerTenantId;
    private Long reporterTenantId;
    /** 上报对象（上游/厂家），由它核查判定 */
    private Long targetTenantId;
    private String reporterNote;
    /** CONFIRMED / NOT_DIVERSION / INCONCLUSIVE：由上游填写，平台不判定 */
    private String determination;
    private String determinationNote;
    private Long determinedBy;
    private LocalDateTime determinedAt;
    private Long productId;
    private String orderNo;
    private String shipToRegion;
    private String expectedTerritory;
    private String authorizedTerritory;
    private String evidence;
    private String status;
    private Long handledBy;
    private LocalDateTime handledAt;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createTime;
}
