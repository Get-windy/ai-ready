package cn.aiedge.wms.controller;

import cn.aiedge.wms.entity.WmsCheckResult;
import cn.aiedge.wms.entity.WmsMoveDetail;
import cn.aiedge.wms.entity.WmsPickDetail;
import cn.aiedge.wms.entity.WmsPutawayDetail;
import cn.aiedge.wms.entity.WmsReceiptDetail;
import cn.aiedge.wms.entity.WmsShipDetail;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PDA 作业明细的统一对外视图。
 *
 * <p>PDA 各页面只认 {@code id/productName/productCode/quantity/location/status}
 * 这几个通用字段，而各作业实体的字段名并不一致（收货/拣货/发货叫
 * {@code expectedQuantity}，上架/移库叫 {@code quantity}，货位统一叫
 * {@code locationCode}）。这里统一在这里转换，避免每个控制器各写一份映射。</p>
 *
 * <p>只输出非空字段：PDA 网络环境差，空值一并下发只会把载荷撑大。</p>
 */
final class PdaItemViews {

    private PdaItemViews() {
    }

    static List<Map<String, Object>> receipt(List<WmsReceiptDetail> rows) {
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (WmsReceiptDetail d : rows) {
            Map<String, Object> m = base(d.getId(), d.getLineNo(), d.getProductId(), d.getProductCode(),
                    d.getProductName(), d.getProductSpec(), d.getProductUnit(), d.getBatchNo(), d.getStatus(), d.getRemark());
            put(m, "quantity", d.getExpectedQuantity());
            put(m, "expectedQuantity", d.getExpectedQuantity());
            put(m, "receivedQuantity", d.getReceivedQuantity());
            put(m, "brokenQuantity", d.getBrokenQuantity());
            put(m, "putawayQuantity", d.getPutawayQuantity());
            put(m, "locationId", d.getLocationId());
            put(m, "locationCode", d.getLocationCode());
            put(m, "location", d.getLocationCode());
            list.add(m);
        }
        return list;
    }

    static List<Map<String, Object>> putaway(List<WmsPutawayDetail> rows) {
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (WmsPutawayDetail d : rows) {
            Map<String, Object> m = base(d.getId(), d.getLineNo(), d.getProductId(), d.getProductCode(),
                    d.getProductName(), d.getProductSpec(), d.getProductUnit(), d.getBatchNo(), d.getStatus(), d.getRemark());
            put(m, "quantity", d.getQuantity());
            put(m, "fromLocationId", d.getFromLocationId());
            put(m, "fromLocationCode", d.getFromLocationCode());
            put(m, "toLocationId", d.getToLocationId());
            put(m, "toLocationCode", d.getToLocationCode());
            put(m, "location", d.getToLocationCode());
            list.add(m);
        }
        return list;
    }

    static List<Map<String, Object>> pick(List<WmsPickDetail> rows) {
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (WmsPickDetail d : rows) {
            list.add(pickItem(d));
        }
        return list;
    }

    static Map<String, Object> pickItem(WmsPickDetail d) {
        Map<String, Object> m = base(d.getId(), d.getLineNo(), d.getProductId(), d.getProductCode(),
                d.getProductName(), d.getProductSpec(), d.getProductUnit(), d.getBatchNo(), d.getStatus(), d.getRemark());
        put(m, "quantity", d.getExpectedQuantity());
        put(m, "expectedQuantity", d.getExpectedQuantity());
        put(m, "pickedQuantity", d.getPickedQuantity());
        put(m, "shortageQuantity", d.getShortageQuantity());
        put(m, "locationId", d.getLocationId());
        put(m, "locationCode", d.getLocationCode());
        put(m, "location", d.getLocationCode());
        put(m, "serialNo", d.getSerialNo());
        return m;
    }

    static List<Map<String, Object>> move(List<WmsMoveDetail> rows) {
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (WmsMoveDetail d : rows) {
            Map<String, Object> m = base(d.getId(), d.getLineNo(), d.getProductId(), d.getProductCode(),
                    d.getProductName(), d.getProductSpec(), d.getProductUnit(), d.getBatchNo(), d.getStatus(), d.getRemark());
            put(m, "quantity", d.getQuantity());
            put(m, "fromLocationId", d.getFromLocationId());
            put(m, "fromLocationCode", d.getFromLocationCode());
            put(m, "toLocationId", d.getToLocationId());
            put(m, "toLocationCode", d.getToLocationCode());
            put(m, "location", d.getFromLocationCode());
            put(m, "serialNo", d.getSerialNo());
            list.add(m);
        }
        return list;
    }

    static List<Map<String, Object>> ship(List<WmsShipDetail> rows) {
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (WmsShipDetail d : rows) {
            Map<String, Object> m = base(d.getId(), d.getLineNo(), d.getProductId(), d.getProductCode(),
                    d.getProductName(), d.getProductSpec(), d.getProductUnit(), d.getBatchNo(), d.getStatus(), d.getRemark());
            put(m, "quantity", d.getExpectedQuantity());
            put(m, "expectedQuantity", d.getExpectedQuantity());
            put(m, "scannedQuantity", d.getScannedQuantity());
            put(m, "confirmedQuantity", d.getConfirmedQuantity());
            put(m, "locationId", d.getLocationId());
            put(m, "locationCode", d.getLocationCode());
            put(m, "location", d.getLocationCode());
            put(m, "serialNo", d.getSerialNo());
            list.add(m);
        }
        return list;
    }

    static List<Map<String, Object>> check(List<WmsCheckResult> rows) {
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (WmsCheckResult d : rows) {
            // 盘点结果的"状态"字段是 checkStatus（0待盘/1已盘/2已确认/3已调整），
            // 对外仍用通用字段名 status，PDA 无需感知内部命名。
            Map<String, Object> m = base(d.getId(), d.getLineNo(), d.getProductId(), d.getProductCode(),
                    d.getProductName(), d.getProductSpec(), d.getProductUnit(), d.getBatchNo(),
                    d.getCheckStatus(), d.getRemark());
            put(m, "locationId", d.getLocationId());
            put(m, "locationCode", d.getLocationCode());
            put(m, "location", d.getLocationCode());
            put(m, "bookQuantity", d.getBookQuantity());
            // 盘点页沿用「条码 / 系统数量」的叫法，这里给别名，避免页面再改字段
            put(m, "barcode", d.getProductCode());
            put(m, "systemQuantity", d.getBookQuantity());
            put(m, "actualQuantity", d.getActualQuantity());
            put(m, "diffQuantity", d.getDiffQuantity());
            put(m, "diffType", d.getDiffType());
            put(m, "unitCost", d.getUnitCost());
            list.add(m);
        }
        return list;
    }

    private static Map<String, Object> base(Long id, Integer lineNo, Long productId, String productCode,
                                            String productName, String productSpec, String productUnit,
                                            String batchNo, Integer status, String remark) {
        Map<String, Object> m = new LinkedHashMap<>();
        put(m, "id", id);
        put(m, "lineNo", lineNo);
        put(m, "productId", productId);
        put(m, "productCode", productCode);
        put(m, "productName", productName);
        put(m, "productSpec", productSpec);
        put(m, "productUnit", productUnit);
        put(m, "batchNo", batchNo);
        put(m, "status", status);
        put(m, "remark", remark);
        return m;
    }

    private static void put(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value);
        }
    }
}
