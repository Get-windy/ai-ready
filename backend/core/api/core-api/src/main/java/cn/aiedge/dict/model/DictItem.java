package cn.aiedge.dict.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 字典项实体
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Data
@TableName("sys_dict_item")
public class DictItem {

    /**
     * 字典项ID
     */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /**
     * 租户ID
     */
    private Long tenantId;

    /**
     * 字典类型ID
     */
    private Long dictTypeId;

    /**
     * 字典项值
     */
    private String itemValue;

    /**
     * 字典项文本（显示值）
     */
    private String itemText;

    /**
     * 字典项描述
     */
    private String description;

    /**
     * 父字典项ID（用于树形结构，0表示顶级）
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
     * 是否默认：Y-是, N-否
     */
    private String isDefault;

    /**
     * 扩展属性（JSON格式）
     */
    private String extraAttrs;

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
     * code 一律为**大写**：读取侧（DictItemMapper.xml 的 status 筛选）与前端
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
         * 历史实现写入小写 'enabled'、读取却按大写 'ENABLED' 匹配，导致新建的字典项
         * 「保存成功但立刻读不到」；同时前端按大写精确比较，落库若为小写还会显示成「停用」。
         * 因此写入侧统一转大写（不是原样透传），保证落库值与返回给前端的值都规范。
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
