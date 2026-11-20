package cn.aiedge.erp.printing.service;

import cn.aiedge.erp.printing.engine.ExpressionEvaluator;
import cn.aiedge.erp.printing.engine.FormatEngineImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 销售订单内置模板（pageCode=sale）的回归测试。
 *
 * <p>真实踩过的坑：种子里的 pageCode=sale 模板是「列表模板」——明细取 {@code records}
 * 而数据装配器给的是 {@code items}，表头也没有联系人/电话/地址，表尾没有签字栏与欠款/本单金额，
 * 打出来跟业务要求的销售单据完全对不上。这里按装配器的真实字段渲染一遍，把这些区块钉住。</p>
 */
@DisplayName("销售订单内置模板")
class SaleOrderBuiltinTemplateTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("表头/明细/表尾按销售订单字段完整渲染")
    void testSaleOrderTemplateRendersBusinessSections() throws Exception {
        PrintTemplateSeedCatalog catalog = new PrintTemplateSeedCatalog(objectMapper);
        PrintTemplateSeedCatalog.BuiltinSpec sale = catalog.getSpecs().stream()
                .filter(spec -> spec.pageCodes() != null && spec.pageCodes().contains("sale"))
                .findFirst()
                .orElseThrow();

        String dataJson = """
                {
                  "orderNo": "XS-20261119-001",
                  "orderDate": "2026-11-19",
                  "customerName": "测试客户",
                  "customerCode": "C001",
                  "customerLevel": "VIP",
                  "contactName": "张三",
                  "contactPhone": "13800000000",
                  "receiverName": "李四",
                  "receiverPhone": "13900000000",
                  "shippingAddress": "测试市测试路 1 号",
                  "deliveryMethod": "送货上门",
                  "settlementMethod": "月结",
                  "salesmanName": "王销售",
                  "deptName": "销售一部",
                  "warehouseName": "一号仓",
                  "customerRemark": "客户备注内容",
                  "remark": "单据备注内容",
                  "buyerRemark": "买家备注内容",
                  "prevDebt": 800.00,
                  "billAmount": 2500.00,
                  "productAmount": 2600.00,
                  "discountAmount": 100.00,
                  "totalQuantity": 3,
                  "totalAmount": 2500.00,
                  "totalAmountWithTax": 2500.00,
                  "receivedAmount": 0,
                  "submitterName": "赵负责",
                  "auditorName": "钱审核",
                  "driverName": "孙配送",
                  "items": [
                    {
                      "lineNo": 1,
                      "productCode": "P001",
                      "productName": "测试商品",
                      "specification": "500g/袋",
                      "unit": "袋",
                      "quantity": 2,
                      "unitPrice": 1000.00,
                      "productionDate": "2026-01-15",
                      "shelfLife": "12个月",
                      "amount": 2000.00,
                      "giftLabel": "赠品",
                      "remark": "明细备注"
                    }
                  ]
                }
                """;

        FormatEngineImpl engine = new FormatEngineImpl(new ExpressionEvaluator(), objectMapper);
        String html = engine.renderToHtml(objectMapper.writeValueAsString(sale.templateJson()), dataJson);

        // 表头：客户信息与地址电话都必须有标签和数据
        assertTrue(html.contains("客户名称"), "缺少客户名称");
        assertTrue(html.contains("测试客户"), "客户名称未渲染");
        assertTrue(html.contains("联系人"), "缺少联系人");
        assertTrue(html.contains("张三"), "联系人未渲染");
        assertTrue(html.contains("联系电话"), "缺少联系电话");
        assertTrue(html.contains("13800000000"), "联系电话未渲染");
        assertTrue(html.contains("收货地址"), "缺少收货地址");
        assertTrue(html.contains("测试市测试路 1 号"), "收货地址未渲染");

        // 明细：商品、数量、单价、生产日期、保质期、金额、赠送、备注
        assertTrue(html.contains("商品名称"), "缺少商品名称列");
        assertTrue(html.contains("测试商品"), "商品名称未渲染");
        assertTrue(html.contains("生产日期"), "缺少生产日期列");
        assertTrue(html.contains("2026-01-15"), "生产日期未渲染");
        assertTrue(html.contains("保质期"), "缺少保质期列");
        assertTrue(html.contains("12个月"), "保质期未渲染");
        assertTrue(html.contains("赠送"), "缺少赠送列");
        assertTrue(html.contains("赠品"), "赠送标记未渲染");
        assertTrue(html.contains("明细备注"), "明细备注未渲染");
        assertTrue(html.contains("合计"), "缺少合计行");

        // 表尾：此前欠款/本单金额/合计、四类签字人、买家备注
        assertTrue(html.contains("此前欠款"), "缺少此前欠款");
        assertTrue(html.contains("800.00"), "此前欠款未渲染");
        assertTrue(html.contains("本单金额"), "缺少本单金额");
        assertTrue(html.contains("合计金额"), "缺少合计金额");
        assertTrue(html.contains("经手人"), "缺少经手人");
        assertTrue(html.contains("王销售"), "经手人未渲染");
        assertTrue(html.contains("负责人"), "缺少负责人");
        assertTrue(html.contains("赵负责"), "负责人未渲染");
        assertTrue(html.contains("审核人"), "缺少审核人");
        assertTrue(html.contains("钱审核"), "审核人未渲染");
        assertTrue(html.contains("配送人"), "缺少配送人");
        assertTrue(html.contains("孙配送"), "配送人未渲染");
        assertTrue(html.contains("买家备注"), "缺少买家备注");
        assertTrue(html.contains("买家备注内容"), "买家备注未渲染");
        assertTrue(html.contains("客户签收"), "缺少客户签收栏");

        // 历史缺陷：页眉把占位符当纯文本打印
        assertFalse(html.contains("{{companyName}}"), "页眉不应再出现未替换的占位符");
    }
}
