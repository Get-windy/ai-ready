package cn.aiedge.erp.printing.dto.v2;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Map;

@Data
public class ChainTaskExecuteRequest {

    @NotNull(message = "chainId 不能为空")
    private Long chainId;

    /**
     * 单据打印数据。
     *
     * <p>可以不给：给了 {@link #pageCode} + {@link #documentId} 时，服务端会走
     * {@code PrintDataProvider} 自己装配（与「单据打印」同一条取数路径）。
     * 两者都没有时按空数据建任务（与改造前一致）。</p>
     */
    private Map<String, Object> dataJson;

    private String pageCode;

    private String documentType;

    private Long documentId;

    private String documentNo;

    /**
     * 起始步骤（从 1 开始），默认 1
     */
    private Integer startStep;

    /**
     * 结束步骤，默认直到最后一步
     */
    private Integer endStep;

    private Integer priority;

    /**
     * 打印份数（1~99），默认 1。
     * 客户端按此份数静默打印；服务端只负责下发，不重复渲染文档。
     */
    private Integer copies;

    /**
     * 批量打印批次号。同一批次的多个请求/任务在客户端连续打印，中间不插入其他任务。
     * 为空表示普通单张任务。
     */
    private String batchNo;

    /** 批次内序号（从 1 开始） */
    private Integer batchIndex;

    /** 批次内任务总数 */
    private Integer batchCount;
}
