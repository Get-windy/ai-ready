package cn.aiedge.payment.service.impl;

import cn.aiedge.common.result.PageResult;
import cn.aiedge.common.utils.TimeParsers;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.event.BusinessRefundCompletedEvent;
import cn.aiedge.base.mapper.SysUserMapper;
import cn.aiedge.payment.channel.PaymentChannel;
import cn.aiedge.payment.entity.PaymentRequest;
import cn.aiedge.payment.entity.RefundRequest;
import cn.aiedge.payment.entity.RefundRecord;
import cn.aiedge.payment.mapper.PaymentRequestMapper;
import cn.aiedge.payment.mapper.RefundRequestMapper;
import cn.aiedge.payment.mapper.RefundRecordMapper;
import cn.aiedge.payment.service.RefundService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RefundServiceImpl implements RefundService {

    private final RefundRequestMapper requestMapper;
    private final RefundRecordMapper recordMapper;
    private final PaymentRequestMapper paymentRequestMapper;
    private final SysUserMapper sysUserMapper;
    private final List<PaymentChannel> channels;
    /** 业务退款完成事件：伙伴佣金等业务侧据此冲回，避免 core-payment 反向依赖业务模块。 */
    private final ApplicationEventPublisher eventPublisher;

    private Map<String, PaymentChannel> channelMap;

    private Map<String, PaymentChannel> getChannelMap() {
        if (channelMap == null) {
            channelMap = channels.stream()
                    .collect(Collectors.toMap(PaymentChannel::getChannelCode, Function.identity()));
        }
        return channelMap;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RefundRequest createRefund(Long paymentId, BigDecimal amount, String reason) {
        if (paymentId == null) {
            throw new IllegalArgumentException("支付请求ID不能为空");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("退款金额必须大于 0");
        }
        // ★ 累计退款校验的并发前提（审计 A6）：对支付请求行加悲观锁。
        //   同一支付单的并发退款申请在此串行化 —— 否则两个请求会各自读到同样的「已退合计」，
        //   双双通过「已退 + 本次 <= 原额」的检查（典型的先查后写竞态）。
        //   锁在事务结束时释放；后到的请求会等前者提交后再读合计，因此读到的是最新值。
        PaymentRequest payment = paymentRequestMapper.selectOne(new LambdaQueryWrapper<PaymentRequest>()
                .eq(PaymentRequest::getId, paymentId)
                .last("FOR UPDATE"));
        if (payment == null) {
            throw new IllegalArgumentException("支付请求不存在");
        }
        if (payment.getStatus() == null || payment.getStatus() != 2) {
            throw new IllegalArgumentException("支付未完成，无法退款");
        }
        // 累计校验：已申请（未拒绝）金额 + 本次 <= 原单金额。
        // 只统计未拒绝的申请（status <> 3），否则一次「申请后又拒绝」会永久吃掉可退额度；
        // 单笔金额超过原单的情形也被本式覆盖（已退合计 >= 0）。
        BigDecimal alreadyRefunded = requestMapper.sumActiveAmount(paymentId);
        if (alreadyRefunded == null) {
            alreadyRefunded = BigDecimal.ZERO;
        }
        BigDecimal cumulative = alreadyRefunded.add(amount);
        if (cumulative.compareTo(payment.getAmount()) > 0) {
            throw new IllegalArgumentException(String.format(
                    "累计退款金额超过支付金额：已退 %s + 本次 %s > 原单 %s",
                    alreadyRefunded, amount, payment.getAmount()));
        }

        RefundRequest request = new RefundRequest();
        request.setPaymentId(paymentId);
        request.setAmount(amount);
        request.setReason(reason);
        request.setStatus(0); // 待处理

        requestMapper.insert(request);
        return request;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RefundRequest createRefundForBusiness(String bizType, Long bizId, String bizNo,
                                                 BigDecimal amount, String reason) {
        if (!hasText(bizType) || bizId == null) {
            throw new IllegalArgumentException("业务来源类型与单据ID不能为空");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("退款金额必须大于 0");
        }
        // 幂等：同一业务单据只允许一条「未拒绝」的退款申请。
        // 与迁移 V11.576.0 的部分唯一索引 uk_refund_request_biz 双保险 ——
        // 这里先查是为了给出可读的业务提示，索引是并发下的最终兜底。
        Long existing = requestMapper.selectCount(new LambdaQueryWrapper<RefundRequest>()
                .eq(RefundRequest::getBizType, bizType)
                .eq(RefundRequest::getBizId, bizId)
                .ne(RefundRequest::getStatus, 3));
        if (existing != null && existing > 0) {
            throw new IllegalArgumentException("该单据已有退款申请，请勿重复发起");
        }

        RefundRequest request = new RefundRequest();
        request.setBizType(bizType);
        request.setBizId(bizId);
        request.setBizNo(bizNo);
        request.setAmount(amount);
        request.setReason(reason);
        request.setStatus(0); // 待处理
        request.setApplicantId(currentUserId());
        request.setApplicantName(resolveUserName(request.getApplicantId()));

        requestMapper.insert(request);
        return request;
    }

    @Override
    public PageResult<RefundRequest> pageRefundRequest(Integer pageNum, Integer pageSize, Integer status, String refundNo,
                                                       String startTime, String endTime, String channel) {
        LambdaQueryWrapper<RefundRequest> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(status != null, RefundRequest::getStatus, status);
        if (hasText(refundNo)) {
            String kw = refundNo.trim();
            // 单号口径：渠道退款号 / 支付请求ID（前端「单号」同时支持两者）
            if (kw.matches("\\d+")) {
                wrapper.and(w -> w.like(RefundRequest::getChannelRefundNo, kw)
                        .or().eq(RefundRequest::getPaymentId, Long.valueOf(kw)));
            } else {
                wrapper.like(RefundRequest::getChannelRefundNo, kw);
            }
        }
        // 渠道过滤：refund_request 无渠道列 → 先取该渠道的支付请求 ID 集合（空集则不返回任何数据）
        if (hasText(channel)) {
            List<Long> paymentIds = paymentRequestMapper.selectList(
                            new LambdaQueryWrapper<PaymentRequest>().eq(PaymentRequest::getChannel, channel))
                    .stream().map(PaymentRequest::getId).collect(Collectors.toList());
            if (paymentIds.isEmpty()) {
                return PageResult.empty(pageNum, pageSize);
            }
            wrapper.in(RefundRequest::getPaymentId, paymentIds);
        }
        LocalDateTime from = TimeParsers.parse(startTime);
        LocalDateTime to = TimeParsers.parse(endTime);
        // 退款日期口径 = 申请创建时间（退款完成时间 refundedTime 仅回调成功后写入）
        wrapper.ge(from != null, RefundRequest::getCreateTime, from);
        wrapper.lt(to != null, RefundRequest::getCreateTime, TimeParsers.endOfRange(to));
        wrapper.orderByDesc(RefundRequest::getCreateTime).orderByDesc(RefundRequest::getId);

        Page<RefundRequest> page = requestMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    @Override
    public Map<String, Object> statRefundRequest(String channel) {
        LambdaQueryWrapper<RefundRequest> wrapper = new LambdaQueryWrapper<>();
        if (hasText(channel)) {
            List<Long> paymentIds = paymentRequestMapper.selectList(
                            new LambdaQueryWrapper<PaymentRequest>().eq(PaymentRequest::getChannel, channel))
                    .stream().map(PaymentRequest::getId).collect(Collectors.toList());
            if (paymentIds.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("total", 0);
                empty.put("pendingCount", 0);
                empty.put("approvedCount", 0);
                empty.put("rejectedCount", 0);
                empty.put("totalAmount", BigDecimal.ZERO);
                return empty;
            }
            wrapper.in(RefundRequest::getPaymentId, paymentIds);
        }
        List<RefundRequest> records = requestMapper.selectList(wrapper);

        long pending = records.stream().filter(r -> r.getStatus() != null && r.getStatus() == 0).count();
        long approved = records.stream().filter(r -> r.getStatus() != null && (r.getStatus() == 1 || r.getStatus() == 2)).count();
        long rejected = records.stream().filter(r -> r.getStatus() != null && r.getStatus() == 3).count();
        BigDecimal totalAmount = records.stream()
                .map(r -> r.getAmount() == null ? BigDecimal.ZERO : r.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", records.size());
        data.put("pendingCount", pending);
        data.put("approvedCount", approved);
        data.put("rejectedCount", rejected);
        data.put("totalAmount", totalAmount);
        return data;
    }

    // ── 查询参数宽松解析：统一走 cn.aiedge.common.utils.TimeParsers（core-base 依赖已在 pom 里） ──

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    @Override
    public RefundRequest getRefundRequest(Long id) {
        return requestMapper.selectById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void approveRefund(Long id, boolean approved, String remark) {
        RefundRequest request = requestMapper.selectById(id);
        if (request == null) {
            throw new IllegalArgumentException("退款请求不存在");
        }
        if (request.getStatus() != 0) {
            throw new IllegalArgumentException("退款请求已处理");
        }

        // 审批留痕：审批人取当前登录用户（无登录上下文时留空，不阻断审批），
        // 姓名按 approver_id 关联 sys_user（real_name → nickname → username）回写，供详情抽屉展示。
        Long approverId = currentUserId();
        request.setApproverId(approverId);
        request.setApproverName(approverId == null ? null : resolveUserName(approverId));
        request.setApproveRemark(remark);
        // 处理时间 = 审批动作发生的时刻。批准与拒绝都要写（迁移注释即「审批（批准/拒绝）时写入」）；
        // 旧实现只在拒绝分支写入，导致「已批准」的单据处理时间恒为空。
        // 注意与 refundedTime 区分：refundedTime 仅在渠道回调成功后写入（实际退款完成时刻）。
        request.setProcessTime(LocalDateTime.now());

        if (!approved) {
            request.setStatus(3); // 已拒绝
            requestMapper.updateById(request);
            return;
        }

        request.setStatus(1); // 处理中
        requestMapper.updateById(request);

        // 调用渠道退款
        PaymentRequest payment = paymentRequestMapper.selectById(request.getPaymentId());
        PaymentChannel channel = payment == null ? null : getChannelMap().get(payment.getChannel());
        if (channel != null) {
            String channelRefundNo = channel.createRefund(request, payment);
            request.setChannelRefundNo(channelRefundNo);
            requestMapper.updateById(request);
            return;
        }

        // 无支付请求 / 无渠道 = 业务侧发起的「线下退款登记」（paymentId 为空，见 createRefundForBusiness）。
        // 这类退款没有渠道可回调，若也停在「处理中」就永远不会变成「已退款」。
        // 钱是线下退的、由审批动作确认，故审批通过即视为退款完成。
        // 注意只对 paymentId 为空的记录生效，不改动支付中心自己的退款流转（那些要等渠道回调才置 refundedTime）。
        if (request.getPaymentId() == null) {
            request.setStatus(2); // 已退款
            request.setRefundedTime(LocalDateTime.now());
            requestMapper.updateById(request);
            // 线下退款审批即完成：通知业务侧（如伙伴佣金冲回、套餐订单置已退款）
            if (hasText(request.getBizType()) && request.getBizId() != null) {
                eventPublisher.publishEvent(new BusinessRefundCompletedEvent(
                        request.getBizType(), request.getBizId(), request.getBizNo(),
                        request.getAmount()));
            }
        }
    }

    /** 当前登录用户 ID（无登录上下文 → null，不阻断审批） */
    private static Long currentUserId() {
        try {
            Object loginId = StpUtil.getLoginIdDefaultNull();
            return loginId != null ? Long.parseLong(loginId.toString()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 审批人姓名：按 sys_user 主键查询，取 real_name → nickname → username 首个非空值
     *
     * <p>sys_user 在租户插件忽略表中（登录/跨租户查询需要），此处按主键查询不会误伤多租户隔离。</p>
     */
    private String resolveUserName(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            return null;
        }
        if (hasText(user.getRealName())) {
            return user.getRealName();
        }
        if (hasText(user.getNickname())) {
            return user.getNickname();
        }
        return user.getUsername();
    }


    @Override
    public PageResult<RefundRecord> pageRefundRecord(Integer pageNum, Integer pageSize, String channel) {
        LambdaQueryWrapper<RefundRecord> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(channel != null, RefundRecord::getChannel, channel);
        wrapper.orderByDesc(RefundRecord::getCallbackTime);

        Page<RefundRecord> page = recordMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }
}