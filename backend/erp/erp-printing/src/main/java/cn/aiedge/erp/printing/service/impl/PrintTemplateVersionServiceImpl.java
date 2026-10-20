package cn.aiedge.erp.printing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplateVersion;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateVersionMapper;
import cn.aiedge.erp.printing.service.PrintTemplateVersionService;
import cn.aiedge.erp.printing.support.PrintTenantSupport;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 模板版本快照实现。
 *
 * <p>快照只复制「内容型」字段（模板 JSON、纸型、边距），不复制 scene/template_mode ——
 * 这两列是模板的业务分类，回滚内容时不应把分类一起改回去。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PrintTemplateVersionServiceImpl implements PrintTemplateVersionService {

    private final SysPrintTemplateVersionMapper versionMapper;
    private final SysPrintTemplateMapper templateMapper;

    @Override
    public List<SysPrintTemplateVersion> list(Long tenantId, Long templateId) {
        LambdaQueryWrapper<SysPrintTemplateVersion> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplateVersion::getTenantId, tenantId)
                .eq(SysPrintTemplateVersion::getTemplateId, templateId)
                .orderByDesc(SysPrintTemplateVersion::getVersionNo);
        return versionMapper.selectList(wrapper);
    }

    @Override
    public SysPrintTemplateVersion get(Long tenantId, Long templateId, Integer versionNo) {
        if (versionNo == null) {
            return null;
        }
        LambdaQueryWrapper<SysPrintTemplateVersion> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplateVersion::getTenantId, tenantId)
                .eq(SysPrintTemplateVersion::getTemplateId, templateId)
                .eq(SysPrintTemplateVersion::getVersionNo, versionNo);
        return versionMapper.selectOne(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SysPrintTemplateVersion snapshot(SysPrintTemplate template) {
        if (template == null || template.getTemplateId() == null) {
            throw BusinessException.badRequest("模板不存在，无法创建快照");
        }
        return doSnapshot(template, PrintTenantSupport.currentUserId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SysPrintTemplateVersion snapshot(Long tenantId, Long templateId, Long userId) {
        SysPrintTemplate template = requireTemplate(tenantId, templateId);
        return doSnapshot(template, userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SysPrintTemplate rollback(Long tenantId, Long templateId, Integer versionNo, Long userId) {
        SysPrintTemplate template = requireTemplate(tenantId, templateId);
        SysPrintTemplateVersion version = get(tenantId, templateId, versionNo);
        if (version == null) {
            throw BusinessException.badRequest("模板版本不存在: " + versionNo);
        }

        int nextVersion = (template.getVersion() == null ? 1 : template.getVersion()) + 1;
        LambdaUpdateWrapper<SysPrintTemplate> update = new LambdaUpdateWrapper<>();
        update.eq(SysPrintTemplate::getTemplateId, templateId)
                .eq(SysPrintTemplate::getTenantId, tenantId)
                // template_json 是 jsonb：显式 CAST，避免 JDBC 按 varchar 发送导致类型不匹配
                .setSql("template_json = CAST({0} AS jsonb)", version.getTemplateJson())
                .set(SysPrintTemplate::getPaperSize, version.getPaperSize())
                .set(SysPrintTemplate::getPaperWidth, version.getPaperWidth())
                .set(SysPrintTemplate::getPaperHeight, version.getPaperHeight())
                .set(SysPrintTemplate::getMarginTop, version.getMarginTop())
                .set(SysPrintTemplate::getMarginBottom, version.getMarginBottom())
                .set(SysPrintTemplate::getMarginLeft, version.getMarginLeft())
                .set(SysPrintTemplate::getMarginRight, version.getMarginRight())
                // 回滚等同修改内容：已发布模板必须先下线，避免线上打印内容被静默替换
                .set(SysPrintTemplate::getStatus, "DRAFT")
                .set(SysPrintTemplate::getVersion, nextVersion)
                .set(SysPrintTemplate::getUpdatedBy, userId)
                .set(SysPrintTemplate::getUpdatedAt, LocalDateTime.now());
        templateMapper.update(null, update);

        SysPrintTemplate restored = requireTemplate(tenantId, templateId);
        // 回滚本身也留一条快照，历史链保持只增不改
        doSnapshot(restored, userId);
        return restored;
    }

    private SysPrintTemplate requireTemplate(Long tenantId, Long templateId) {
        SysPrintTemplate template = templateMapper.selectById(templateId);
        if (template == null || !tenantId.equals(template.getTenantId())) {
            throw BusinessException.badRequest("模板不存在: " + templateId);
        }
        return template;
    }

    private SysPrintTemplateVersion doSnapshot(SysPrintTemplate template, Long userId) {
        SysPrintTemplateVersion snapshot = new SysPrintTemplateVersion();
        snapshot.setTemplateId(template.getTemplateId());
        snapshot.setTenantId(template.getTenantId());
        snapshot.setVersionNo(nextVersionNo(template.getTenantId(), template.getTemplateId()));
        snapshot.setTemplateJson(template.getTemplateJson() == null ? "{}" : template.getTemplateJson());
        snapshot.setPaperSize(template.getPaperSize());
        snapshot.setPaperWidth(template.getPaperWidth());
        snapshot.setPaperHeight(template.getPaperHeight());
        snapshot.setMarginTop(template.getMarginTop());
        snapshot.setMarginBottom(template.getMarginBottom());
        snapshot.setMarginLeft(template.getMarginLeft());
        snapshot.setMarginRight(template.getMarginRight());
        snapshot.setStatus(template.getStatus());
        snapshot.setCreatedBy(userId);
        snapshot.setCreatedAt(LocalDateTime.now());
        try {
            versionMapper.insert(snapshot);
        } catch (DuplicateKeyException e) {
            // 并发发布/修改时两条快照可能取到同一个序号：重新取号再插一次
            log.warn("模板快照序号冲突，重试, templateId={}", template.getTemplateId());
            snapshot.setVersionId(null);
            snapshot.setVersionNo(nextVersionNo(template.getTenantId(), template.getTemplateId()));
            versionMapper.insert(snapshot);
        }
        return snapshot;
    }

    private int nextVersionNo(Long tenantId, Long templateId) {
        LambdaQueryWrapper<SysPrintTemplateVersion> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTemplateVersion::getTenantId, tenantId)
                .eq(SysPrintTemplateVersion::getTemplateId, templateId)
                .orderByDesc(SysPrintTemplateVersion::getVersionNo)
                .last("LIMIT 1");
        SysPrintTemplateVersion last = versionMapper.selectOne(wrapper);
        return last == null || last.getVersionNo() == null ? 1 : last.getVersionNo() + 1;
    }
}
