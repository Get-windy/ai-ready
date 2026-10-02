package cn.aiedge.erp.stock.dto;

import lombok.Data;

/**
 * 调整单过账结果。
 *
 * <p>口径（T2 验收用例 c）：{@code applied} 必须等于
 * 「{@code applied=true} 的明细数」 —— 计数与落库必须一致，不允许"报了 N 条实际 0 条"。</p>
 *
 * @since 2026-10-02（第三批 T2 / 拍板 D2）
 */
@Data
public class StockAdjustmentPostResult {

    private Long adjustmentId;

    private String adjustNo;

    /** 明细总数 */
    private int total;

    /** 本次成功过账数 */
    private int applied;

    /** 已过账过、本次跳过数（重复提交时为 total） */
    private int skipped;

    /** 失败数（单条隔离） */
    private int failed;
}
