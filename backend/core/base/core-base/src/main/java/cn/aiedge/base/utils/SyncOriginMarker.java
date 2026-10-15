package cn.aiedge.base.utils;

/**
 * 判断一条单据是不是**外链同步**进来的（读 {@code ext_info} 里的 {@code _source} 标记）。
 *
 * <p>标记由同步引擎写在业务表的 `ext_info` 列里，形如：</p>
 * <pre>{"_source": {"system": "ql361", "billType": "604", "label": "ql361销售订单"}, ...}</pre>
 * <p>（见 {@code sync-engine/adapters/targets/ai_ready/adapter.py} 的 `_attach_ext_info`）</p>
 *
 * <h3>为什么要判它</h3>
 * 源平台的单据可能是「审核中」—— 那种单据同步进来是**只读镜像**：审批在源平台完成，
 * 本系统**不得再走一遍审批**。否则同一张单两边各审一次，结论还可能相反。
 *
 * <p>用户口径（2026-10-15）：「源单审核中的单据只读，下次同步继续拉取状态，
 * 源单审批过账以后我们再落库」。</p>
 *
 * <h3>两处刻意的实现取舍</h3>
 * <ol>
 *   <li><b>用字符串包含判断，不引 JSON 解析</b>：本类必须放在 {@code core-base} ——
 *       `erp-sales` / `erp-purchase` 依赖它，却不依赖 `core-api`（放在 `core-api` 会
 *       编译不过）。而 `core-base` 不保证有 Jackson。`ext_info` 的结构由同步引擎**单方写入**、
 *       格式固定，包含判断足够可靠；仓内已有同款先例（`MallPaymentServiceImpl` 判
 *       `extInfo.originalMallStatus` 就是这么做的）。</li>
 *   <li><b>拿不到 extInfo 一律当"不是同步单"</b>：宁可漏拦（下次能补），不可误拦 ——
 *       把本系统自己录的单也挡在审批之外，用户会直接当成功能坏了，且极难定位。</li>
 * </ol>
 */
public final class SyncOriginMarker {

    /** 同步引擎写入的来源标记键（`ext_info` 里的一级键） */
    private static final String SOURCE_KEY = "\"_source\"";

    private SyncOriginMarker() {
    }

    /** 这条单据是不是外链同步来的 */
    public static boolean isFromSync(String extInfo) {
        return extInfo != null && !extInfo.isEmpty() && extInfo.contains(SOURCE_KEY);
    }

    /** 人类可读的来源名（如 {@code ql361销售订单}）；不是同步单或取不到时返回 null */
    public static String sourceLabel(String extInfo) {
        return extract(extInfo, "\"label\"");
    }

    /** 来源系统标识（如 {@code ql361}）；不是同步单或取不到时返回 null */
    public static String sourceSystem(String extInfo) {
        return extract(extInfo, "\"system\"");
    }

    /**
     * 从 {@code _source} 节点里抠一个字符串字段的值。
     *
     * <p>只在 `_source` 之后找，避免命中 `ext_info` 里别的同名键。找不到/格式不对返回 null。</p>
     */
    private static String extract(String extInfo, String fieldKey) {
        if (!isFromSync(extInfo)) {
            return null;
        }
        int srcIdx = extInfo.indexOf(SOURCE_KEY);
        int keyIdx = extInfo.indexOf(fieldKey, srcIdx);
        if (keyIdx < 0) {
            return null;
        }
        int colon = extInfo.indexOf(':', keyIdx);
        if (colon < 0) {
            return null;
        }
        int start = extInfo.indexOf('"', colon + 1);
        if (start < 0) {
            return null;
        }
        int end = extInfo.indexOf('"', start + 1);
        if (end < 0) {
            return null;
        }
        return extInfo.substring(start + 1, end);
    }
}
