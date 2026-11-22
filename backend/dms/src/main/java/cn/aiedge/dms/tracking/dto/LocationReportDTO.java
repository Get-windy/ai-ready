package cn.aiedge.dms.tracking.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 位置上报入参（JSON body；与旧 query/表单参数二选一，body 优先）
 *
 * <p>司机端 `driver-delivery` 用 `POST /api/dms/tracking/report` + JSON body 上报，
 * 与旧的 `@RequestParam` 契约不兼容（Content-Type 不匹配 → 400）。本 DTO 作为 body 承载，
 * 控制器同时保留 query 参数兜底，PC 端既有调用不受影响。</p>
 *
 * <p>`timestamp` 是上报端自带的采集时间：位置落库时间以服务端为准（防改时钟），
 * 故只接受并忽略该字段，不参与计算。</p>
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "位置上报入参（JSON body）")
public class LocationReportDTO {

    @Schema(description = "配送员ID（必填）")
    private Long riderId;

    @Schema(description = "任务ID")
    private Long taskId;

    @Schema(description = "纬度（必填）")
    private BigDecimal lat;

    @Schema(description = "经度（必填）")
    private BigDecimal lng;

    @Schema(description = "速度(km/h)")
    private BigDecimal speed;

    @Schema(description = "方向角度 0-360，正北为0顺时针")
    private BigDecimal direction;

    @Schema(description = "定位精度(米)")
    private BigDecimal accuracy;

    @Schema(description = "地址（上报端逆编码结果）")
    private String address;

    @Schema(description = "来源：1-APP 2-后台补录 3-渠道回传")
    private Integer source;

    @Schema(description = "上报端采集时间（兼容字段；落库时间以服务端为准）")
    private String timestamp;
}
