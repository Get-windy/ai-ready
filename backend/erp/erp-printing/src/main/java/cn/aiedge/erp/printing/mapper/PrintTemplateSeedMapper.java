package cn.aiedge.erp.printing.mapper;

import cn.aiedge.erp.printing.dto.v2.PrintTemplateSeedRow;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 内置模板种子的专用写入/查询通道。
 *
 * <p><b>为什么关掉租户拦截器</b>：种子可能在租户审批链路里执行，此时会话租户往往不是
 * 被开通租户（平台超管在租户 1 上审批租户 2）。若让拦截器再注入
 * {@code tenant_id = <会话租户>}，会与这里显式的 {@code tenant_id = #{tenantId}} 冲突，
 * 导致「查不到已有模板 → 重复插入 → 撞唯一约束」。因此本 Mapper 的租户归属
 * 一律由方法参数显式给出（{@code @InterceptorIgnore(tenantLine = "true")}）。</p>
 *
 * <p>JSONB 写入沿用 {@link PrintTemplateJsonMapper} 的口径：
 * {@code CAST(#{templateJson} AS jsonb)}，不能把字符串直接当 jsonb 参数。</p>
 */
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface PrintTemplateSeedMapper {

    /** 按幂等键 (tenant_id, page_code, scene, template_name) 查一条未删除模板 */
    @Select("SELECT template_id AS \"templateId\", tenant_id AS \"tenantId\", page_code AS \"pageCode\", "
            + "scene, template_mode AS \"templateMode\", template_name AS \"templateName\", "
            + "template_json AS \"templateJson\", paper_size AS \"paperSize\", "
            + "paper_width AS \"paperWidth\", paper_height AS \"paperHeight\", "
            + "margin_top AS \"marginTop\", margin_bottom AS \"marginBottom\", "
            + "margin_left AS \"marginLeft\", margin_right AS \"marginRight\", "
            + "status, is_default AS \"isDefault\", version, deleted "
            + "FROM sys_print_template "
            + "WHERE tenant_id = #{tenantId} AND page_code = #{pageCode} "
            + "  AND scene = #{scene} AND template_name = #{templateName} AND deleted = 0 "
            + "LIMIT 1")
    SysPrintTemplate selectTemplate(@Param("tenantId") Long tenantId,
                                    @Param("pageCode") String pageCode,
                                    @Param("scene") String scene,
                                    @Param("templateName") String templateName);

    /** 该 page + scene 下是否已有默认模板 */
    @Select("SELECT COUNT(1) FROM sys_print_template "
            + "WHERE tenant_id = #{tenantId} AND page_code = #{pageCode} "
            + "  AND scene = #{scene} AND is_default = TRUE AND deleted = 0")
    int countDefault(@Param("tenantId") Long tenantId,
                     @Param("pageCode") String pageCode,
                     @Param("scene") String scene);

    /** 已落库的模板名（状态统计用；只取未删除行） */
    @Select("SELECT page_code AS \"pageCode\", template_name AS \"templateName\" "
            + "FROM sys_print_template "
            + "WHERE tenant_id = #{tenantId} AND scene = #{scene} AND deleted = 0")
    List<PrintTemplateSeedRow> selectSeeded(@Param("tenantId") Long tenantId,
                                            @Param("scene") String scene);

    /** 新增模板（template_json 显式 CAST AS jsonb） */
    @Insert("INSERT INTO sys_print_template ("
            + "tenant_id, page_code, scene, template_mode, template_name, template_json, "
            + "paper_size, paper_width, paper_height, margin_top, margin_bottom, margin_left, margin_right, "
            + "status, is_default, version, created_by, created_at, updated_at, deleted) "
            + "VALUES ("
            + "#{tenantId}, #{pageCode}, #{scene}, #{templateMode}, #{templateName}, "
            + "CAST(#{templateJson} AS jsonb), "
            + "#{paperSize}, #{paperWidth}, #{paperHeight}, #{marginTop}, #{marginBottom}, "
            + "#{marginLeft}, #{marginRight}, "
            + "#{status}, #{isDefault}, #{version}, #{createdBy}, NOW(), NOW(), 0)")
    @Options(useGeneratedKeys = true, keyProperty = "templateId", keyColumn = "template_id")
    int insertTemplate(SysPrintTemplate template);

    /**
     * overwrite=true 时只更新模板内容与纸型，<b>不动 status / is_default</b>
     *（用户可能已经把内置模板改成自定义状态，覆盖内容不应把状态打回草稿或抢走默认标记）。
     */
    @Update("UPDATE sys_print_template SET "
            + "template_json = CAST(#{templateJson} AS jsonb), "
            + "paper_size = #{paperSize}, paper_width = #{paperWidth}, paper_height = #{paperHeight}, "
            + "margin_top = #{marginTop}, margin_bottom = #{marginBottom}, "
            + "margin_left = #{marginLeft}, margin_right = #{marginRight}, "
            + "updated_at = NOW(), version = version + 1 "
            + "WHERE template_id = #{templateId} AND tenant_id = #{tenantId} AND deleted = 0")
    int updateTemplateContent(SysPrintTemplate template);

    /** 把模板标记为该 page + scene 的默认模板 */
    @Update("UPDATE sys_print_template SET is_default = TRUE, updated_at = NOW() "
            + "WHERE template_id = #{templateId} AND tenant_id = #{tenantId} AND deleted = 0")
    int markDefault(@Param("tenantId") Long tenantId, @Param("templateId") Long templateId);
}
