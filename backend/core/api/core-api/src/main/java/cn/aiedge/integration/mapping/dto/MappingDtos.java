package cn.aiedge.integration.mapping.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外链同步字段映射 v2（{@code /api/v1/sync-mapping/**}）的请求 / 响应 DTO。
 *
 * <p>集中放在一个文件里：这些结构只被本模块使用、字段少且互相引用，
 * 拆 20 个文件反而不好读。全部用 {@code static} 内部类命名空间化。</p>
 *
 * <p><b>id 一律按字符串序列化</b>：主键是雪花号（19 位），走 JSON number 到前端会被
 * JS 的 double 截断（{@code …2145} → {@code …2100}），回传后按 id 更新会静默落空。</p>
 */
public final class MappingDtos {

    private MappingDtos() {
    }

    // ══════════════════════════ 方案（profile） ══════════════════════════

    /** 方案的对外视图：{@code editable} 与 {@code isDefault} 是派生字段（不落库）。 */
    @Data
    public static class ProfileVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long id;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long tenantId;
        private String sourceType;
        private String profileCode;
        private String profileName;
        private String description;
        private Integer currentVersion;
        private String status;
        private Boolean isDefault;
        /** 当前会话是否有权修改（平台通用方案对租户为 false） */
        private Boolean editable;
        private LocalDateTime publishedAt;
    }

    /** 新建方案请求；带 {@code fromProfileId} 时把源方案的**已发布行**复制成新方案的草稿。 */
    @Data
    public static class ProfileCreateRequest {
        private String sourceType;
        private String profileCode;
        private String profileName;
        private String description;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long fromProfileId;
    }

    /** 版本记录视图 */
    @Data
    public static class RevisionVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long id;
        private Integer version;
        private String remark;
        private LocalDateTime publishedAt;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long publishedBy;
    }

    // ══════════════════════════ 映射行（mappings） ══════════════════════════

    /** 映射行视图（契约字段） */
    @Data
    public static class MappingRowVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long id;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long profileId;
        private String billType;
        /** HEADER / DETAIL */
        private String scope;
        private String sourceField;
        private String sourceLabel;
        private String targetField;
        private String targetLabel;
        private String transformType;
        private Map<String, Object> transformConfig;
        private String valueMapCode;
        private String defaultValue;
        private Boolean required;
        private Integer sortOrder;
        private String mappingStatus;
        private Integer mappingVersion;
        private Integer status;
    }

    /** 批量保存 / 导入请求：{@code rows} 里不带 profileId，由路径参数决定 */
    @Data
    public static class MappingBatchRequest {
        private String billType;
        private List<MappingRowVO> rows = new ArrayList<>();
    }

    /** 预览请求：{@code sample} 里放一条源数据（明细数组键为 details 或 items） */
    @Data
    public static class PreviewRequest {
        private String billType;
        private Map<String, Object> sample = new LinkedHashMap<>();
    }

    /** 预览结果 */
    @Data
    public static class PreviewResult {
        private Map<String, Object> header = new LinkedHashMap<>();
        private List<Map<String, Object>> details = new ArrayList<>();
        private List<MappingIssue> issues = new ArrayList<>();
    }

    /** 校验 / 预览的问题项 */
    @Data
    public static class MappingIssue {
        /** 行下标（从 0 开始；-1 表示不属于某一行） */
        private Integer rowIndex;
        /** 出错字段（源字段或目标字段） */
        private String field;
        /** ERROR / WARN（ERROR 阻止发布） */
        private String level;
        private String message;

        public MappingIssue() {
        }

        public MappingIssue(Integer rowIndex, String field, String level, String message) {
            this.rowIndex = rowIndex;
            this.field = field;
            this.level = level;
            this.message = message;
        }

        public static MappingIssue error(int rowIndex, String field, String message) {
            return new MappingIssue(rowIndex, field, "ERROR", message);
        }

        public static MappingIssue warn(int rowIndex, String field, String message) {
            return new MappingIssue(rowIndex, field, "WARN", message);
        }
    }

    /** 导出结构 */
    @Data
    public static class MappingExport {
        private ProfileVO profile;
        private String billType;
        private List<MappingRowVO> rows = new ArrayList<>();
    }

    // ══════════════════════════ 值字典（value-maps） ══════════════════════════

    @Data
    public static class ValueMapVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long id;
        private String sourceType;
        private String mapCode;
        private String mapName;
        private String description;
        private Map<String, Object> items = new LinkedHashMap<>();
        private Integer status;
        /** 当前会话是否有权修改（平台通用字典对租户为 false） */
        private Boolean editable;
    }

    @Data
    public static class ValueMapRequest {
        private String sourceType;
        private String mapCode;
        private String mapName;
        private String description;
        private Map<String, Object> items = new LinkedHashMap<>();
        private Integer status;
    }

    // ══════════════════════════ 源字段目录（schema-fields） ══════════════════════════

    @Data
    public static class SchemaFieldVO {
        private String fieldName;
        private String fieldLabel;
        private String dataType;
        private Boolean required;
        private String sampleValue;
    }

    @Data
    public static class SchemaRefreshRequest {
        private String sourceType;
        private String billType;
        private List<SchemaFieldVO> fields = new ArrayList<>();
        /** 源侧版本标记（可选，便于排查「字段是哪一版接口的」） */
        private String sourceVersion;
    }

    // ══════════════════════════ 影响分析（impact） ══════════════════════════

    @Data
    public static class ImpactVO {
        private String targetField;
        /** 引用该目标字段的映射行数 */
        private Integer rowCount;
        /** 涉及的单据类型 */
        private List<String> billTypes = new ArrayList<>();
        /** 涉及的方案（含平台通用方案） */
        private List<ProfileVO> profiles = new ArrayList<>();
    }

    // ══════════════════════════ 发布影响估算（profile impact） ══════════════════════════

    /**
     * 某个映射方案**已发布内容**覆盖到的存量数据量（发布前的影响估算）。
     *
     * <p>数据来源是 {@code sync_records}（同步引擎落下的源端原始行台账），
     * 按 (会话租户, 单据类型) 统计；只算「该方案已发布映射里登记过」的单据类型，
     * 所以这个数字就是「这次发布真正会波及的存量单据数」，而不是全库行数。</p>
     *
     * <p>{@code totalRecords} 是数值 ⇒ 用 {@code long}，雪花 id 才会遇到
     * JS double 截断的问题；这里的行数在 6 位~7 位量级，按 number 返回即可。</p>
     */
    @Data
    public static class ProfileImpactVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long profileId;
        /** 方案编码（default = 平台通用那套） */
        private String profileCode;
        /** 方案名称 */
        private String profileName;
        /** 外部系统类型 */
        private String sourceType;
        /** 统计所用的租户（平台通用方案 = 当前会话租户） */
        @JsonSerialize(using = ToStringSerializer.class)
        private Long tenantId;
        /** 本次只算这一种单据；未传时为 null（= 该方案覆盖的全部类型） */
        private String billType;
        /** 涉及的单据类型（升序） */
        private List<String> billTypes = new ArrayList<>();
        /** 台账总行数 = byBillType 求和 */
        private Long totalRecords = 0L;
        /** 单据类型 → 行数（保持 billTypes 的顺序） */
        private Map<String, Long> byBillType = new LinkedHashMap<>();
    }
}
