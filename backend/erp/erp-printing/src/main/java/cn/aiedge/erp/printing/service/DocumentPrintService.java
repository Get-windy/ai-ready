package cn.aiedge.erp.printing.service;

import cn.aiedge.erp.printing.dto.v2.DocumentPrintResult;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 单据打印（业务级）。
 *
 * 页面只需要给「我是哪个页面 + 单据主键」，取数、挑模板、渲染全在这里完成；
 * 页面不必再懂 templateJson、也不必自己维护模板优先级。
 */
public interface DocumentPrintService {

    /** 后端已注册数据装配器的页面编码（其余页面只能走「页面自己给数据」的兼容模式） */
    Set<String> supportedPageCodes();

    boolean supports(String pageCode);

    /** 某页面已发布的模板，默认模板排在最前（仅单据整页场景 DOC） */
    default List<SysPrintTemplate> listPublished(String pageCode) {
        return listPublished(pageCode, "DOC");
    }

    /**
     * 某页面 + 场景已发布的模板，默认模板排在最前。
     *
     * <p>场景隔离是必须的：同一 pageCode 下可能同时存在整页单据模板与标签模板，
     * 单据打印只应看到 DOC，标签打印只应看到对应标签场景。</p>
     */
    List<SysPrintTemplate> listPublished(String pageCode, String scene);

    /**
     * 该页面可引用的模板字段清单（设计器做字段选择用），避免用户凭记忆手敲字段名。
     *
     * <p>返回 {@code { pageCode, supported, sampled, fields, itemFields }}，
     * 每项形如 {@code { field, type }}；**不含任何真实数据值**（采样单据可能来自任意租户）。</p>
     */
    Map<String, Object> pageFields(String pageCode);

    /**
     * 按单据渲染打印 HTML。
     *
     * <p>模板选择：指定 {@code templateId} 时直接使用；否则先用装配后的单据数据评估
     * 各已发布模板的 {@code routing}，条件命中优先于无条件模板。模板还可以声明
     * {@code copies}（多联）与 {@code summarize}（明细汇总），详见渲染实现。</p>
     *
     * @param templateId 指定模板；传 null 时走条件路由 / 默认模板
     */
    DocumentPrintResult render(String pageCode, Long documentId, Long templateId);

    /**
     * 设计器预览：用**当前单据的真实数据** + 设计器里的模板正文渲染 HTML。
     *
     * <p>与 {@link #render} 的区别：不挑模板、不记打印次数/审计 —— 设计器需要看到
     * 「改完但还没保存」的效果，且预览不应消耗打印配额。</p>
     */
    String previewHtml(String pageCode, Long documentId, String templateJson);
}
