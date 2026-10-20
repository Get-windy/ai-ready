package cn.aiedge.erp.printing.service;

/**
 * 打印 HTML → PDF。
 */
public interface PrintPdfService {

    /**
     * 把渲染好的打印 HTML 转成 PDF。
     *
     * @param html FormatEngine 输出的整页 HTML
     * @return PDF 字节；失败时抛可读的 BusinessException（不让前端只看到 500 堆栈）
     */
    byte[] toPdf(String html);
}
