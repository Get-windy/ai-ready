package cn.aiedge.integration.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 外链同步「运维动作」的请求 / 响应 DTO：删除软删代理、漂移标记、配置校验。
 *
 * <p>集中放一个文件：三个动作各自只有一两个结构、字段少，拆三个文件反而难找
 * （与 {@code IpaasDtos} / {@code MappingDtos} 同一组织方式）。</p>
 *
 * <p><b>id 一律按字符串序列化</b>：{@code configId} / {@code id} 是 19 位雪花号，
 * 走 JSON number 到前端会被 JS 的 double 截断（{@code …2145} → {@code …2100}），
 * 前端回传后按 id 处理会静默落空 —— 与 {@code SyncDataSourceConfig} / {@code IpaasDtos} 同一口径。</p>
 */
public final class SyncOpsDtos {

    private SyncOpsDtos() {
    }

    // ══════════════════════════ ① 删除软删 ══════════════════════════

    /**
     * {@code POST /api/v1/sync-config/deletion/soft-delete} 的请求体。
     *
     * <p>两段式：{@code dryRun} 缺省 true 只报「会影响多少行」；真正删必须带
     * {@code confirm=SOFT_DELETE}。字段名与引擎侧（Python 下划线风格）并不一致 ——
     * 前端发驼峰，Java 统一归一成引擎的 {@code config_id / bill_type / source_ids / dry_run}
     * （与 {@code purgeSyncData} 同样的取舍：引擎不认识驼峰键）。</p>
     */
    @Data
    public static class SoftDeleteRequest {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long configId;
        /** 单据类型编码（如 601 = 销售出库单）；空 = 引擎按配置清单处理 */
        private String billType;
        /** 要软删的源单单号（字符串数组；按字符串接住，避免纯数字单号被前端转成 number 丢前导 0） */
        private List<String> sourceIds;
        /** 操作人（显示名/账号）；空 = 由服务层用会话用户兜底 */
        private String actor;
        /** true = 只统计不落库（缺省 true，两段式的第一段） */
        private Boolean dryRun;
        /** 确认口令：必须等于 {@code SOFT_DELETE} 才真正删除 */
        private String confirm;
    }

    // ══════════════════════════ ② 漂移标记已处理 ══════════════════════════

    /** {@code POST /api/v1/sync-config/schema-drift/{id}/resolve} 的请求体。 */
    @Data
    public static class DriftResolveRequest {
        /** 是否标记为已处理；缺省 true（标记已处理是本接口的主用途） */
        private Boolean resolved;
    }

    /**
     * 漂移列表的对外视图。
     *
     * <p>比实体多出 {@code oldType / newType} 两列（引擎 2026 新增，见契约：
     * {@code change_type} 可为 {@code added / removed / type_changed}）——
     * 只在这两个值非空时下发，老库没有这两列时前端拿到的是「没有」而不是 undefined。</p>
     *
     * <p>⚠️ {@code sampleValue} 是「类型或脱敏提示」，**不是**字段值明文。</p>
     */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SchemaDriftVO {
        @JsonSerialize(using = ToStringSerializer.class)
        private Long id;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long tenantId;
        private String sourceType;
        private String billType;
        private String fieldName;
        /** added / removed / type_changed（老数据可能为 null） */
        private String changeType;
        /** 变更前的类型（仅 type_changed 有意义）；老库无此列时为 null */
        private String oldType;
        /** 变更后的类型（added / type_changed 有意义）；老库无此列时为 null */
        private String newType;
        private String sampleValue;
        private Boolean resolved;
        private java.time.LocalDateTime firstSeen;
        private java.time.LocalDateTime lastSeen;
    }

    // ══════════════════════════ ③ 配置校验 ══════════════════════════

    /** 单条校验错误：{@code field} 是前端表单字段名，{@code message} 是给人看的一句话。 */
    @Data
    public static class ValidationError {
        private String field;
        private String message;

        public ValidationError() {
        }

        public ValidationError(String field, String message) {
            this.field = field;
            this.message = message;
        }
    }

    /**
     * {@code POST /api/v1/sync-config/validate} 的响应：{@code {valid, errors:[{field,message}]}}。
     *
     * <p>**不落库**：这个接口只回答「这份配置能不能存」，前端在保存前/表单失焦时调。</p>
     */
    @Data
    public static class ValidationResult {
        private boolean valid;
        private List<ValidationError> errors = new ArrayList<>();

        public void add(String field, String message) {
            this.errors.add(new ValidationError(field, message));
            this.valid = false;
        }
    }
}
