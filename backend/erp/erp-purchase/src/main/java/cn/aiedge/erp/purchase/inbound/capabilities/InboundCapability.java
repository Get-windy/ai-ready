package cn.aiedge.erp.purchase.inbound.capabilities;

import cn.aiedge.erp.purchase.inbound.enums.InboundStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 采购入库单的**能力表**：一个状态允许哪些操作，写在唯一一处。
 *
 * <h3>为什么要有它</h3>
 *
 * <p>第二个落点（第一个是销售出库单 {@code OutboundCapability}）。本仓最普遍的缺陷形态是
 * 「按钮可用性没有单一来源」：同一张单据的可操作性被写在前端列表 {@code v-if}、
 * 前端表单 {@code lockWhen}、后端 Service 的 {@code if (status != X) throw} 三处，
 * 各自演化 ⇒ 出现"按钮还在、点了报错"与"按钮没了、接口还能调"两个方向的偏差。</p>
 *
 * <p>本类与销售出库单同构：服务端给一个「当前单据可执行哪些操作」的集合，
 * 前端按钮只读这个集合。两者的唯一差别是状态机本身（见 {@link #buildAllowed()}）。</p>
 *
 * <h3>维护口径（重要）</h3>
 *
 * <p>动作名必须与 {@code PurchaseInboundServiceImpl} 里**真实存在的前置校验**一一对应，
 * 改状态机时**两处一起改**：本表漏了 ⇒ 前端少给一个能用的按钮；本表多了 ⇒ 前端给出点了必 400 的按钮。
 * 每个动作后面的注释就是对应 Service 方法的前置口径（行号会漂，故只写方法名）。</p>
 */
public final class InboundCapability {

    private InboundCapability() {
    }

    // ── 动作名（前端按这些 key 控制按钮显隐） ──────────────────────────
    public static final String VIEW = "view";
    public static final String UPDATE = "update";
    public static final String DELETE = "delete";
    public static final String SUBMIT = "submit";
    public static final String APPROVE = "approve";
    public static final String REJECT = "reject";
    public static final String RECEIVE = "receive";
    public static final String QUALITY_CHECK = "qualityCheck";
    public static final String CONFIRM_WAREHOUSE = "confirmWarehouse";
    public static final String COMPLETE = "complete";
    public static final String CANCEL = "cancel";

    /** 全部动作（供前端一次性拿到白名单，避免拼错 key 时静默无按钮） */
    public static final List<String> ALL_ACTIONS = List.of(
            VIEW, UPDATE, DELETE, SUBMIT, APPROVE, REJECT, RECEIVE,
            QUALITY_CHECK, CONFIRM_WAREHOUSE, COMPLETE, CANCEL);

    /**
     * 状态 → 允许的动作。**这是全系统关于"采购入库单能做什么"的唯一事实来源。**
     *
     * <p>取值依据：{@code PurchaseInboundServiceImpl} 里各方法的前置校验
     * （updateInbound / submitForApproval / approve / reject / receive / qualityCheck /
     * confirmWarehouse / complete / cancel / 明细增删改 的校验文案）。</p>
     */
    private static final Map<Integer, Set<String>> ALLOWED = buildAllowed();

    private static Map<Integer, Set<String>> buildAllowed() {
        Map<Integer, Set<String>> m = new LinkedHashMap<>();
        // 任何状态都能看
        Set<String> base = new LinkedHashSet<>(Set.of(VIEW));

        // 草稿：可改 / 可删 / 可提交；明细的增删改也全部要求草稿（见 addItem/updateItem/deleteItem）
        Set<String> draft = new LinkedHashSet<>(base);
        draft.addAll(Set.of(UPDATE, DELETE, SUBMIT));
        m.put(InboundStatus.DRAFT.getCode(), draft);

        Set<String> pendingApproval = new LinkedHashSet<>(base);
        pendingApproval.addAll(Set.of(APPROVE, REJECT));
        m.put(InboundStatus.PENDING_APPROVAL.getCode(), pendingApproval);

        // 已审批 → 收货 → 质检 → 确认入库 → 完成：每一步都只有一个前进动作
        m.put(InboundStatus.APPROVED.getCode(), with(base, RECEIVE));
        m.put(InboundStatus.RECEIVED.getCode(), with(base, QUALITY_CHECK));
        m.put(InboundStatus.QUALITY_CHECKED.getCode(), with(base, CONFIRM_WAREHOUSE));
        m.put(InboundStatus.WAREHOUSE_CONFIRMED.getCode(), with(base, COMPLETE));

        // 枚举里存在但当前流程不经过的三个中间态（3 待收货 / 5 待质检 / 7 待入库）保守给「查看」，
        // 由后续流程改造决定给什么动作。
        for (InboundStatus s : InboundStatus.values()) {
            m.putIfAbsent(s.getCode(), new LinkedHashSet<>(base));
        }

        // 取消：Service cancel() 的口径是「非已完成(9) 且 状态 < 已入库(8)」——
        //   即 0~7 可取消；8（已入库，库存已过账）、9（已完成）、10（已取消）都不受理。
        for (InboundStatus s : InboundStatus.values()) {
            if (s.getCode() < InboundStatus.WAREHOUSE_CONFIRMED.getCode()) {
                m.get(s.getCode()).add(CANCEL);
            }
        }
        return Map.copyOf(m);
    }

    private static Set<String> with(Set<String> base, String... extra) {
        Set<String> s = new LinkedHashSet<>(base);
        s.addAll(List.of(extra));
        return s;
    }

    /** 该状态允许的动作集合（状态为空按草稿处理，与 Service 里 `getStatus()==null → 0` 的口径一致） */
    public static Set<String> allowedActions(Integer status) {
        Set<String> s = ALLOWED.get(status == null ? InboundStatus.DRAFT.getCode() : status);
        return s == null ? Set.of(VIEW) : s;
    }

    /** 该状态下某动作是否可执行 */
    public static boolean can(Integer status, String action) {
        return allowedActions(status).contains(action);
    }

    /** 状态机全表（前端列表页一次拉取，按行状态本地判断，避免逐行请求） */
    public static Map<String, Object> statusMachine() {
        List<Map<String, Object>> statuses = new ArrayList<>();
        for (InboundStatus s : InboundStatus.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", s.getCode());
            row.put("label", s.getDesc());
            row.put("actions", new ArrayList<>(allowedActions(s.getCode())));
            statuses.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("billType", "purchase_inbound");
        result.put("allActions", ALLOWED);
        result.put("statuses", statuses);
        result.put("unknownStatusActions", new ArrayList<>(Set.of(VIEW)));
        return result;
    }

    /** 某张单据当前的能力（单据详情/表单页用；列表页请用 {@link #statusMachine()}） */
    public static Map<String, Object> of(Integer status) {
        String desc = null;
        for (InboundStatus s : InboundStatus.values()) {
            if (s.getCode().equals(status)) {
                desc = s.getDesc();
                break;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        result.put("statusDesc", desc);
        result.put("actions", new ArrayList<>(allowedActions(status)));
        // 便于前端直接 v-if="caps.canApprove" 的布尔视图
        Map<String, Boolean> caps = new LinkedHashMap<>();
        for (String action : ALL_ACTIONS) {
            caps.put("can" + Character.toUpperCase(action.charAt(0)) + action.substring(1), can(status, action));
        }
        result.put("caps", caps);
        return result;
    }
}
