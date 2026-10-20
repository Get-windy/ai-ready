package cn.aiedge.erp.printing.mapper;

import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;

/**
 * sys_print_template 的 JSONB 写入通道。
 *
 * <p>为什么不用 BaseMapper.insert：{@code template_json} 是 PostgreSQL jsonb 列，
 * JDBC 默认以 varchar 发送字符串参数，PG 会报
 * 「column "template_json" is of type jsonb but expression is of type character varying」。
 * 本仓未开 {@code stringtype=unspecified}，因此显式 {@code CAST(#{templateJson} AS jsonb)}。</p>
 *
 * <p>只服务本模块的导入落库；模板管理页的既有写入路径保持不动。</p>
 */
@Mapper
public interface PrintTemplateJsonMapper {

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
}
