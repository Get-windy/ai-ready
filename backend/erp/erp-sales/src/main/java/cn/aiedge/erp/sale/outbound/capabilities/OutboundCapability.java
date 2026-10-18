package cn.aiedge.erp.sale.outbound.capabilities;

import cn.aiedge.erp.sale.outbound.enums.OutboundStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 销售出库单的**能力表**：一个状态允许哪些操作，写在唯一一处。
 *
 * <h3>为什么要有它（对标 ql361 的 {@code getstatusforbilloperation}）</h3>
 *
 * <p>本轮全模块体检（{@code docs/audit-20260930}）最普遍的缺陷形态是
 * 「按钮可用性没有单一来源」：同一张单据的可操作性被写在三个地方 ——
 * 前端列表页的 {@code v-if}、前端表单页的 {@code lockWhen}、
 * 后端 Service 的 {@code if (status != X) throw}，三份各自演化，
 * 于是出现"按钮还在、点了报错"（出库单列表「审核」）与"按钮没了、接口还能调"（批量删除）两个方向的偏差。</p>
 *
 * <p>ql361 的做法是服务端给一个「当前单据可执行哪些操作」的集合（{@code getstatusforbilloperation} →
 * {@code can*} 布尔集合），前端按钮只读这个集合。<b>本类就是那集合在本仓的落点</b>，
 * 先用销售出库单做样板（见总览 §四 第 4 批）。</p>
 *
 * <h3>维护口径（重要）</h3>
 *
 * <p>动作名必须与 Service 里**真实存在的前置校验**一一对应，改状态机时**两处一起改**：
 * 本表漏了 ⇒ 前端少给一个能用的按钮；本表多了 ⇒ 前端给出点了必 400 的按钮。
 * 每个动作后面的注释就是对应 Service 方法的前置口径（行号会漂，故只写方法名）。</p>
 */
public final class OutboundCapability {

    private OutboundCapability() {
    }

    // ── 动作名（前端按这些 key 控制按钮显隐） ──────────────────────────
    public static final String VIEW = "view";
    public static final String UPDATE = "update";
    public static final String DELETE = "delete";
    public static final String SUBMIT = "submit";
    public static final String APPROVE = "approve";
    public static final String REJECT = "reject";
    public static final String START_PICKING = "startPicking";
    public static final String COMPLETE_PICKING = "completePicking";
    public static final String START_PACKING = "startPacking";
    public static final String COMPLETE_PACKING = "completePacking";
    public static final String SHIP = "ship";
    public static final String COMPLETE = "complete";
    public static final String CANCEL = "cancel";

    /** 全部动作（供前端一次性拿到白名单，避免拼错 key 时静默无按钮） */
    public static final List<String> ALL_ACTIONS = List.of(
            VIEW, UPDATE, DELETE, SUBMIT, APPROVE, REJECT, START_PICKING, COMPLETE_PICKING,
            START_PACKING, COMPLETE_PACKING, SHIP, COMPLETE, CANCEL);

    /**
     * 状态 → 允许的动作。**这是全系统关于"出库单能做什么"的唯一事实来源。**
     *
     * <p>取值依据：{@code SaleOutboundServiceImpl} 里各方法的前置校验
     * （update/submit/approve/reject/startPicking/completePicking/startPacking/
     * completePacking/ship/complete/deleteOutbound 的 {@code BusinessException} 文案）。</p>
     */
    private static final Map<Integer, Set<String>> ALLOWED = buildAllowed();

    private static Map<Integer, Set<String>> buildAllowed() {
        Map<Integer, Set<String>> m = new LinkedHashMap<>();
        // 任何状态都能看
        Set<String> base = new LinkedHashSet<>(Set.of(VIEW));

        Set<String> draft = new LinkedHashSet<>(base);
        draft.addAll(Set.of(UPDATE, DELETE, SUBMIT));
        m.put(OutboundStatus.DRAFT.getCode(), draft);

        Set<String> pendingApproval = new LinkedHashSet<>(base);
        pendingApproval.addAll(Set.of(APPROVE, REJECT));
        m.put(OutboundStatus.PENDING_APPROVAL.getCode(), pendingApproval);

        m.put(OutboundStatus.APPROVED.getCode(), with(base, START_PICKING));

        // 拣货/打包/发货：只允许"推进到下一状态"，不能改单头
        m.put(OutboundStatus.PICKING.getCode(), with(base, COMPLETE_PICKING));
        m.put(OutboundStatus.PICKED.getCode(), with(base, START_PACKING));
        m.put(OutboundStatus.PACKING.getCode(), with(base, COMPLETE_PACKING));
        m.put(OutboundStatus.PACKED.getCode(), with(base, SHIP));
        // 已发货是 complete() 的唯一合法前置（Service complete 要求 SHIPPED）——
        // 此前这里漏登记，导致状态 10 的单据在 UI 上永远没有「完成」按钮。
        m.put(OutboundStatus.SHIPPED.getCode(), with(base, COMPLETE));

        // 已完成：不能改单头，但 cancel() 仍受理（走红冲）。
        m.put(OutboundStatus.COMPLETED.getCode(), new LinkedHashSet<>(base));

        // 未在上面显式声明的中间态（待拣货 3 / 待打包 6 / 待发货 9）保守给「查看」，
        // 由 WMS 侧驱动流转（见 01-销售模块报告 §2.5）。
        for (OutboundStatus s : OutboundStatus.values()) {
            m.putIfAbsent(s.getCode(), new LinkedHashSet<>(base));
        }

        // 取消：「已取消(12)」与「已完成(11)」以外的状态受理。
        //   草稿/待审批/已审批 直接置取消；拣货~已打包 段库存尚未扣减，无需回滚；
        //   已发货回滚库存。
        //   · 已完成(11) 不能取消：它已发货并记账，取消等于红冲收入/成本，必须走退货/红字流程
        //     （2026-10-19 用户实报：已完成单据仍可点取消）。
        //   · 已取消(12) 必须无此动作：重复取消会重复回退源单履约数量、重复生成红冲凭证。
        for (Map.Entry<Integer, Set<String>> e : m.entrySet()) {
            if (!OutboundStatus.CANCELLED.getCode().equals(e.getKey())
                    && !OutboundStatus.COMPLETED.getCode().equals(e.getKey())) {
                e.getValue().add(CANCEL);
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
        Set<String> s = ALLOWED.get(status == null ? OutboundStatus.DRAFT.getCode() : status);
        return s == null ? Set.of(VIEW) : s;
    }

    /** 该状态下某动作是否可执行 */
    public static boolean can(Integer status, String action) {
        return allowedActions(status).contains(action);
    }

    /** 状态机全表（前端列表页一次拉取，按行状态本地判断，避免逐行请求） */
    public static Map<String, Object> statusMachine() {
        List<Map<String, Object>> statuses = new ArrayList<>();
        for (OutboundStatus s : OutboundStatus.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", s.getCode());
            row.put("label", s.getDesc());
            row.put("actions", new ArrayList<>(allowedActions(s.getCode())));
            statuses.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("billType", "sale_outbound");
        result.put("allActions", ALLOWED);
        result.put("statuses", statuses);
        result.put("unknownStatusActions", new ArrayList<>(Set.of(VIEW)));
        return result;
    }

    /** 某张单据当前的能力（单据详情/表单页用；列表页请用 {@link #statusMachine()}） */
    public static Map<String, Object> of(Integer status) {
        String desc = null;
        for (OutboundStatus s : OutboundStatus.values()) {
            if (s.getCode().equals(status)) {
                desc = s.getDesc();
                break;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        result.put("statusDesc", desc);
        result.put("actions", new ArrayList<>(allowedActions(status)));
        // 便于前端直接 v-if="caps.canUpdate" 的布尔视图
        Map<String, Boolean> caps = new LinkedHashMap<>();
        for (String action : ALL_ACTIONS) {
            caps.put("can" + Character.toUpperCase(action.charAt(0)) + action.substring(1), can(status, action));
        }
        result.put("caps", caps);
        return result;
    }
}
