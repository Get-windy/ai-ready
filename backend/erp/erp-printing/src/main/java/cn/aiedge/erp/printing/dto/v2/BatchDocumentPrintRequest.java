package cn.aiedge.erp.printing.dto.v2;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 批量单据打印请求：列表页勾选多张单据后一次取回渲染结果。
 *
 * <p>服务端逐张走与单张打印完全相同的装配/渲染链路（同一模板、同一打印设置），
 * 只是把 N 次 HTTP 往返收敛成一次；顺序与 {@link #documentIds} 一致。</p>
 */
@Data
public class BatchDocumentPrintRequest {

    @NotEmpty(message = "请选择要打印的单据")
    private List<Long> documentIds;

    /** 指定模板；为空时按各页面的默认模板 */
    private Long templateId;
}
