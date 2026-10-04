package cn.aiedge.wms.pick.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.event.SaleOrderReadyForPickEvent;
import cn.aiedge.wms.entity.WmsPickTask;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Set;

/**
 * 销售订单「审批通过 → 可拣货」→ WMS 建拣货任务（待办 #33，wms 侧消费）。
 *
 * <h3>主通道 / 兜底通道</h3>
 * <p>ERP 销售订单审批通过后，本监听器是建拣货任务的<b>主通道</b>：ERP 在
 * {@code SaleOrderServiceImpl.approve} 状态写入之后直接发布 {@link SaleOrderReadyForPickEvent}，
 * 载荷自带「订单头快照 + 可拣行」，此处同步消费即可。</p>
 * <p>{@code POST /api/wms/erp/sale-order} 退居<b>兜底/重放/外部系统入口</b>：用于事件漏建时人工补推、
 * 机器对机器下达、以及非本进程的外部系统接入。两通道最终都落到
 * {@link PickService#createTasksFromBriefs} 这唯一建单实现，幂等（同一 {@code sourceOrderId}
 * 已有未结束任务则跳过）保证重放不会重复建单。</p>
 *
 * <h3>模块门控</h3>
 * <p>仅当租户开通 {@code wms} 时消费（与 {@code SaleOutboundReleasedListener#usesWmsLedger} 同口径）：
 * 未开通 WMS 的租户没有库位账、也没有拣货作业界面，建单只会凭空产生行。</p>
 *
 * <h3>隔离与失败方向</h3>
 * <ul>
 *   <li>事务隔离在 {@link PickService#createTasksFromBriefs}（{@code REQUIRES_NEW}）：ERP 审批与 WMS 建单
 *       分属两个事务。若共用同一事务，WMS 侧失败会把 ERP 事务标记为 rollback-only，即便这里 catch
 *       也救不回 → 审批必失败。独立事务后，WMS 失败只回滚它自己。</li>
 *   <li>失败只记 ERROR、<b>绝不抛</b>：WMS 是可选下游，不能让它的问题阻断 ERP 审批。
 *       漏建的拣货任务可由 {@code POST /api/wms/erp/sale-order} 兜底补建。</li>
 * </ul>
 *
 * <h3>为什么是 {@code AFTER_COMMIT} 而不是普通 {@code @EventListener}</h3>
 * <p>前提是「<b>订单已落库之后</b>」才建 WMS 作业。普通 {@code @EventListener} 在发布点同步执行，
 * 此时 {@code approve} 的外层事务**尚未提交**：若该事务随后失败回滚，WMS 侧（独立事务）已提交的
 * 拣货任务就成了「WMS 有单、ERP 未生效」的孤儿。改在事务提交后触发，孤儿窗口从结构上消失。</p>
 * <p>{@code fallbackExecution = true}：发布点无事务时立即执行（与 {@code ApprovalCallbackDispatcher} 的
 * 同名注解同口径）；工作流异步回调路径下 {@code approve} 自带事务，故按提交后触发。</p>
 *
 * <p><b>不用 {@code @Async}</b>：必须与发布方同线程（审批调用链），否则取不到 dispatcher 设置的临时租户上下文，
 * WMS 写入的 {@code tenant_id} 会落错（详见 {@link #usesWmsLedger}）。{@code AFTER_COMMIT} 仍在
 * <b>同一线程</b>的提交回调里执行，临时租户 ThreadLocal 与会话都还在。</p>
 *
 * @see cn.aiedge.common.event.SaleOrderReadyForPickEvent
 */
@Slf4j
@Component
public class SaleOrderReadyForPickListener {

    /** 决定是否启用 WMS 的模块码（与 V11.600.0 拆出的模块一致）。 */
    static final String WMS_MODULE = "wms";

    private final PickService pickService;
    private final ModuleEntitlementResolver entitlementResolver;
    private final SecurityContext securityContext;

    public SaleOrderReadyForPickListener(PickService pickService,
                                         ModuleEntitlementResolver entitlementResolver,
                                         SecurityContext securityContext) {
        this.pickService = pickService;
        this.entitlementResolver = entitlementResolver;
        this.securityContext = securityContext;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSaleOrderReadyForPick(SaleOrderReadyForPickEvent e) {
        if (e == null || e.getBrief() == null || e.getBrief().id() == null) {
            log.warn("可拣货事件缺少订单摘要，跳过 WMS 建拣货任务");
            return;
        }
        if (!usesWmsLedger()) {
            return;
        }
        String orderNo = e.getBrief().orderNo();
        try {
            List<WmsPickTask> created = pickService.createTasksFromBriefs(List.of(e.getBrief()));
            if (created.isEmpty()) {
                // 状态不允许/无可拣明细/已有未结束任务：如实记录，不算失败。
                log.info("销售订单审批通过事件：未创建拣货任务（无可拣明细或已存在未结束任务）: orderId={}, orderNo={}",
                        e.getBrief().id(), orderNo);
            } else {
                log.info("销售订单审批通过事件已建拣货任务: orderId={}, orderNo={}, taskNos={}",
                        e.getBrief().id(), orderNo,
                        created.stream().map(WmsPickTask::getTaskNo).toList());
            }
        } catch (Exception ex) {
            // WMS 是可选的写入下游：失败只记 ERROR，绝不回滚 ERP 审批（独立事务保证隔离）。
            log.error("销售订单[{}]审批通过下推 WMS 拣货任务失败（ERP 审批不受影响，可经 "
                    + "POST /api/wms/erp/sale-order 兜底补建）: orderId={}",
                    orderNo, e.getBrief().id(), ex);
        }
    }

    /**
     * 本租户是否用 WMS。取不到租户、或读开通记录失败时判 false（不建单）。
     * 与 {@code SaleOutboundReleasedListener#usesWmsLedger()} / {@code StockAbsoluteSetListener} 同口径。
     *
     * <p><b>为什么同线程能取到租户</b>：工作流异步回调经 {@code ApprovalCallbackDispatcher.dispatch} 时，
     * 会先把实例租户写入 {@code MyBatisPlusConfig} 的临时租户 ThreadLocal（finally 再清理），
     * 而 {@code approve}（含本监听器）在其 try 块内同步执行，故 {@link SecurityContext#getCurrentTenantId()}
     * 第一优先级即命中该临时租户；HTTP 同步审批路径则命中 Sa-Token 会话。两条路径均非 null。</p>
     */
    private boolean usesWmsLedger() {
        Long tenantId = securityContext.getCurrentTenantId();
        if (tenantId == null) {
            log.warn("可拣货事件：当前上下文取不到租户，跳过 WMS 建拣货任务。");
            return false;
        }
        try {
            Set<String> valid = entitlementResolver.tenantModuleCodes(tenantId);
            return entitlementResolver.isModuleOpen(valid, WMS_MODULE);
        } catch (Exception ex) {
            log.error("可拣货事件：读取租户[{}]模块开通记录失败，跳过 WMS 建拣货任务。", tenantId, ex);
            return false;
        }
    }
}
