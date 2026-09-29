package cn.aiedge.dict.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 字典类型实体
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
@TableName("sys_dict_type")
public class DictType {

    /**
     * 字典类型ID
     */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /**
     * 租户ID
     */
    private Long tenantId;

    /**
     * 字典类型编码（唯一）
     */
    private String dictCode;

    /**
     * 字典类型名称
     */
    private String dictName;

    /**
     * 字典类型描述
     */
    private String description;

    /**
     * 父字典ID（用于树形结构，0表示顶级）
     */
    private Long parentId;

    /**
     * 排序号
     */
    private Integer sortOrder;

    /**
     * 状态：ENABLED, DISABLED
     */
    private String status;

    /**
     * 是否内置：Y-是（系统内置不可删除）, N-否
     */
    private String isBuiltIn;

    /**
     * 备注
     */
    private String remark;

    /**
     * 创建者ID
     */
    private Long createBy;

    /**
     * 创建时间
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /**
     * 更新者ID
     */
    private Long updateBy;

    /**
     * 更新时间
     */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /**
     * 是否删除：0-未删除, 1-已删除
     */
    @TableLogic
    private Integer deleted;

    /**
     * 状态枚举
     *
     * code 一律为**大写**：读取侧（DictTypeMapper.xml 的 status 筛选）与前端
     * （views/system/dict/index.vue 的 `status === 'ENABLED'`）都按大写判定，
     * 字段注释口径也是大写，故写入必须同为 'ENABLED'/'DISABLED'。
     */
    public enum Status {
        ENABLED("ENABLED", "启用"),
        DISABLED("DISABLED", "禁用");

        private final String code;
        private final String desc;

        Status(String code, String desc) {
            this.code = code;
            this.desc = desc;
        }

        public String getCode() { return code; }
        public String getDesc() { return desc; }

        /**
         * 归一化状态值：把外部传入的状态统一收敛为大写口径。
         *
         * 与 DictItem.Status#normalize 同理：历史实现写入小写、读取按大写匹配，
         * 造成「保存成功但读不到」；前端又按大写精确比较，故写入侧必须统一转大写。
         *
         * @param status 外部传入的状态（可能为任意大小写）
         * @return 去空格并大写后的状态；null / 空白返回 null，交由调用方兜底默认值
         */
        public static String normalize(String status) {
            if (status == null) {
                return null;
            }
            String trimmed = status.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            return trimmed.toUpperCase(Locale.ROOT);
        }
    }
}
