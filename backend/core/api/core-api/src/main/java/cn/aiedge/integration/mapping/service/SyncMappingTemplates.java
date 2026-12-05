package cn.aiedge.integration.mapping.service;

import cn.aiedge.integration.mapping.entity.SyncMappingRow;

import java.util.ArrayList;
import java.util.List;

/**
 * v2 映射方案的**预置模板**（按单据类型）。
 *
 * <p><b>为什么这里有一份模板数据、而不是复用旧 Service</b>：
 * 旧模板方法 {@code SyncFieldMappingServiceImpl#getTemplateForBillType} 是 private，
 * 且旧实现返回的是「直接落旧配置（{@code source_config_id}）的实体」。v2 的模板要落到
 * **方案草稿**并带上 {@code scope} / {@code transformConfig} 结构。
 * 为了让旧接口行为完全不变（不把它改成 public、不动它的落库路径），这里保留一份
 * 数据镜像，并按 v2 结构（明细行标 {@code scope=DETAIL}、转换配置走结构化 jsonb）表达。</p>
 *
 * <p>⚠️ 两份模板不是「各改各的」：单据类型与目标列的取值口径必须与旧模板一致
 * （旧模板是线上正在用的映射，改了会让初始化出来的草稿和现状对不上）。
 * 差异只在**表达方式**：v2 多了 {@code scope} 与 {@code transformConfig}，
 * 旧字符串 {@code transformRule} 仅作为兼容副本保留。</p>
 */
public final class SyncMappingTemplates {

    private SyncMappingTemplates() {
    }

    /** 支持的模板单据类型（供前端下拉；未知类型返回空列表） */
    public static List<String> supportedBillTypes() {
        return List.of("601", "604", "504", "801", "101", "102", "103", "201", "202", "203",
                "301", "302", "303", "304");
    }

    /**
     * 返回该单据类型的模板行（未落库，{@code profileId} / {@code tenantId} 由调用方补）。
     *
     * <p>未知单据类型返回<b>空列表</b>（调用方据此报「没有预置模板」），不抛异常。</p>
     */
    public static List<SyncMappingRow> forBillType(String billType) {
        if (billType == null) {
            return List.of();
        }
        return switch (billType) {
            case "601" -> customerTemplate();
            case "604" -> supplierTemplate();
            case "504" -> productTemplate();
            case "801" -> inventoryTemplate();
            case "101", "102", "103" -> salesTemplate(billType);
            case "201", "202", "203" -> purchaseTemplate(billType);
            case "301", "302", "303", "304" -> financeTemplate(billType);
            default -> List.of();
        };
    }

    // ══════════════════════════ 模板定义 ══════════════════════════

    /** 客户（601）：外部客户 → 本地 Party（partyType=1） */
    private static List<SyncMappingRow> customerTemplate() {
        TemplateBuilder b = new TemplateBuilder();
        b.header("customer_code", "客户编码", "partyCode", "往来单位编码", "direct", true);
        b.header("customer_name", "客户名称", "partyName", "往来单位名称", "direct", true);
        b.header("short_name", "简称", "shortName", "简称", "direct", false);
        b.header("contact_person", "联系人", "contact", "联系人", "direct", false);
        b.header("phone", "电话", "phone", "联系电话", "direct", false);
        b.header("address", "地址", "address", "地址", "direct", false);
        // 结算方式：字典优先，内联映射作兼容副本（与旧模板 {"现金":0,"挂账":1} 同值）
        b.enumHeader("settlement_type", "结算方式", "settlementType", "结算方式",
                "{\"现金\":0,\"挂账\":1}", "settlement_type");
        b.header("remark", "备注", "remark", "备注", "direct", false);
        // 固定值：往来类型=客户(1)
        b.constant("partyType", "往来类型", "1", true);
        return b.build();
    }

    /** 供应商（604） */
    private static List<SyncMappingRow> supplierTemplate() {
        TemplateBuilder b = new TemplateBuilder();
        b.header("supplier_code", "供应商编码", "partyCode", "往来单位编码", "direct", true);
        b.header("supplier_name", "供应商名称", "partyName", "往来单位名称", "direct", true);
        b.header("short_name", "简称", "shortName", "简称", "direct", false);
        b.header("contact_person", "联系人", "contact", "联系人", "direct", false);
        b.header("phone", "电话", "phone", "联系电话", "direct", false);
        b.header("address", "地址", "address", "地址", "direct", false);
        b.header("remark", "备注", "remark", "备注", "direct", false);
        // 固定值：往来类型=供应商(2)
        b.constant("partyType", "往来类型", "2", true);
        return b.build();
    }

    /** 商品（504） */
    private static List<SyncMappingRow> productTemplate() {
        TemplateBuilder b = new TemplateBuilder();
        b.header("product_code", "商品编码", "productCode", "商品编码", "direct", true);
        b.header("product_name", "商品名称", "productName", "商品名称", "direct", true);
        b.header("barcode", "条码", "barcode", "条码", "direct", false);
        b.header("unit", "单位", "unit", "单位", "direct", false);
        b.header("category", "分类", "categoryName", "商品分类", "direct", false);
        b.header("cost_price", "成本价", "costPrice", "成本价", "direct", false);
        b.header("sale_price", "零售价", "salePrice", "零售价", "direct", false);
        b.header("spec", "规格", "spec", "规格", "direct", false);
        return b.build();
    }

    /** 库存（801） */
    private static List<SyncMappingRow> inventoryTemplate() {
        TemplateBuilder b = new TemplateBuilder();
        b.header("product_code", "商品编码", "productCode", "商品编码", "direct", true);
        b.header("warehouse_code", "仓库编码", "warehouseCode", "仓库编码", "direct", true);
        b.header("quantity", "库存数量", "quantity", "库存数量", "direct", true);
        b.header("batch_no", "批次号", "batchNo", "批次号", "direct", false);
        b.header("production_date", "生产日期", "productionDate", "生产日期", "direct", false);
        return b.build();
    }

    /** 销售类（101 订单 / 102 出库 / 103 退货）：头 + 商品明细 */
    private static List<SyncMappingRow> salesTemplate(String billType) {
        String billLabel = switch (billType) {
            case "101" -> "销售订单";
            case "102" -> "销售出库单";
            case "103" -> "销售退货单";
            default -> "销售单据";
        };
        TemplateBuilder b = new TemplateBuilder();
        b.header("bill_no", billLabel + "编号", "billNo", "单据编号", "direct", true);
        b.header("bill_date", "单据日期", "billDate", "单据日期", "direct", true);
        b.header("customer_code", "客户编码", "customerCode", "客户编码", "direct", true);
        b.header("customer_name", "客户名称", "customerName", "客户名称", "direct", false);
        b.header("warehouse_code", "仓库编码", "warehouseCode", "仓库编码", "direct", false);
        b.header("remark", "备注", "remark", "备注", "direct", false);
        // 商品行（明细）：源侧 getfulldata 的 body 行字段
        b.detail("gcode", "明细.商品编码", "productCode", "商品编码", "direct", true);
        b.detail("gfullname", "明细.商品名称", "productName", "商品名称", "direct", false);
        b.detail("qty", "明细.数量", "quantity", "数量", "direct", true);
        b.detail("price", "明细.单价", "unitPrice", "单价", "direct", false);
        b.detail("totalmoney", "明细.金额", "amount", "金额", "direct", false);
        return b.build();
    }

    /** 采购类（201 订单 / 202 入库 / 203 退货）：头 + 商品明细 */
    private static List<SyncMappingRow> purchaseTemplate(String billType) {
        String billLabel = switch (billType) {
            case "201" -> "采购订单";
            case "202" -> "采购入库单";
            case "203" -> "采购退货单";
            default -> "采购单据";
        };
        TemplateBuilder b = new TemplateBuilder();
        b.header("bill_no", billLabel + "编号", "billNo", "单据编号", "direct", true);
        b.header("bill_date", "单据日期", "billDate", "单据日期", "direct", true);
        b.header("supplier_code", "供应商编码", "supplierCode", "供应商编码", "direct", true);
        b.header("supplier_name", "供应商名称", "supplierName", "供应商名称", "direct", false);
        b.header("warehouse_code", "仓库编码", "warehouseCode", "仓库编码", "direct", false);
        b.header("remark", "备注", "remark", "备注", "direct", false);
        b.detail("gcode", "明细.商品编码", "productCode", "商品编码", "direct", true);
        b.detail("gfullname", "明细.商品名称", "productName", "商品名称", "direct", false);
        b.detail("qty", "明细.数量", "quantity", "数量", "direct", true);
        b.detail("price", "明细.单价", "unitPrice", "单价", "direct", false);
        b.detail("totalmoney", "明细.金额", "amount", "金额", "direct", false);
        return b.build();
    }

    /** 财务类（301 应收 / 302 应付 / 303 收款 / 304 付款） */
    private static List<SyncMappingRow> financeTemplate(String billType) {
        String billLabel = switch (billType) {
            case "301" -> "应收账款";
            case "302" -> "应付账款";
            case "303" -> "收款单";
            case "304" -> "付款单";
            default -> "财务单据";
        };
        TemplateBuilder b = new TemplateBuilder();
        b.header("bill_no", billLabel + "编号", "billNo", "单据编号", "direct", true);
        b.header("bill_date", "单据日期", "billDate", "单据日期", "direct", true);
        b.header("party_code", "往来单位编码", "partyCode", "往来单位编码", "direct", true);
        b.header("party_name", "往来单位名称", "partyName", "往来单位名称", "direct", false);
        b.header("amount", "金额", "amount", "金额", "direct", true);
        b.header("balance", "余额", "balance", "余额", "direct", false);
        b.enumHeader("settlement_type", "结算方式", "settlementType", "结算方式",
                "{\"现金\":0,\"挂账\":1}", "settlement_type");
        b.header("remark", "备注", "remark", "备注", "direct", false);
        return b.build();
    }

    // ══════════════════════════ 构造辅助 ══════════════════════════

    /** 简洁构造模板行（避免 20 处 new + 8 个 setter 的样板） */
    private static final class TemplateBuilder {

        private final List<SyncMappingRow> rows = new ArrayList<>();

        void header(String src, String srcLabel, String target, String targetLabel,
                    String transformType, boolean required) {
            rows.add(row("HEADER", src, srcLabel, target, targetLabel, transformType, required));
        }

        void detail(String src, String srcLabel, String target, String targetLabel,
                    String transformType, boolean required) {
            rows.add(row("DETAIL", src, srcLabel, target, targetLabel, transformType, required));
        }

        /** 枚举型表头字段：内联 mapping + 字典编码双写 */
        void enumHeader(String src, String srcLabel, String target, String targetLabel,
                        String legacyRule, String valueMapCode) {
            SyncMappingRow row = row("HEADER", src, srcLabel, target, targetLabel, "enum", false);
            row.setTransformRule(legacyRule);
            row.setValueMapCode(valueMapCode);
            java.util.Map<String, Object> mapping = TransformEngine.parseJsonObject(legacyRule);
            java.util.Map<String, Object> cfg = new java.util.LinkedHashMap<>();
            if (mapping != null) {
                cfg.put("mapping", mapping);
            }
            cfg.put("valueMapCode", valueMapCode);
            row.setTransformConfig(cfg);
            rows.add(row);
        }

        /** 固定值列（如 partyType=1）：没有源字段，只有默认值 */
        void constant(String target, String targetLabel, String value, boolean required) {
            SyncMappingRow row = row("HEADER", "", "", target, targetLabel, "default", required);
            row.setDefaultValue(value);
            java.util.Map<String, Object> cfg = new java.util.LinkedHashMap<>();
            cfg.put("value", value);
            row.setTransformConfig(cfg);
            rows.add(row);
        }

        private SyncMappingRow row(String scope, String src, String srcLabel, String target,
                                   String targetLabel, String transformType, boolean required) {
            return new SyncMappingRow()
                    .setScope(scope)
                    .setSourceField(src)
                    .setSourceLabel(srcLabel)
                    .setTargetField(target)
                    .setTargetLabel(targetLabel)
                    .setTransformType(transformType)
                    .setRequired(required)
                    .setStatus(1)
                    .setSortOrder(rows.size());
        }

        List<SyncMappingRow> build() {
            return rows;
        }
    }
}
