package cn.aiedge.erp.printing.dto.v2;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 模板导入/导出的交换对象。
 *
 * <p>刻意不含 templateId / tenantId / status：导入方不需要也不应该指定主键与归属，
 * 目标租户由服务端会话决定；新导入模板一律为 DRAFT。</p>
 *
 * <p>templateJson 用 {@link JsonNode}：导出时原样输出为 JSON 对象，
 * 导入时既接受 JSON 对象，也兼容「被转义成字符串」的 JSON。</p>
 */
@Data
public class PrintTemplateExchangeItem {

    private String pageCode;

    private String scene;

    private String templateMode;

    private String templateName;

    private JsonNode templateJson;

    private String paperSize;

    private BigDecimal paperWidth;

    private BigDecimal paperHeight;

    private BigDecimal marginTop;

    private BigDecimal marginBottom;

    private BigDecimal marginLeft;

    private BigDecimal marginRight;

    private Boolean isDefault;
}
