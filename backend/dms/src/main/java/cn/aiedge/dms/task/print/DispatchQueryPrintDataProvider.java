package cn.aiedge.dms.task.print;

import cn.aiedge.erp.printing.spi.PrintDataProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 配送查询（dispatch → 配送查询）打印数据装配器（pageCode = dispatch-query）。
 *
 * <p><b>它打的就是配送任务单本身</b>：该页行来自 {@code taskApi}，
 * 打印时用的是 `record.id`（任务主键），所以**不重复实现装配逻辑**，
 * 直接委托 {@link DmsTaskPrintDataProvider}。</p>
 */
@Component
@RequiredArgsConstructor
public class DispatchQueryPrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="dispatch-query">} 一致 */
    public static final String PAGE_CODE = "dispatch-query";

    private final DmsTaskPrintDataProvider dmsTaskProvider;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        // 装配与归属/草稿校验都复用配送任务装配器；pageCode 传本页编码，
        // 这样 403 提示里显示的是「dispatch-query」而不是「dispatch-task」。
        return dmsTaskProvider.load(PAGE_CODE, documentId);
    }

    /**
     * 给模板设计器采样字段结构：本页打的就是配送任务单，{@link #load(Long)} 已委托给
     * {@link DmsTaskPrintDataProvider}，采样同样委托，保证设计器字段与真实打印完全一致。
     *
     * <p>任务表为空时上游返回 null，上层显示「暂无字段清单」，这属于正常分支。</p>
     */
    @Override
    public Map<String, Object> sample() {
        return dmsTaskProvider.sample();
    }

    @Override
    public String documentNo(Long documentId) {
        return dmsTaskProvider.documentNo(documentId);
    }

    /**
     * 链路打印（页面自带 dataJson、不走 {@link #load(Long)}）时的归属查询。
     *
     * <p>本页没有自己的 Mapper：打的就是配送任务单，归属直接复用任务装配器的单头查询，
     * 保证两个 pageCode 的判定口径一致。</p>
     */
    @Override
    public Long ownerId(Long documentId) {
        return dmsTaskProvider.ownerId(documentId);
    }
}
