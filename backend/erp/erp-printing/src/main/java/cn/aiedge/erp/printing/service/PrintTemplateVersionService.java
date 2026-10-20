package cn.aiedge.erp.printing.service;

import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplateVersion;

import java.util.List;

/**
 * 打印模板版本快照与回滚。
 */
public interface PrintTemplateVersionService {

    /** 某模板的全部快照，按版本号倒序 */
    List<SysPrintTemplateVersion> list(Long tenantId, Long templateId);

    /** 按版本号取快照；不存在返回 null */
    SysPrintTemplateVersion get(Long tenantId, Long templateId, Integer versionNo);

    /**
     * 为模板当前状态创建快照（发布 / 修改 / 手动快照共用）。
     *
     * <p>快照序号自动取该模板当前最大值 + 1，因此重复发布也不会撞唯一约束。</p>
     */
    SysPrintTemplateVersion snapshot(SysPrintTemplate template);

    /** 按 id 取模板后创建快照（手动快照端点用） */
    SysPrintTemplateVersion snapshot(Long tenantId, Long templateId, Long userId);

    /**
     * 回滚到指定快照。
     *
     * <p>回滚会把模板状态置为 DRAFT：已发布模板不允许静默变更内容，
     * 需要重新发布后才会参与打印。</p>
     */
    SysPrintTemplate rollback(Long tenantId, Long templateId, Integer versionNo, Long userId);
}
