package cn.aiedge.dms.event.service;

import cn.aiedge.dms.event.entity.DmsEventOutbox;
import cn.aiedge.dms.event.mapper.DmsEventOutboxMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;

/**
 * 事件发件箱单条处理器
 *
 * <p><b>为什么单独抽一个 Bean：</b>发件箱的发送链路是「扫描 + 逐条处理」。
 * 如果把它写在一个方法里并挂 {@code @Transactional}，一条事件失败就会把同一批
 * 其他事件的状态更新一起回滚；如果在同一个 Bean 内部调用 {@code completeEvent()}
 * 这类带事务的方法，Spring AOP 代理不会生效（自调用），事务边界形同虚设。</p>
 *
 * <p>本类每个方法都用 {@link Propagation#REQUIRES_NEW}：调用方（调度线程、控制器）
 * 没有事务，或即便将来带了事务，单条事件的状态变更也总是落在自己独立的事务里，
 * 彼此互不影响。</p>
 *
 * @author AI-Ready Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EventOutboxProcessor {

    private final DmsEventOutboxMapper eventOutboxMapper;

    @Qualifier("dmsRestTemplate")
    private final RestTemplate restTemplate;

    /**
     * 事件回调基地址。同进程内的 ERP/WMS 回调走本服务端口（默认 5655），
     * 不再硬编码 8080 —— 那个端口在本项目里没有任何服务监听，事件必然发送失败。
     */
    @Value("${dms.event.callback-base-url:http://127.0.0.1:5655}")
    private String callbackBaseUrl;

    /**
     * 处理单条事件：发送 + 标记成功/失败，事务边界覆盖这一条事件的状态更新
     *
     * <p>本方法不向外抛异常：发送失败只落在「标记失败」这条路径上，避免调用方的循环
     * 被中断；异常通过 {@code log.error}（带 id/traceId）可观测。</p>
     *
     * @param event 待发送事件
     * @return true-发送并标记成功；false-发送失败并标记失败
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public boolean processSingle(DmsEventOutbox event) {
        if (event == null || event.getId() == null) {
            return false;
        }

        Long id = event.getId();
        String traceId = event.getTraceId();
        try {
            String url = buildTargetUrl(event.getTarget(), event.getEventType());
            restTemplate.postForObject(url, event.getPayload(), String.class);

            markSuccess(id);
            log.info("事件发送成功, id={}, traceId={}, url={}", id, traceId, url);
            return true;
        } catch (Exception e) {
            String error = e.getMessage() == null ? e.getClass().getName() : e.getMessage();
            log.error("事件发送失败, id={}, traceId={}, target={}, eventType={}, error={}",
                    id, traceId, event.getTarget(), event.getEventType(), error, e);
            markFailure(id, error);
            return false;
        }
    }

    /**
     * 标记事件为已发送（REQUIRES_NEW，独立事务）
     *
     * @param id 事件ID
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void markSuccess(Long id) {
        DmsEventOutbox event = eventOutboxMapper.selectById(id);
        if (event != null) {
            event.setStatus(1);
            event.setLastError(null);
            eventOutboxMapper.updateById(event);
        }
    }

    /**
     * 标记事件为失败：重试次数 +1，按指数退避设置下次重试时间（REQUIRES_NEW，独立事务）
     *
     * <p>重试满 3 次后不再自动重试（nextRetryTime 置空，状态保持 2）。</p>
     *
     * @param id    事件ID
     * @param error 错误信息
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void markFailure(Long id, String error) {
        DmsEventOutbox event = eventOutboxMapper.selectById(id);
        if (event == null) {
            return;
        }

        event.setRetryCount(event.getRetryCount() == null ? 1 : event.getRetryCount() + 1);
        event.setLastError(error);
        event.setStatus(2);

        // 重试小于3次时设置下次重试时间（指数退避）
        if (event.getRetryCount() < 3) {
            event.setNextRetryTime(LocalDateTime.now().plusMinutes((long) Math.pow(2, event.getRetryCount())));
        } else {
            // 超过3次，不再自动重试
            event.setNextRetryTime(null);
        }

        eventOutboxMapper.updateById(event);
    }

    /**
     * 构造目标系统URL
     *
     * @param target    目标系统标识
     * @param eventType 事件类型
     * @return 完整URL
     */
    public String buildTargetUrl(String target, String eventType) {
        String base = callbackBaseUrl == null ? "" : callbackBaseUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String t = target == null ? "" : target.toLowerCase();
        String e = eventType == null ? "" : eventType.toLowerCase();
        return base + "/api/" + t + "/callback/" + e;
    }
}
