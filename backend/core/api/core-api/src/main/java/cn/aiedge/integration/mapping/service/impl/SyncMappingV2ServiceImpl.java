package cn.aiedge.integration.mapping.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.integration.mapping.dto.MappingDtos;
import cn.aiedge.integration.mapping.entity.SyncMappingAudit;
import cn.aiedge.integration.mapping.entity.SyncMappingProfile;
import cn.aiedge.integration.mapping.entity.SyncMappingRevision;
import cn.aiedge.integration.mapping.entity.SyncMappingRow;
import cn.aiedge.integration.mapping.entity.SyncSourceSchemaField;
import cn.aiedge.integration.mapping.entity.SyncValueMapping;
import cn.aiedge.integration.mapping.mapper.SyncMappingAuditMapper;
import cn.aiedge.integration.mapping.mapper.SyncMappingImpactMapper;
import cn.aiedge.integration.mapping.mapper.SyncMappingProfileMapper;
import cn.aiedge.integration.mapping.mapper.SyncMappingRevisionMapper;
import cn.aiedge.integration.mapping.mapper.SyncMappingRowMapper;
import cn.aiedge.integration.mapping.mapper.SyncSourceSchemaFieldMapper;
import cn.aiedge.integration.mapping.mapper.SyncValueMappingMapper;
import cn.aiedge.integration.mapping.service.MappingPreviewer;
import cn.aiedge.integration.mapping.service.MappingRules;
import cn.aiedge.integration.mapping.service.SyncMappingTemplates;
import cn.aiedge.integration.mapping.service.SyncMappingV2Service;
import cn.aiedge.integration.mapping.service.TransformEngine;
import cn.aiedge.integration.ipaas.service.IpaasPaging;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 映射 v2 服务实现。
 *
 * <p><b>归属口径（最关键的一段）</b>：v2 的四张表都在
 * {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES} 里 —— {@code tenant_id} 是**数据归属列**
 * （0 = 平台通用），不是会话过滤条件，插件不会自动注入任何条件。因此：</p>
 * <ul>
 *   <li>读：本租户自有 + 平台通用（{@code tenant_id = 本租户} 或 {@code tenant_id = 0}），
 *       写法收敛到 {@link #visibleProfileFilter} / {@link #visibleValueMapFilter} 两处；</li>
 *   <li>写：只允许本租户自有行；平台通用方案只有平台超管（{@code SUPER_ADMIN}/{@code admin}/
 *       {@code super_admin}）可改，其它账号 403 并提示「复制为新方案」——</li>
 * </ul>
 * <p>理由（用户 2026-09-29 口径）：一个租户改坏平台通用映射，会让<b>所有租户</b>的导入一起出错。</p>
 *
 * <p><b>草稿/发布语义</b>：每个方案同时最多一套 DRAFT 与一套 PUBLISHED（按 profile 维度，不按单据类型）。
 * 批量保存只动「该单据类型的草稿行」，发布时整方案草稿一起转正，并对整方案写快照 ——
 * 因为版本号（{@code current_version}）是方案级的，只发布一半会让快照与其它单据类型的现状不一致。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class SyncMappingV2ServiceImpl implements SyncMappingV2Service {

    /** 平台通用方案的数据归属租户 */
    private static final long PLATFORM_TENANT_ID = 0L;
    /** 平台通用方案编码 */
    private static final String DEFAULT_PROFILE_CODE = "default";

    private static final String STATUS_DRAFT = "DRAFT";
    private static final String STATUS_PUBLISHED = "PUBLISHED";
    private static final String PROFILE_STATUS_PUBLISHED = "PUBLISHED";

    private final SyncMappingProfileMapper profileMapper;
    private final SyncMappingRowMapper rowMapper;
    private final SyncMappingRevisionMapper revisionMapper;
    private final SyncValueMappingMapper valueMapMapper;
    private final SyncSourceSchemaFieldMapper schemaFieldMapper;
    /** 发布/回滚审计（只增不改） */
    private final SyncMappingAuditMapper auditMapper;
    /**
     * 映射发布影响估算（只读 {@code sync_records}）。
     *
     * <p>独立成一个 Mapper：{@code sync_records} 是同步引擎的表，不该为了一个只读
     * 统计给它建实体，也不该塞进映射行 Mapper 里。</p>
     */
    private final SyncMappingImpactMapper impactMapper;
    /**
     * 仅用于把操作人 id 换成显示名写进审计（audit.actor_name）。
     *
     * <p>没有为此单独加一个 Service 依赖：只读一条 sys_user 记录，
     * 引入跨模块 Service 会把这个映射服务跟用户域再绑一层。</p>
     */
    private final SysUserMapper userMapper;

    @Value("${sync-engine.api-url:http://127.0.0.1:9800}")
    private String engineApiUrl;

    private final TransformEngine engine = new TransformEngine();

    // ══════════════════════════════════════════════════════════════════════
    // 方案
    // ══════════════════════════════════════════════════════════════════════

    @Override
    @Transactional(readOnly = true)
    public List<MappingDtos.ProfileVO> listProfiles(String sourceType) {
        Long tenantId = currentTenantId();
        LambdaQueryWrapper<SyncMappingProfile> wrapper = Wrappers.lambdaQuery();
        if (sourceType != null && !sourceType.isBlank()) {
            wrapper.eq(SyncMappingProfile::getSourceType, sourceType);
        }
        visibleProfileFilter(wrapper, tenantId);
        wrapper.orderByAsc(SyncMappingProfile::getTenantId)
                .orderByAsc(SyncMappingProfile::getProfileCode);
        return profileMapper.selectList(wrapper).stream().map(this::toProfileVO).collect(Collectors.toList());
    }

    @Override
    public MappingDtos.ProfileVO createProfile(MappingDtos.ProfileCreateRequest request) {
        if (request == null) {
            throw BusinessException.badRequest("方案信息不能为空");
        }
        String sourceType = trimToNull(request.getSourceType());
        String code = trimToNull(request.getProfileCode());
        String name = trimToNull(request.getProfileName());
        if (sourceType == null) {
            throw BusinessException.badRequest("外部系统类型（sourceType）不能为空");
        }
        if (code == null) {
            throw BusinessException.badRequest("方案编码（profileCode）不能为空");
        }
        if (name == null) {
            throw BusinessException.badRequest("方案名称（profileName）不能为空");
        }
        if (DEFAULT_PROFILE_CODE.equalsIgnoreCase(code)) {
            // default 是平台通用那套的保留编码：租户建同名方案会让「引擎取哪一套」变得不可预期
            throw BusinessException.badRequest("方案编码 default 为平台通用方案保留，请换一个编码");
        }
        Long tenantId = currentTenantId();
        Long existing = profileMapper.selectCount(Wrappers.<SyncMappingProfile>lambdaQuery()
                .eq(SyncMappingProfile::getTenantId, tenantId)
                .eq(SyncMappingProfile::getSourceType, sourceType)
                .eq(SyncMappingProfile::getProfileCode, code));
        if (existing != null && existing > 0) {
            throw BusinessException.badRequest("方案编码「" + code + "」已存在");
        }

        LocalDateTime now = LocalDateTime.now();
        SyncMappingProfile profile = new SyncMappingProfile()
                .setTenantId(tenantId)
                .setSourceType(sourceType)
                .setProfileCode(code)
                .setProfileName(name)
                .setDescription(trimToNull(request.getDescription()))
                .setCurrentVersion(0)
                .setStatus(STATUS_DRAFT)
                .setIsDefault(false)
                .setVersion(0);
        profile.setCreateTime(now);
        profile.setUpdateTime(now);
        profileMapper.insert(profile);

        // 从源方案复制**已发布行**作为新方案的草稿（用户口径：复制平台通用方案来定制）
        if (request.getFromProfileId() != null) {
            SyncMappingProfile source = requireVisibleProfile(request.getFromProfileId(), tenantId);
            List<SyncMappingRow> published = rowMapper.selectByProfileAndStatus(source.getId(), STATUS_PUBLISHED);
            if (!published.isEmpty()) {
                List<SyncMappingRow> copies = published.stream()
                        .map(row -> copyOf(row, profile, STATUS_DRAFT, 0))
                        .collect(Collectors.toList());
                insertRows(copies);
            }
            log.info("复制映射方案: from={} to={} rows={}", source.getId(), profile.getId(), published.size());
        }
        return toProfileVO(profile);
    }

    @Override
    public MappingDtos.ProfileVO ensureDraft(Long profileId) {
        Long tenantId = currentTenantId();
        SyncMappingProfile profile = requireWritableProfile(profileId, tenantId);
        ensureDraftRows(profile);
        return toProfileVO(profile);
    }

    @Override
    public MappingDtos.ProfileVO publish(Long profileId, String remark) {
        Long tenantId = currentTenantId();
        SyncMappingProfile profile = requireWritableProfile(profileId, tenantId);
        ensureDraftRows(profile);
        return toProfileVO(doPublish(profile, remark));
    }

    @Override
    public MappingDtos.ProfileVO rollback(Long profileId, Integer version) {
        if (version == null || version <= 0) {
            throw BusinessException.badRequest("回滚版本号必须为正整数");
        }
        Long tenantId = currentTenantId();
        SyncMappingProfile profile = requireWritableProfile(profileId, tenantId);

        List<Map<String, Object>> snapshot = loadSnapshot(profile.getId(), version);
        if (snapshot == null || snapshot.isEmpty()) {
            throw BusinessException.notFound("方案版本 v" + version + " 的快照为空，无法回滚");
        }

        // ① 清掉现有草稿（回滚是「以历史版本为准」，不与当前草稿合并）
        rowMapper.deleteByProfileAndStatus(profile.getId(), STATUS_DRAFT);
        // ② 快照反序列化为草稿行
        List<SyncMappingRow> restored = new ArrayList<>();
        for (Map<String, Object> node : snapshot) {
            SyncMappingRow row = fromSnapshotNode(node, profile);
            if (row != null) {
                restored.add(row);
            }
        }
        if (restored.isEmpty()) {
            throw BusinessException.badRequest("版本 v" + version + " 的快照里没有可用映射行，无法回滚");
        }
        insertRows(restored);
        // ③ 走正常发布流程（生成**新版本**，不覆盖历史版本号）
        String note = "回滚至 v" + version + "（生成新版本）";
        return toProfileVO(doPublish(profile, note));
    }

    @Override
    @Transactional(readOnly = true)
    public List<MappingDtos.RevisionVO> listRevisions(Long profileId) {
        SyncMappingProfile profile = requireVisibleProfile(profileId, currentTenantId());
        List<SyncMappingRevision> revisions = revisionMapper.selectList(
                Wrappers.<SyncMappingRevision>lambdaQuery()
                        .eq(SyncMappingRevision::getProfileId, profile.getId())
                        .orderByDesc(SyncMappingRevision::getVersion));
        return revisions.stream().map(r -> {
            MappingDtos.RevisionVO vo = new MappingDtos.RevisionVO();
            vo.setId(r.getId());
            vo.setVersion(r.getVersion());
            vo.setRemark(r.getRemark());
            vo.setPublishedAt(r.getPublishedAt());
            vo.setPublishedBy(r.getPublishedBy());
            return vo;
        }).collect(Collectors.toList());
    }

    /**
     * 方案发布/回滚审计（分页，新→旧）。
     *
     * <p><b>只读</b>：本方法不参与发布流程，也不改任何写路径 —— 发布时写审计行的逻辑
     * 原样留在 {@link #doPublish} 里。</p>
     *
     * <p>可见性：先 {@code requireVisibleProfile}（本租户自有 + 平台通用可读，别人的 404），
     * 再按 {@code profile_id} 查 —— 审计表本身**没有**会话租户过滤列（{@code tenant_id} 是
     * 数据归属列，0 = 平台通用），所以归属校验只能靠这一步，不能省。</p>
     */
    @Override
    @Transactional(readOnly = true)
    public Map<String, Object> listAudits(Long profileId, Integer pageNum, Integer pageSize) {
        SyncMappingProfile profile = requireVisibleProfile(profileId, currentTenantId());
        long total = auditMapper.countByProfile(profile.getId());
        List<SyncMappingAudit> rows = auditMapper.selectByProfilePage(profile.getId(),
                IpaasPaging.offset(pageNum, pageSize),
                IpaasPaging.normalizePageSize(pageSize));
        List<Map<String, Object>> records = rows.stream().map(this::toAuditRow).collect(Collectors.toList());
        return IpaasPaging.page(records, total, pageNum, pageSize);
    }

    /**
     * 审计行 → 前端可直接渲染的 map。
     *
     * <p>⚠️ {@code id} / {@code profileId} / {@code tenantId} / {@code actorId} 一律转**字符串**：
     * 它们是 61 位雪花号，走 JSON number 到前端会被 double 截断（同
     * {@code SyncDataSourceConfig#tenantId} 那处的坑），前端按 id 比对会永远不相等。</p>
     */
    private Map<String, Object> toAuditRow(SyncMappingAudit a) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", a.getId() == null ? null : String.valueOf(a.getId()));
        row.put("profileId", a.getProfileId() == null ? null : String.valueOf(a.getProfileId()));
        row.put("tenantId", a.getTenantId() == null ? null : String.valueOf(a.getTenantId()));
        row.put("version", a.getVersion());
        row.put("action", a.getAction());
        row.put("actorId", a.getActorId() == null ? null : String.valueOf(a.getActorId()));
        row.put("actorName", a.getActorName());
        row.put("rowCount", a.getRowCount());
        row.put("billTypes", a.getBillTypes());
        row.put("remark", a.getRemark());
        row.put("diff", a.getDiffJsonb());
        row.put("createTime", a.getCreateTime());
        return row;
    }

    // ══════════════════════════════════════════════════════════════════════
    // 映射行
    // ══════════════════════════════════════════════════════════════════════

    @Override
    @Transactional(readOnly = true)
    public List<MappingDtos.MappingRowVO> listMappings(Long profileId, String billType, String mappingStatus) {
        SyncMappingProfile profile = requireVisibleProfile(profileId, currentTenantId());
        String status = normalizeMappingStatus(mappingStatus);
        List<SyncMappingRow> rows = rowMapper.selectByProfileBillTypeAndStatus(
                profile.getId(), trimToNull(billType), status);
        return rows.stream().map(this::toRowVO).collect(Collectors.toList());
    }

    @Override
    public List<MappingDtos.MappingRowVO> batchSave(Long profileId, MappingDtos.MappingBatchRequest request) {
        if (request == null) {
            throw BusinessException.badRequest("批量保存内容不能为空");
        }
        String billType = trimToNull(request.getBillType());
        if (billType == null) {
            throw BusinessException.badRequest("单据类型（billType）不能为空");
        }
        SyncMappingProfile profile = requireWritableProfile(profileId, currentTenantId());
        List<SyncMappingRow> rows = toEntities(profile, billType, request.getRows(), STATUS_DRAFT);
        replaceDraft(profile, billType, rows);
        return rowsOf(profile, billType, STATUS_DRAFT);
    }

    @Override
    public List<MappingDtos.MappingRowVO> initTemplate(Long profileId, String billType) {
        String type = trimToNull(billType);
        if (type == null) {
            throw BusinessException.badRequest("单据类型（billType）不能为空");
        }
        SyncMappingProfile profile = requireWritableProfile(profileId, currentTenantId());
        List<SyncMappingRow> template = SyncMappingTemplates.forBillType(type);
        if (template.isEmpty()) {
            throw BusinessException.badRequest("单据类型 " + type + " 没有预置模板");
        }
        List<SyncMappingRow> rows = new ArrayList<>();
        int sortOrder = 0;
        for (SyncMappingRow t : template) {
            SyncMappingRow row = copyOf(t, profile, STATUS_DRAFT, 0);
            row.setBillType(type);
            row.setSortOrder(sortOrder++);
            rows.add(row);
        }
        replaceDraft(profile, type, rows);
        log.info("按模板初始化映射草稿: profile={} billType={} rows={}", profile.getId(), type, rows.size());
        return rowsOf(profile, type, STATUS_DRAFT);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MappingDtos.MappingIssue> validate(Long profileId, String billType) {
        SyncMappingProfile profile = requireVisibleProfile(profileId, currentTenantId());
        String type = trimToNull(billType);

        List<SyncMappingRow> rows = resolveRowsForValidation(profile, type);
        List<MappingDtos.MappingRowVO> rowVOs = rows.stream().map(this::toRowVO).collect(Collectors.toList());
        Set<String> codes = resolveValueMaps(profile.getSourceType()).keySet();
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(rowVOs, codes);

        // 发布门槛是「整方案」：其它单据类型的草稿行若坏了，发布同样会被拒，这里一并报出来，
        // 避免用户点发布时才第一次知道。
        if (type != null) {
            List<SyncMappingRow> others = rowMapper.selectByProfileAndStatus(profile.getId(), STATUS_DRAFT)
                    .stream().filter(r -> !type.equals(r.getBillType())).collect(Collectors.toList());
            if (!others.isEmpty()) {
                Set<String> otherBillTypes = new LinkedHashSet<>();
                for (SyncMappingRow other : others) {
                    if (other.getBillType() != null) {
                        otherBillTypes.add(other.getBillType());
                    }
                }
                for (String other : otherBillTypes) {
                    List<SyncMappingRow> otherRows = others.stream()
                            .filter(r -> other.equals(r.getBillType())).collect(Collectors.toList());
                    List<MappingDtos.MappingIssue> otherIssues = MappingRules.validate(
                            otherRows.stream().map(this::toRowVO).collect(Collectors.toList()), codes);
                    if (MappingRules.hasError(otherIssues)) {
                        issues.add(MappingDtos.MappingIssue.warn(-1, null,
                                "单据类型 " + other + " 的草稿也存在 "
                                        + otherIssues.stream().filter(i -> "ERROR".equals(i.getLevel())).count()
                                        + " 个错误，发布会被一并拦下"));
                    }
                }
            }
        }
        return issues;
    }

    @Override
    @Transactional(readOnly = true)
    public MappingDtos.PreviewResult preview(Long profileId, MappingDtos.PreviewRequest request) {
        SyncMappingProfile profile = requireVisibleProfile(profileId, currentTenantId());
        if (request == null) {
            throw BusinessException.badRequest("预览请求不能为空");
        }
        String billType = trimToNull(request.getBillType());
        Map<String, Object> sample = request.getSample() == null ? Map.of() : request.getSample();
        // 预览看的是「发布后会怎样」：有草稿用草稿，没草稿回退已发布行
        List<SyncMappingRow> rows = resolveRowsForValidation(profile, billType);

        List<MappingPreviewer.MappingRule> headerRules = new ArrayList<>();
        List<MappingPreviewer.MappingRule> detailRules = new ArrayList<>();
        for (SyncMappingRow row : rows) {
            MappingPreviewer.MappingRule rule = MappingPreviewer.MappingRule.of(
                    row.getSourceField(), row.getTargetField(), row.getTransformType(),
                    row.getTransformConfig(), row.getTransformRule(), row.getDefaultValue(), row.getRequired());
            if ("DETAIL".equalsIgnoreCase(row.getScope())) {
                detailRules.add(rule);
            } else {
                headerRules.add(rule);
            }
        }

        java.util.concurrent.atomic.AtomicReference<Map<String, Map<String, Object>>> dictRef =
                new java.util.concurrent.atomic.AtomicReference<>(resolveValueMaps(profile.getSourceType()));
        MappingPreviewer previewer = new MappingPreviewer(engine,
                mapCode -> dictRef.get().get(mapCode));
        MappingDtos.PreviewResult result = previewer.preview(headerRules, detailRules, sample);
        if (rows.isEmpty()) {
            result.getIssues().add(MappingDtos.MappingIssue.warn(-1, null,
                    "该单据类型还没有任何映射行（既无草稿也无已发布），预览结果为空"));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public MappingDtos.MappingExport export(Long profileId, String billType) {
        SyncMappingProfile profile = requireVisibleProfile(profileId, currentTenantId());
        String type = trimToNull(billType);
        List<SyncMappingRow> rows = resolveRowsForValidation(profile, type);
        MappingDtos.MappingExport export = new MappingDtos.MappingExport();
        export.setProfile(toProfileVO(profile));
        export.setBillType(type);
        export.setRows(rows.stream().map(this::toRowVO).collect(Collectors.toList()));
        return export;
    }

    @Override
    public List<MappingDtos.MappingRowVO> importRows(Long profileId, MappingDtos.MappingBatchRequest request) {
        if (request == null || request.getRows() == null || request.getRows().isEmpty()) {
            throw BusinessException.badRequest("导入内容为空");
        }
        String billType = trimToNull(request.getBillType());
        if (billType == null) {
            // 导入允许「行里各自带 billType」，此时按行分组写入
            Set<String> types = request.getRows().stream()
                    .map(MappingDtos.MappingRowVO::getBillType)
                    .filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (types.isEmpty()) {
                throw BusinessException.badRequest("导入内容缺少单据类型（billType）");
            }
            List<MappingDtos.MappingRowVO> saved = new ArrayList<>();
            for (String type : types) {
                MappingDtos.MappingBatchRequest sub = new MappingDtos.MappingBatchRequest();
                sub.setBillType(type);
                sub.setRows(request.getRows().stream()
                        .filter(r -> type.equals(trimToNull(r.getBillType())))
                        .collect(Collectors.toList()));
                saved.addAll(batchSave(profileId, sub));
            }
            return saved;
        }
        return batchSave(profileId, request);
    }

    // ══════════════════════════════════════════════════════════════════════
    // 值字典
    // ══════════════════════════════════════════════════════════════════════

    @Override
    @Transactional(readOnly = true)
    public List<MappingDtos.ValueMapVO> listValueMaps(String sourceType) {
        Long tenantId = currentTenantId();
        LambdaQueryWrapper<SyncValueMapping> wrapper = Wrappers.lambdaQuery();
        if (sourceType != null && !sourceType.isBlank()) {
            wrapper.eq(SyncValueMapping::getSourceType, sourceType);
        }
        visibleValueMapFilter(wrapper, tenantId);
        wrapper.orderByAsc(SyncValueMapping::getTenantId).orderByAsc(SyncValueMapping::getMapCode);
        return valueMapMapper.selectList(wrapper).stream().map(this::toValueMapVO).collect(Collectors.toList());
    }

    @Override
    public MappingDtos.ValueMapVO createValueMap(MappingDtos.ValueMapRequest request) {
        if (request == null) {
            throw BusinessException.badRequest("值字典内容不能为空");
        }
        String sourceType = trimToNull(request.getSourceType());
        String mapCode = trimToNull(request.getMapCode());
        String mapName = trimToNull(request.getMapName());
        if (sourceType == null || mapCode == null || mapName == null) {
            throw BusinessException.badRequest("sourceType / mapCode / mapName 均不能为空");
        }
        Long tenantId = currentTenantId();
        Long exists = valueMapMapper.selectCount(Wrappers.<SyncValueMapping>lambdaQuery()
                .eq(SyncValueMapping::getTenantId, tenantId)
                .eq(SyncValueMapping::getSourceType, sourceType)
                .eq(SyncValueMapping::getMapCode, mapCode));
        if (exists != null && exists > 0) {
            throw BusinessException.badRequest("值字典编码「" + mapCode + "」已存在");
        }
        LocalDateTime now = LocalDateTime.now();
        SyncValueMapping entity = new SyncValueMapping()
                .setTenantId(tenantId)
                .setSourceType(sourceType)
                .setMapCode(mapCode)
                .setMapName(mapName)
                .setDescription(trimToNull(request.getDescription()))
                .setItems(request.getItems() == null ? new LinkedHashMap<>() : request.getItems())
                .setStatus(request.getStatus() == null ? 1 : request.getStatus())
                .setVersion(0);
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        valueMapMapper.insert(entity);
        return toValueMapVO(entity);
    }

    @Override
    public MappingDtos.ValueMapVO updateValueMap(Long id, MappingDtos.ValueMapRequest request) {
        SyncValueMapping existing = requireOwnedValueMap(id);
        if (request == null) {
            throw BusinessException.badRequest("值字典内容不能为空");
        }
        if (request.getMapName() != null) {
            existing.setMapName(trimToNull(request.getMapName()));
        }
        if (request.getDescription() != null) {
            existing.setDescription(trimToNull(request.getDescription()));
        }
        if (request.getItems() != null) {
            existing.setItems(request.getItems());
        }
        if (request.getStatus() != null) {
            existing.setStatus(request.getStatus());
        }
        existing.setUpdateTime(LocalDateTime.now());
        valueMapMapper.updateById(existing);
        return toValueMapVO(existing);
    }

    @Override
    public void deleteValueMap(Long id) {
        SyncValueMapping existing = requireOwnedValueMap(id);
        valueMapMapper.deleteById(existing.getId());
        log.info("删除值字典: id={} code={}", existing.getId(), existing.getMapCode());
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Map<String, Object>> resolveValueMaps(String sourceType) {
        Long tenantId = currentTenantId();
        LambdaQueryWrapper<SyncValueMapping> wrapper = Wrappers.lambdaQuery();
        if (sourceType != null && !sourceType.isBlank()) {
            wrapper.eq(SyncValueMapping::getSourceType, sourceType);
        }
        wrapper.eq(SyncValueMapping::getStatus, 1);
        visibleValueMapFilter(wrapper, tenantId);
        // 本租户的字典优先（覆盖平台通用同名编码）：排序让 tenantId=0 先读，本租户后读覆盖
        wrapper.orderByAsc(SyncValueMapping::getTenantId);
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (SyncValueMapping entity : valueMapMapper.selectList(wrapper)) {
            result.put(entity.getMapCode(), entity.getItems() == null
                    ? Map.of() : entity.getItems());
        }
        return result;
    }

    // ══════════════════════════════════════════════════════════════════════
    // 源字段目录
    // ══════════════════════════════════════════════════════════════════════

    @Override
    @Transactional(readOnly = true)
    public List<MappingDtos.SchemaFieldVO> listSchemaFields(String sourceType, String billType) {
        Long tenantId = currentTenantId();
        LambdaQueryWrapper<SyncSourceSchemaField> wrapper = Wrappers.lambdaQuery();
        if (sourceType != null && !sourceType.isBlank()) {
            wrapper.eq(SyncSourceSchemaField::getSourceType, sourceType);
        }
        if (billType != null && !billType.isBlank()) {
            wrapper.eq(SyncSourceSchemaField::getBillType, billType);
        }
        wrapper.and(w -> w.eq(SyncSourceSchemaField::getTenantId, tenantId)
                .or().eq(SyncSourceSchemaField::getTenantId, PLATFORM_TENANT_ID));
        wrapper.orderByAsc(SyncSourceSchemaField::getBillType)
                .orderByAsc(SyncSourceSchemaField::getFieldName);
        return schemaFieldMapper.selectList(wrapper).stream().map(f -> {
            MappingDtos.SchemaFieldVO vo = new MappingDtos.SchemaFieldVO();
            vo.setFieldName(f.getFieldName());
            vo.setFieldLabel(f.getFieldLabel());
            vo.setDataType(f.getDataType());
            vo.setRequired(f.getRequired());
            vo.setSampleValue(f.getSampleValue());
            return vo;
        }).collect(Collectors.toList());
    }

    @Override
    public int refreshSchemaFields(MappingDtos.SchemaRefreshRequest request) {
        if (request == null) {
            throw BusinessException.badRequest("刷新内容不能为空");
        }
        String sourceType = trimToNull(request.getSourceType());
        String billType = trimToNull(request.getBillType());
        if (sourceType == null || billType == null) {
            throw BusinessException.badRequest("sourceType 与 billType 均不能为空");
        }
        List<MappingDtos.SchemaFieldVO> fields = request.getFields() == null ? List.of() : request.getFields();
        Long tenantId = currentTenantId();
        LocalDateTime now = LocalDateTime.now();

        // 「整体替换」语义：源侧字段清单是事实快照，旧字段残留会误导字段选择器
        List<SyncSourceSchemaField> olds = schemaFieldMapper.selectList(
                Wrappers.<SyncSourceSchemaField>lambdaQuery()
                        .eq(SyncSourceSchemaField::getTenantId, tenantId)
                        .eq(SyncSourceSchemaField::getSourceType, sourceType)
                        .eq(SyncSourceSchemaField::getBillType, billType));
        for (SyncSourceSchemaField old : olds) {
            schemaFieldMapper.deleteById(old.getId());
        }

        Set<String> seen = new HashSet<>();
        int written = 0;
        for (MappingDtos.SchemaFieldVO field : fields) {
            String name = field == null ? null : trimToNull(field.getFieldName());
            if (name == null || !seen.add(name)) {
                continue;
            }
            SyncSourceSchemaField entity = new SyncSourceSchemaField()
                    .setTenantId(tenantId)
                    .setSourceType(sourceType)
                    .setBillType(billType)
                    .setFieldName(name)
                    .setFieldLabel(trimToNull(field.getFieldLabel()))
                    .setDataType(trimToNull(field.getDataType()))
                    .setRequired(Boolean.TRUE.equals(field.getRequired()))
                    .setSampleValue(truncate(field.getSampleValue(), 500))
                    .setSourceVersion(trimToNull(request.getSourceVersion()))
                    .setDiscoveredAt(now);
            entity.setCreateTime(now);
            entity.setUpdateTime(now);
            schemaFieldMapper.insert(entity);
            written++;
        }
        log.info("刷新源字段目录: sourceType={} billType={} count={}", sourceType, billType, written);
        return written;
    }

    // ══════════════════════════════════════════════════════════════════════
    // 影响分析
    // ══════════════════════════════════════════════════════════════════════

    @Override
    @Transactional(readOnly = true)
    public MappingDtos.ImpactVO impact(String sourceType, String targetField) {
        String target = trimToNull(targetField);
        if (target == null) {
            throw BusinessException.badRequest("目标字段（targetField）不能为空");
        }
        Long tenantId = currentTenantId();
        MappingDtos.ImpactVO vo = new MappingDtos.ImpactVO();
        vo.setTargetField(target);

        List<Map<String, Object>> stats = rowMapper.selectImpactByTargetField(target);
        // 只统计「当前会话看得见的方案」：平台通用 + 本租户
        Set<Long> visibleIds = profileMapper.selectList(visibleProfileQuery(tenantId)).stream()
                .map(SyncMappingProfile::getId).collect(Collectors.toSet());
        int rowCount = 0;
        Set<String> billTypes = new LinkedHashSet<>();
        Set<Long> profileIds = new LinkedHashSet<>();
        for (Map<String, Object> stat : stats) {
            Object profileIdValue = stat.get("profileId");
            Long profileId = profileIdValue == null ? null : Long.valueOf(String.valueOf(profileIdValue));
            if (profileId == null || !visibleIds.contains(profileId)) {
                continue;
            }
            profileIds.add(profileId);
            Object billType = stat.get("billType");
            if (billType != null) {
                billTypes.add(String.valueOf(billType));
            }
            Object count = stat.get("rows");
            if (count != null) {
                rowCount += Integer.parseInt(String.valueOf(count));
            }
        }
        vo.setRowCount(rowCount);
        vo.setBillTypes(new ArrayList<>(billTypes));
        if (!profileIds.isEmpty()) {
            List<SyncMappingProfile> profiles = profileMapper.selectList(
                    Wrappers.<SyncMappingProfile>lambdaQuery().in(SyncMappingProfile::getId, profileIds));
            vo.setProfiles(profiles.stream().map(this::toProfileVO).collect(Collectors.toList()));
        }
        return vo;
    }

    /**
     * 发布影响估算：该方案已发布的映射覆盖到**本租户多少存量单据**。
     *
     * <p>为什么用 {@code sync_records} 而不是业务表：业务表里混着本地自建单据，
     * 且「哪张单来自哪个映射方案」没有落库；而 {@code sync_records} 一条源单一行、
     * 带 {@code bill_type}，正好是「映射重放会影响到的数据集」。</p>
     *
     * <p>租户口径：一律用**当前会话租户**。平台通用方案（{@code tenant_id=0}）的映射
     * 是全租户共用的，但它影响的是各租户自己的数据 —— 拿 0 去查只会得到空结果。</p>
     */
    @Override
    @Transactional(readOnly = true)
    public MappingDtos.ProfileImpactVO profileImpact(Long profileId, String billType) {
        Long tenantId = currentTenantId();
        SyncMappingProfile profile = requireVisibleProfile(profileId, tenantId);
        String type = trimToNull(billType);

        MappingDtos.ProfileImpactVO vo = new MappingDtos.ProfileImpactVO();
        vo.setProfileId(profile.getId());
        vo.setProfileCode(profile.getProfileCode());
        vo.setProfileName(profile.getProfileName());
        vo.setSourceType(profile.getSourceType());
        vo.setTenantId(tenantId);
        vo.setBillType(type);

        String sourceType = trimToNull(profile.getSourceType());
        List<Map<String, Object>> stats =
                impactMapper.countRecordsByProfile(tenantId, sourceType, profile.getProfileCode(), type);
        if (stats == null || stats.isEmpty()) {
            // 该方案（或该单据类型）在本租户没有任何存量数据 —— 如实返回 0，不猜
            return vo;
        }

        long total = 0L;
        for (Map<String, Object> stat : stats) {
            Object typeValue = stat.get("billType");
            if (typeValue == null) {
                continue;
            }
            String key = String.valueOf(typeValue);
            long records = toLong(stat.get("records"));
            vo.getBillTypes().add(key);
            vo.getByBillType().put(key, records);
            total += records;
        }
        vo.setTotalRecords(total);
        log.debug("映射发布影响估算: profile={}({}) tenant={} billType={} total={}",
                profile.getId(), profile.getProfileCode(), tenantId, type, total);
        return vo;
    }

    // ══════════════════════════════════════════════════════════════════════
    // 内部：归属与权限
    // ══════════════════════════════════════════════════════════════════════

    /**
     * 当前会话租户。取不到时**拒绝写入**而不是猜一个租户
     * （猜租户正是「数据落错租户、事后极难归因」的来源）。
     */
    private Long currentTenantId() {
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (tenantId == null) {
            throw BusinessException.badRequest("租户上下文缺失，已拒绝操作字段映射");
        }
        return tenantId;
    }

    private Long currentUserId() {
        try {
            return StpUtil.isLogin() ? StpUtil.getLoginIdAsLong() : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    /**
     * 平台超管判定：<b>必须按角色判，不能按权限码判</b>。
     *
     * <p>租户超管天然持有 {@code system:dataimport:*}（system:* 是平台码族），
     * 拿它当门槛等于没拦 —— 2026-09-29 实测用租户账号改通用映射，请求照样 200。
     * 角色码见 {@code SuperAdminConfig}：SUPER_ADMIN / admin / super_admin。</p>
     */
    private boolean isPlatformAdmin() {
        try {
            List<String> roles = StpUtil.getRoleList();
            return roles != null && roles.stream().anyMatch(r -> r != null && (
                    "SUPER_ADMIN".equalsIgnoreCase(r)
                            || "admin".equalsIgnoreCase(r)
                            || "super_admin".equalsIgnoreCase(r)));
        } catch (Exception e) {
            // 无会话（例如单元测试/后台任务）⇒ 保守判为非平台管理员
            return false;
        }
    }

    /** 平台通用方案判定：{@code tenant_id=0} 且 {@code profile_code=default} */
    private static boolean isPlatformDefault(SyncMappingProfile profile) {
        return profile != null
                && Objects.equals(profile.getTenantId(), PLATFORM_TENANT_ID)
                && DEFAULT_PROFILE_CODE.equalsIgnoreCase(profile.getProfileCode());
    }

    private LambdaQueryWrapper<SyncMappingProfile> visibleProfileQuery(Long tenantId) {
        LambdaQueryWrapper<SyncMappingProfile> wrapper = Wrappers.lambdaQuery();
        visibleProfileFilter(wrapper, tenantId);
        return wrapper;
    }

    /**
     * 可见方案谓词：<b>本租户自有 + 平台通用</b>。
     *
     * <p>⚠️ 表在 {@code IGNORE_TENANT_TABLES} 里，插件不会注入条件 —— 这段就是唯一的可见性来源，
     * 任何新增查询都必须经过它（或显式写等价条件）。</p>
     */
    private void visibleProfileFilter(LambdaQueryWrapper<SyncMappingProfile> wrapper, Long tenantId) {
        wrapper.and(w -> w.eq(SyncMappingProfile::getTenantId, tenantId)
                .or(x -> x.eq(SyncMappingProfile::getTenantId, PLATFORM_TENANT_ID)
                        .eq(SyncMappingProfile::getProfileCode, DEFAULT_PROFILE_CODE)));
    }

    private void visibleValueMapFilter(LambdaQueryWrapper<SyncValueMapping> wrapper, Long tenantId) {
        wrapper.and(w -> w.eq(SyncValueMapping::getTenantId, tenantId)
                .or().eq(SyncValueMapping::getTenantId, PLATFORM_TENANT_ID));
    }

    /** 读：本租户方案 或 平台通用方案；否则 404（不泄露其它租户方案是否存在） */
    private SyncMappingProfile requireVisibleProfile(Long profileId, Long tenantId) {
        if (profileId == null) {
            throw BusinessException.badRequest("方案 id 不能为空");
        }
        SyncMappingProfile profile = profileMapper.selectById(profileId);
        if (profile == null) {
            throw BusinessException.notFound("映射方案不存在");
        }
        boolean owned = Objects.equals(profile.getTenantId(), tenantId);
        if (!owned && !isPlatformDefault(profile)) {
            throw BusinessException.notFound("映射方案不存在");
        }
        return profile;
    }

    /** 写：本租户方案可改；平台通用方案只允许平台超管，否则 403 并提示「复制为新方案」 */
    private SyncMappingProfile requireWritableProfile(Long profileId, Long tenantId) {
        SyncMappingProfile profile = requireVisibleProfile(profileId, tenantId);
        if (!Objects.equals(profile.getTenantId(), tenantId) && !isPlatformAdmin()) {
            throw BusinessException.forbidden(
                    "平台通用映射方案为只读（改动会影响所有租户的导入）。如需定制，请「复制为新方案」后使用；"
                            + "或把问题反馈给平台管理员修改。");
        }
        return profile;
    }

    /** 值字典写：只允许本租户自有行（平台通用字典对租户只读） */
    private SyncValueMapping requireOwnedValueMap(Long id) {
        if (id == null) {
            throw BusinessException.badRequest("值字典 id 不能为空");
        }
        Long tenantId = currentTenantId();
        SyncValueMapping entity = valueMapMapper.selectById(id);
        if (entity == null) {
            throw BusinessException.notFound("值字典不存在");
        }
        if (!Objects.equals(entity.getTenantId(), tenantId)) {
            if (Objects.equals(entity.getTenantId(), PLATFORM_TENANT_ID) && !isPlatformAdmin()) {
                throw BusinessException.forbidden("平台通用值字典为只读，如需定制请在「值字典」里新建一份");
            }
            if (!Objects.equals(entity.getTenantId(), PLATFORM_TENANT_ID)) {
                throw BusinessException.notFound("值字典不存在");
            }
        }
        return entity;
    }

    // ══════════════════════════════════════════════════════════════════════
    // 内部：草稿 / 发布 / 回滚
    // ══════════════════════════════════════════════════════════════════════

    /**
     * 确保草稿存在：若该方案一条 DRAFT 都没有，就把 PUBLISHED 行整体复制成草稿。
     *
     * <p>为什么按「整方案」判空而不是按单据类型：方案第一次进入编辑态时，
     * 用户期望看到的是「现在发布的全部内容可改」，而不是「只有我点开的那个单据类型是空的」。</p>
     */
    private void ensureDraftRows(SyncMappingProfile profile) {
        List<SyncMappingRow> drafts = rowMapper.selectByProfileAndStatus(profile.getId(), STATUS_DRAFT);
        if (!drafts.isEmpty()) {
            return;
        }
        List<SyncMappingRow> published = rowMapper.selectByProfileAndStatus(profile.getId(), STATUS_PUBLISHED);
        if (published.isEmpty()) {
            // 全新方案（或迁移后仍为空）⇒ 没有可复制的行，草稿保持为空，由模板/导入填充
            return;
        }
        insertRows(published.stream()
                .map(row -> copyOf(row, profile, STATUS_DRAFT, 0))
                .collect(Collectors.toList()));
        log.info("从已发布行复制草稿: profile={} rows={}", profile.getId(), published.size());
    }

    /** 按 profile + billType 全量替换草稿行 */
    private void replaceDraft(SyncMappingProfile profile, String billType, List<SyncMappingRow> rows) {
        rowMapper.deleteByProfileBillTypeAndStatus(profile.getId(), billType, STATUS_DRAFT);
        insertRows(rows);
    }

    /**
     * 发布：校验 → 取审计摘要 → 删旧 PUBLISHED → 草稿转 PUBLISHED → 版本+1 → 写快照 → 写审计。
     *
     * <p>顺序不能换：先把校验跑完再动数据 —— 校验失败必须让库保持原样
     * （用户最不能接受的是「发布失败但已发布内容被删了一半」）。</p>
     */
    private SyncMappingProfile doPublish(SyncMappingProfile profile, String remark) {
        List<SyncMappingRow> drafts = rowMapper.selectByProfileAndStatus(profile.getId(), STATUS_DRAFT);
        if (drafts.isEmpty()) {
            throw BusinessException.badRequest("方案没有草稿内容，无法发布（可先按模板初始化或导入映射）");
        }
        // ① 校验（整方案草稿）
        Set<String> codes = resolveValueMaps(profile.getSourceType()).keySet();
        List<MappingDtos.MappingIssue> issues = MappingRules.validate(
                drafts.stream().map(this::toRowVO).collect(Collectors.toList()), codes);
        if (MappingRules.hasError(issues)) {
            String detail = issues.stream()
                    .filter(i -> "ERROR".equals(i.getLevel()))
                    .limit(5)
                    .map(i -> "[" + i.getRowIndex() + "] " + i.getMessage())
                    .collect(Collectors.joining("；"));
            throw BusinessException.badRequest("草稿存在配置错误，无法发布：" + detail);
        }

        int newVersion = (profile.getCurrentVersion() == null ? 0 : profile.getCurrentVersion()) + 1;
        Long userId = currentUserId();
        LocalDateTime now = LocalDateTime.now();

        // ② 先在内存里算好审计所需的摘要（**必须在删除旧 PUBLISHED 行之前**取数：
        //    删完之后只能看到新发布的行，连「上一版有多少行」都拿不到）
        Set<String> draftBillTypes = new LinkedHashSet<>();
        for (SyncMappingRow draft : drafts) {
            if (draft.getBillType() != null && !draft.getBillType().isBlank()) {
                draftBillTypes.add(draft.getBillType().trim());
            }
        }
        int previousVersion = profile.getCurrentVersion() == null ? 0 : profile.getCurrentVersion();
        List<SyncMappingRow> previousPublished =
                rowMapper.selectByProfileAndStatus(profile.getId(), STATUS_PUBLISHED);

        // ③ 删除旧的已发布行（发布是「以草稿为准」，不做差异比对 —— 差异留着没用，快照才有用）
        rowMapper.deleteByProfileAndStatus(profile.getId(), STATUS_PUBLISHED);

        // ④ 草稿转已发布，并盖上本次版本号
        for (SyncMappingRow draft : drafts) {
            SyncMappingRow published = new SyncMappingRow();
            published.setTenantId(profile.getTenantId());
            published.setSourceConfigId(draft.getSourceConfigId() == null ? 0L : draft.getSourceConfigId());
            published.setProfileId(profile.getId());
            published.setSourceType(profile.getSourceType());
            published.setProfile(profile.getProfileCode());
            published.setBillType(draft.getBillType());
            published.setScope(draft.getScope());
            published.setSourceField(draft.getSourceField());
            published.setSourceLabel(draft.getSourceLabel());
            published.setTargetField(draft.getTargetField());
            published.setTargetLabel(draft.getTargetLabel());
            published.setTransformType(draft.getTransformType());
            published.setTransformConfig(draft.getTransformConfig());
            published.setTransformRule(draft.getTransformRule());
            published.setValueMapCode(draft.getValueMapCode());
            published.setDefaultValue(draft.getDefaultValue());
            published.setRequired(draft.getRequired());
            published.setSortOrder(draft.getSortOrder());
            published.setStatus(draft.getStatus() == null ? 1 : draft.getStatus());
            published.setMappingStatus(STATUS_PUBLISHED);
            published.setMappingVersion(newVersion);
            published.setCreateTime(now);
            published.setUpdateTime(now);
            published.setCreateBy(userId);
            published.setUpdateBy(userId);
            rowMapper.insert(published);
        }
        rowMapper.deleteByProfileAndStatus(profile.getId(), STATUS_DRAFT);

        // ⑤ 方案版本推进
        profile.setCurrentVersion(newVersion);
        profile.setStatus(PROFILE_STATUS_PUBLISHED);
        profile.setPublishedAt(now);
        profile.setPublishedBy(userId);
        profile.setUpdateTime(now);
        profileMapper.updateById(profile);

        // ⑥ 写快照（该版本的全部已发布行）
        List<SyncMappingRow> published = rowMapper.selectByProfileAndStatus(profile.getId(), STATUS_PUBLISHED);
        SyncMappingRevision revision = new SyncMappingRevision()
                .setProfileId(profile.getId())
                .setVersion(newVersion)
                .setSnapshot(published.stream().map(this::toSnapshotNode).collect(Collectors.toList()))
                .setRemark(truncate(remark, 300))
                .setPublishedAt(now)
                .setPublishedBy(userId);
        revision.setCreateTime(now);
        revisionMapper.insert(revision);

        // ⑦ 写审计（发布成功路径；回滚也走这里，remark 里带「回滚至 vN」）
        String billTypes = String.join(",", draftBillTypes);
        writeAudit(profile, newVersion, SyncMappingAudit.ACTION_PUBLISH, userId, now,
                published.size(), billTypes, remark, previousVersion, previousPublished.size());

        log.info("发布映射方案: profile={} v{} rows={}", profile.getId(), newVersion, published.size());
        notifyEngineMappingReload();
        return profile;
    }

    /**
     * 写一条发布/回滚审计（只增不改）。
     *
     * <p><b>必须先取数再删旧行</b>：上一版行数在删除旧 PUBLISHED 之后就取不到了，
     * 因此 {@code previousVersion} / {@code previousRows} 由调用方在删除前算好传进来。</p>
     *
     * <p>{@code diff_jsonb} 只放精简摘要（单据类型、行数、上一版行数），
     * 不做逐字段 diff —— 内容差异由 {@code sync_mapping_revision.snapshot} 承担。</p>
     */
    private void writeAudit(SyncMappingProfile profile, int version, String action, Long userId,
                            LocalDateTime now, int rowCount, String billTypes, String remark,
                            int previousVersion, int previousRows) {
        SyncMappingAudit audit = new SyncMappingAudit()
                .setProfileId(profile.getId())
                .setTenantId(profile.getTenantId())
                .setVersion(version)
                .setAction(action)
                .setActorId(userId == null ? 0L : userId)
                .setActorName(resolveActorName(userId))
                .setRowCount(rowCount)
                .setBillTypes(billTypes)
                .setRemark(truncate(remark, 300));

        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("billTypes", billTypes.isEmpty() ? List.of() : new ArrayList<>(List.of(billTypes.split(","))));
        diff.put("rows", rowCount);
        diff.put("previousVersion", previousVersion);
        diff.put("previousRows", previousRows);
        diff.put("status", PROFILE_STATUS_PUBLISHED);
        audit.setDiffJsonb(diff);

        audit.setCreateTime(now);
        auditMapper.insert(audit);
    }

    /**
     * 操作人显示名（审计留快照）。
     *
     * <p>查 {@code sys_user} 失败不影响发布：审计的核心是「谁（id）」，
     * 昵称只是便于阅读的补充，取不到就退化成 {@code #id}，
     * 绝不能让一条昵称查询把整个发布事务打回。</p>
     */
    private String resolveActorName(Long userId) {
        if (userId == null || userId <= 0) {
            return "system";
        }
        try {
            SysUser user = userMapper.selectById(userId);
            if (user != null) {
                String name = trimToNull(user.getRealName());
                if (name == null) {
                    name = trimToNull(user.getNickname());
                }
                if (name == null) {
                    name = trimToNull(user.getUsername());
                }
                if (name != null) {
                    return truncate(name, 128);
                }
            }
        } catch (Exception e) {
            log.warn("查询操作人名称失败（不影响发布审计）: userId={} err={}", userId, e.getMessage());
        }
        return "#" + userId;
    }

    /**
     * 发布/回滚后主动让引擎失效映射缓存（best-effort）。
     *
     * <p>引擎侧缓存 TTL 是 300 秒；不通知的话用户发布后会以为“没生效”。
     * 引擎没起/网络抖动都不影响发布本身。</p>
     */
    private void notifyEngineMappingReload() {
        try {
            HttpRequest req = HttpRequest.newBuilder(
                            URI.create(engineApiUrl + "/api/sync/mapping/reload"))
                    .timeout(Duration.ofSeconds(3))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            log.warn("通知引擎刷新映射缓存失败（不影响发布）: {}", e.getMessage());
        }
    }

    /** 读某版本快照；实体映射读不到时回退 {@code ::text} 读法并反序列化 */
    private List<Map<String, Object>> loadSnapshot(Long profileId, Integer version) {
        List<SyncMappingRevision> revisions = revisionMapper.selectList(
                Wrappers.<SyncMappingRevision>lambdaQuery()
                        .eq(SyncMappingRevision::getProfileId, profileId)
                        .eq(SyncMappingRevision::getVersion, version)
                        .orderByDesc(SyncMappingRevision::getId));
        if (revisions.isEmpty()) {
            throw BusinessException.notFound("方案版本 v" + version + " 不存在");
        }
        List<Map<String, Object>> snapshot = revisions.get(0).getSnapshot();
        if (snapshot != null && !snapshot.isEmpty()) {
            return snapshot;
        }
        // 回退：jsonb::text 显式读，Java 侧反序列化（与实体读法结构一致）
        List<Map<String, Object>> raw = revisionMapper.selectSnapshotsAsText(profileId, version);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Object node = raw.get(0).get("snapshot");
        if (node == null) {
            node = raw.get(0).get("SNAPSHOT");
        }
        if (node == null) {
            return List.of();
        }
        try {
            return cn.aiedge.integration.mapping.support.JsonbTypeHandler.readListOfMap(String.valueOf(node));
        } catch (java.sql.SQLException e) {
            throw BusinessException.internalError("版本快照解析失败：" + e.getMessage());
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // 内部：转换辅助
    // ══════════════════════════════════════════════════════════════════════

    /** 校验/预览用的行：有草稿看草稿（发布后的结果），否则看已发布 */
    private List<SyncMappingRow> resolveRowsForValidation(SyncMappingProfile profile, String billType) {
        List<SyncMappingRow> drafts = rowMapper.selectByProfileBillTypeAndStatus(
                profile.getId(), billType, STATUS_DRAFT);
        if (!drafts.isEmpty()) {
            return drafts;
        }
        return rowMapper.selectByProfileBillTypeAndStatus(profile.getId(), billType, STATUS_PUBLISHED);
    }

    private List<MappingDtos.MappingRowVO> rowsOf(SyncMappingProfile profile, String billType, String status) {
        return rowMapper.selectByProfileBillTypeAndStatus(profile.getId(), billType, status)
                .stream().map(this::toRowVO).collect(Collectors.toList());
    }

    private void insertRows(List<SyncMappingRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        Long userId = currentUserId();
        for (SyncMappingRow row : rows) {
            row.setId(null);
            row.setDeleted(0);
            if (row.getStatus() == null) {
                row.setStatus(1);
            }
            if (row.getRequired() == null) {
                row.setRequired(false);
            }
            if (row.getTransformConfig() == null) {
                row.setTransformConfig(new LinkedHashMap<>());
            }
            row.setCreateTime(now);
            row.setUpdateTime(now);
            row.setCreateBy(userId);
            row.setUpdateBy(userId);
            rowMapper.insert(row);
        }
    }

    /** 复制一条行为目标方案的某状态行（用于草稿复制 / 模板落地 / 跨方案复制） */
    private SyncMappingRow copyOf(SyncMappingRow source, SyncMappingProfile target, String status, int version) {
        SyncMappingRow row = new SyncMappingRow();
        row.setTenantId(target.getTenantId());
        row.setSourceConfigId(source.getSourceConfigId() == null ? 0L : source.getSourceConfigId());
        row.setProfileId(target.getId());
        row.setSourceType(target.getSourceType());
        row.setProfile(target.getProfileCode());
        row.setBillType(source.getBillType());
        row.setScope(source.getScope() == null ? "HEADER" : source.getScope());
        row.setSourceField(source.getSourceField());
        row.setSourceLabel(source.getSourceLabel());
        row.setTargetField(source.getTargetField());
        row.setTargetLabel(source.getTargetLabel());
        row.setTransformType(source.getTransformType());
        row.setTransformConfig(source.getTransformConfig() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(source.getTransformConfig()));
        row.setTransformRule(source.getTransformRule());
        row.setValueMapCode(source.getValueMapCode());
        row.setDefaultValue(source.getDefaultValue());
        row.setRequired(source.getRequired());
        row.setSortOrder(source.getSortOrder());
        row.setStatus(source.getStatus() == null ? 1 : source.getStatus());
        row.setMappingStatus(status);
        row.setMappingVersion(version);
        return row;
    }

    /** 把请求里的行转成实体（写草稿）：清空身份字段，补齐归属与默认值 */
    private List<SyncMappingRow> toEntities(SyncMappingProfile profile, String billType,
                                            List<MappingDtos.MappingRowVO> rows, String status) {
        List<SyncMappingRow> entities = new ArrayList<>();
        if (rows == null) {
            return entities;
        }
        int sortOrder = 0;
        Set<String> usedSortOrders = new HashSet<>();
        for (MappingDtos.MappingRowVO vo : rows) {
            if (vo == null) {
                sortOrder++;
                continue;
            }
            String type = TransformEngine.isSupportedType(vo.getTransformType())
                    ? vo.getTransformType().trim().toLowerCase(Locale.ROOT) : "direct";
            Map<String, Object> cfg = vo.getTransformConfig() == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(vo.getTransformConfig());
            // 旧字段兼容：新结构为空时用 transformConfig 补一份（不丢失老配置信息）
            if (cfg.isEmpty()) {
                cfg.putAll(TransformEngine.effectiveConfig(null, null, type, vo.getDefaultValue()));
            }
            String mapCode = trimToNull(vo.getValueMapCode());
            if (mapCode == null && cfg.get("valueMapCode") != null) {
                mapCode = String.valueOf(cfg.get("valueMapCode"));
            }

            SyncMappingRow entity = new SyncMappingRow()
                    .setTenantId(profile.getTenantId())
                    .setSourceConfigId(0L)
                    .setProfileId(profile.getId())
                    .setSourceType(profile.getSourceType())
                    .setProfile(profile.getProfileCode())
                    .setBillType(trimToNull(vo.getBillType()) == null ? billType : vo.getBillType().trim())
                    .setScope(normalizeScope(vo.getScope()))
                    .setSourceField(vo.getSourceField() == null ? "" : vo.getSourceField().trim())
                    .setSourceLabel(trimToNull(vo.getSourceLabel()))
                    .setTargetField(vo.getTargetField() == null ? "" : vo.getTargetField().trim())
                    .setTargetLabel(trimToNull(vo.getTargetLabel()))
                    .setTransformType(type)
                    .setTransformConfig(cfg)
                    .setValueMapCode(mapCode)
                    .setDefaultValue(trimToNull(vo.getDefaultValue()))
                    .setRequired(Boolean.TRUE.equals(vo.getRequired()))
                    .setStatus(vo.getStatus() == null ? 1 : vo.getStatus())
                    .setMappingStatus(status)
                    .setMappingVersion(0);
            // 排序：尊重前端给出的 sortOrder，重复/缺失则按提交顺序补齐
            Integer requested = vo.getSortOrder();
            if (requested != null && requested >= 0 && usedSortOrders.add(String.valueOf(requested))) {
                entity.setSortOrder(requested);
            } else {
                entity.setSortOrder(sortOrder);
            }
            sortOrder++;
            entities.add(entity);
        }
        return entities;
    }

    private static String normalizeScope(String scope) {
        if (scope == null || scope.isBlank()) {
            return "HEADER";
        }
        String value = scope.trim().toUpperCase(Locale.ROOT);
        return "DETAIL".equals(value) ? "DETAIL" : "HEADER";
    }

    private static String normalizeMappingStatus(String mappingStatus) {
        if (mappingStatus == null || mappingStatus.isBlank()) {
            return STATUS_PUBLISHED;
        }
        String value = mappingStatus.trim().toUpperCase(Locale.ROOT);
        if (!STATUS_DRAFT.equals(value) && !STATUS_PUBLISHED.equals(value)) {
            throw BusinessException.badRequest("mappingStatus 只能是 DRAFT 或 PUBLISHED");
        }
        return value;
    }

    // ══════════════════════════════════════════════════════════════════════
    // 内部：实体 ↔ DTO / 快照
    // ══════════════════════════════════════════════════════════════════════

    private MappingDtos.ProfileVO toProfileVO(SyncMappingProfile profile) {
        MappingDtos.ProfileVO vo = new MappingDtos.ProfileVO();
        vo.setId(profile.getId());
        vo.setTenantId(profile.getTenantId());
        vo.setSourceType(profile.getSourceType());
        vo.setProfileCode(profile.getProfileCode());
        vo.setProfileName(profile.getProfileName());
        vo.setDescription(profile.getDescription());
        vo.setCurrentVersion(profile.getCurrentVersion());
        vo.setStatus(profile.getStatus());
        vo.setIsDefault(isPlatformDefault(profile));
        vo.setEditable(Objects.equals(profile.getTenantId(), currentTenantId()) || isPlatformAdmin());
        vo.setPublishedAt(profile.getPublishedAt());
        return vo;
    }

    private MappingDtos.MappingRowVO toRowVO(SyncMappingRow row) {
        MappingDtos.MappingRowVO vo = new MappingDtos.MappingRowVO();
        vo.setId(row.getId());
        vo.setProfileId(row.getProfileId());
        vo.setBillType(row.getBillType());
        vo.setScope(row.getScope() == null ? "HEADER" : row.getScope());
        vo.setSourceField(row.getSourceField());
        vo.setSourceLabel(row.getSourceLabel());
        vo.setTargetField(row.getTargetField());
        vo.setTargetLabel(row.getTargetLabel());
        vo.setTransformType(row.getTransformType());
        vo.setTransformConfig(TransformEngine.effectiveConfig(row.getTransformConfig(), row.getTransformRule(),
                row.getTransformType(), row.getDefaultValue()));
        vo.setValueMapCode(row.getValueMapCode());
        vo.setDefaultValue(row.getDefaultValue());
        vo.setRequired(row.getRequired());
        vo.setSortOrder(row.getSortOrder());
        vo.setMappingStatus(row.getMappingStatus());
        vo.setMappingVersion(row.getMappingVersion());
        vo.setStatus(row.getStatus());
        return vo;
    }

    private MappingDtos.ValueMapVO toValueMapVO(SyncValueMapping entity) {
        MappingDtos.ValueMapVO vo = new MappingDtos.ValueMapVO();
        vo.setId(entity.getId());
        vo.setSourceType(entity.getSourceType());
        vo.setMapCode(entity.getMapCode());
        vo.setMapName(entity.getMapName());
        vo.setDescription(entity.getDescription());
        vo.setItems(entity.getItems() == null ? new LinkedHashMap<>() : entity.getItems());
        vo.setStatus(entity.getStatus());
        vo.setEditable(Objects.equals(entity.getTenantId(), currentTenantId()) || isPlatformAdmin());
        return vo;
    }

    /** 行 → 快照节点（列名 → 值，与迁移里的 {@code jsonb_agg(to_jsonb(m))} 同构） */
    private Map<String, Object> toSnapshotNode(SyncMappingRow row) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", row.getId());
        node.put("tenant_id", row.getTenantId());
        node.put("source_config_id", row.getSourceConfigId());
        node.put("profile_id", row.getProfileId());
        node.put("source_type", row.getSourceType());
        node.put("bill_type", row.getBillType());
        node.put("scope", row.getScope());
        node.put("source_field", row.getSourceField());
        node.put("source_label", row.getSourceLabel());
        node.put("target_field", row.getTargetField());
        node.put("target_label", row.getTargetLabel());
        node.put("transform_type", row.getTransformType());
        node.put("transform_config", row.getTransformConfig());
        node.put("transform_rule", row.getTransformRule());
        node.put("value_map_code", row.getValueMapCode());
        node.put("default_value", row.getDefaultValue());
        node.put("required", row.getRequired());
        node.put("sort_order", row.getSortOrder());
        node.put("status", row.getStatus());
        node.put("profile", row.getProfile());
        node.put("mapping_status", row.getMappingStatus());
        node.put("mapping_version", row.getMappingVersion());
        node.put("deleted", row.getDeleted());
        return node;
    }

    /** 快照节点 → 草稿行（兼容 snake_case 与 camelCase 两种键名） */
    private SyncMappingRow fromSnapshotNode(Map<String, Object> node, SyncMappingProfile profile) {
        if (node == null) {
            return null;
        }
        String targetField = text(node, "target_field", "targetField");
        String billType = text(node, "bill_type", "billType");
        if (targetField == null || billType == null) {
            log.warn("快照行缺少 bill_type/target_field，已跳过: profile={} node={}", profile.getId(), node.keySet());
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> config = null;
        Object configNode = first(node, "transform_config", "transformConfig");
        if (configNode instanceof Map<?, ?> map) {
            config = (Map<String, Object>) map;
        }
        SyncMappingRow row = new SyncMappingRow()
                .setTenantId(profile.getTenantId())
                .setSourceConfigId(number(node, "source_config_id", "sourceConfigId"))
                .setProfileId(profile.getId())
                .setSourceType(profile.getSourceType())
                .setProfile(profile.getProfileCode())
                .setBillType(billType)
                .setScope(normalizeScope(text(node, "scope", "scope")))
                .setSourceField(text(node, "source_field", "sourceField"))
                .setSourceLabel(text(node, "source_label", "sourceLabel"))
                .setTargetField(targetField)
                .setTargetLabel(text(node, "target_label", "targetLabel"))
                .setTransformType(text(node, "transform_type", "transformType"))
                .setTransformConfig(config == null ? new LinkedHashMap<>() : new LinkedHashMap<>(config))
                .setTransformRule(text(node, "transform_rule", "transformRule"))
                .setValueMapCode(text(node, "value_map_code", "valueMapCode"))
                .setDefaultValue(text(node, "default_value", "defaultValue"))
                .setRequired(Boolean.TRUE.equals(bool(node, "required", "required")))
                .setStatus(integer(node, "status", "status"))
                .setMappingStatus(STATUS_DRAFT)
                .setMappingVersion(0);
        Integer sortOrder = integer(node, "sort_order", "sortOrder");
        row.setSortOrder(sortOrder == null ? 0 : sortOrder);
        return row;
    }

    private static Object first(Map<String, Object> node, String... keys) {
        for (String key : keys) {
            if (node.containsKey(key)) {
                return node.get(key);
            }
        }
        return null;
    }

    private static String text(Map<String, Object> node, String... keys) {
        Object value = first(node, keys);
        return value == null ? null : String.valueOf(value);
    }

    private static Long number(Map<String, Object> node, String... keys) {
        Object value = first(node, keys);
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer integer(Map<String, Object> node, String... keys) {
        Object value = first(node, keys);
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean bool(Map<String, Object> node, String... keys) {
        Object value = first(node, keys);
        if (value instanceof Boolean b) {
            return b;
        }
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return "true".equalsIgnoreCase(text) || "1".equals(text) ? Boolean.TRUE : Boolean.FALSE;
    }

    private static String trimToNull(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 把 Mapper 返回的计数（可能是 Long/Integer/BigDecimal/String）统一成 long */
    private static long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
