package cn.aiedge.payment.service.impl;

import cn.aiedge.base.payment.PaymentCallbackResult;
import cn.aiedge.common.result.PageResult;
import cn.aiedge.common.utils.TimeParsers;
import cn.aiedge.payment.channel.ChannelPayResult;
import cn.aiedge.payment.channel.PaymentChannel;
import cn.aiedge.payment.entity.PaymentRequest;
import cn.aiedge.payment.entity.PaymentRecord;
import cn.aiedge.payment.mapper.PaymentRequestMapper;
import cn.aiedge.payment.mapper.PaymentRecordMapper;
import cn.aiedge.payment.service.PaymentService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

    private final PaymentRequestMapper requestMapper;
    private final PaymentRecordMapper recordMapper;
    private final List<PaymentChannel> channels;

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
    public PaymentRequest createPayment(String bizType, Long bizId, String bizNo, BigDecimal amount, String channel) {
        PaymentChannel paymentChannel = getChannelMap().get(channel);
        if (paymentChannel == null) {
            throw new IllegalArgumentException("不支持的支付渠道: " + channel);
        }
        if (!paymentChannel.isAvailable()) {
            throw new IllegalArgumentException("支付渠道不可用: " + channel);
        }
        if (amount.compareTo(paymentChannel.getMinAmount()) < 0) {
            throw new IllegalArgumentException("支付金额低于最低限额");
        }
        if (amount.compareTo(paymentChannel.getMaxAmount()) > 0) {
            throw new IllegalArgumentException("支付金额超过最高限额");
        }

        // 请求侧幂等（2026-10-02，第二批指令 T3 / V11.587）：
        // 同一业务单据 + 同一渠道若已有「待支付/支付中」的请求，显式拒绝重复发起 ——
        // 渠道下单是有副作用的（会向网关注册 out_trade_no），重复发起会产生两笔在途支付单，
        // 回调到达时就有重复入账风险。并发下的第二笔由部分唯一索引
        // uk_payment_request_active_biz 挡下（DuplicateKeyException），转成同一个显式错误。
        PaymentRequest active = findActiveRequest(bizType, bizId, channel);
        if (active != null) {
            throw new IllegalArgumentException("该单据在渠道 " + channel + " 已有进行中的支付请求（requestId="
                    + active.getId() + "，状态=" + active.getStatus() + "），请勿重复发起");
        }

        PaymentRequest request = new PaymentRequest();
        request.setBizType(bizType);
        request.setBizId(bizId);
        request.setBizNo(bizNo);
        request.setAmount(amount);
        request.setChannel(channel);
        request.setStatus(0); // 待支付
        request.setExpireTime(LocalDateTime.now().plusHours(24));

        try {
            requestMapper.insert(request);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发：另一线程刚插入了同一业务+渠道的活跃请求。
            // ⚠️ PostgreSQL 下语句报错已 abort 整个事务，此处**不能再查库**（会报事务已中止），
            //    直接抛同一个显式错误即可 —— 要求"显式失败"，不是静默。
            throw new IllegalArgumentException("该单据在渠道 " + channel + " 已有进行中的支付请求，请勿重复发起");
        }

        // 调用渠道下单：拿「渠道订单标识」+「客户端付款地址」
        ChannelPayResult payResult = paymentChannel.createPayment(request);
        // 渠道订单标识 = 提交给渠道的商户单号（支付宝/银联的 out_trade_no 口径），
        // 后续查单/关单/退款都以它为键
        request.setChannelOrderNo(payResult.channelOrderNo());
        request.setStatus(1); // 支付中
        requestMapper.updateById(request);
        // 付款地址**不落库**（见 PaymentRequest#payUrl 注释），只随本次响应回给前端
        request.setPayUrl(payResult.payUrl());

        return request;
    }

    @Override
    public PageResult<PaymentRequest> pagePaymentRequest(Integer pageNum, Integer pageSize, String bizType, String bizNo,
                                                         String channel, Integer status, String startTime, String endTime,
                                                         String payerName) {
        LambdaQueryWrapper<PaymentRequest> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(bizType != null, PaymentRequest::getBizType, bizType);
        wrapper.like(hasText(bizNo), PaymentRequest::getBizNo, bizNo);
        wrapper.eq(channel != null, PaymentRequest::getChannel, channel);
        wrapper.eq(status != null, PaymentRequest::getStatus, status);
        // 付款人（payer_name）模糊查询：原先前端仅能展示/导出该列，无法按付款人筛选
        wrapper.like(hasText(payerName), PaymentRequest::getPayerName, payerName);
        LocalDateTime from = TimeParsers.parse(startTime);
        LocalDateTime to = TimeParsers.parse(endTime);
        wrapper.ge(from != null, PaymentRequest::getCreateTime, from);
        wrapper.lt(to != null, PaymentRequest::getCreateTime, TimeParsers.endOfRange(to));
        wrapper.orderByDesc(PaymentRequest::getCreateTime).orderByDesc(PaymentRequest::getId);

        Page<PaymentRequest> page = requestMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    @Override
    public PaymentRequest getPaymentRequest(Long id) {
        return requestMapper.selectById(id);
    }

    /**
     * 查询同一业务单据 + 渠道的**活跃**支付请求（status 0 待支付 / 1 支付中）。
     *
     * <p>租户由 MyBatis-Plus 租户拦截器自动注入，与唯一索引
     * {@code uk_payment_request_active_biz} 的谓词（deleted = 0 AND status IN (0,1)）同口径。</p>
     */
    private PaymentRequest findActiveRequest(String bizType, Long bizId, String channel) {
        return requestMapper.selectOne(new LambdaQueryWrapper<PaymentRequest>()
                .eq(PaymentRequest::getBizType, bizType)
                .eq(PaymentRequest::getBizId, bizId)
                .eq(PaymentRequest::getChannel, channel)
                .in(PaymentRequest::getStatus, 0, 1)
                .last("LIMIT 1"));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelPayment(Long id) {
        PaymentRequest request = requestMapper.selectById(id);
        if (request == null) {
            throw new IllegalArgumentException("支付请求不存在");
        }
        if (request.getStatus() == 2) {
            throw new IllegalArgumentException("支付已完成，无法取消");
        }

        PaymentChannel channel = getChannelMap().get(request.getChannel());
        if (channel != null && request.getChannelOrderNo() != null) {
            channel.closePayment(request.getChannelOrderNo());
        }

        request.setStatus(3);
        requestMapper.updateById(request);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PaymentRecord handleVerifiedCallback(Long tenantId, String channel, PaymentCallbackResult result) {
        // 只接受**已验签**的结果（调用方 PaymentController 在调本方法前已完成验签）。
        // 早先这里的入参是原始报文、并转交渠道实现的桩方法，那个桩无条件 setStatus(2) ——
        // 等于"不验签当成功"（审计 P0-2）。
        if (result == null || !result.success()) {
            throw new IllegalArgumentException("回调结果未通过验签或支付未成功，拒绝入账");
        }

        // 先关联我方支付请求：先用渠道单号匹配，其次用商户单号（out_trade_no = 我们的业务单号）。
        // ⚠️ 必须**先查再插**：支付记录要写 request_id 指回支付请求 ——
        //    原先先 insert 再查询，结果 payment_record.request_id 恒为 null，
        //    支付记录与支付请求**脱钩**（对账时按 request_id 关联会一行都查不到；
        //    真机侧表现为"清理测试数据时按 request_id 删不掉，留下残留"）。
        PaymentRequest request = null;
        if (result.channelOrderNo() != null) {
            request = requestMapper.selectOne(new LambdaQueryWrapper<PaymentRequest>()
                    .eq(PaymentRequest::getChannelOrderNo, result.channelOrderNo())
                    .last("LIMIT 1"));
        }
        if (request == null && result.merchantOrderNo() != null) {
            request = requestMapper.selectOne(new LambdaQueryWrapper<PaymentRequest>()
                    .eq(PaymentRequest::getBizNo, result.merchantOrderNo())
                    .last("LIMIT 1"));
        }
        if (request == null) {
            // 找不到对应支付请求：不入账（记录会带着 request_id=null 落库留痕，便于排查是谁在回调）
            log.warn("支付回调找不到对应的支付请求，仅留痕不入账：merchantOrderNo={}, channelOrderNo={}",
                    result.merchantOrderNo(), result.channelOrderNo());
        }

        // 幂等键 =「渠道 + 渠道交易号」。渠道交易号（支付宝 trade_no / 微信 transaction_id）
        // 由渠道按「这笔交易」生成且全局唯一 ⇒ 同一笔支付的重复回调必然带同一个键。
        // 为什么不用我方请求号（biz_no）：它是本地生成的，上游重试若换了业务单号就挡不住；
        // 而渠道交易号是"这笔钱"的身份标识，天然抗重放。仅当渠道未回传交易号时，
        // 才退化为我方商户单号作为兜底（保证键非空），并留痕。
        String channelTradeNo = hasText(result.channelOrderNo())
                ? result.channelOrderNo() : result.merchantOrderNo();
        if (!hasText(result.channelOrderNo())) {
            log.warn("回调未携带渠道交易号，幂等键退化为我方商户单号：tenantId={}, channel={}, merchantOrderNo={}",
                    tenantId, channel, result.merchantOrderNo());
        }

        PaymentRecord record = new PaymentRecord();
        // ⚠️ **必须显式写租户**：本方法由回调驱动，而回调是匿名的（无 Sa-Token 会话），
        //    BaseEntity 的 @TableField(fill = INSERT) 自动填充拿不到租户 ⇒ tenant_id 落 null ⇒
        //    payment_record.tenant_id NOT NULL 违约 ⇒ 回调业务失败（真机实测：
        //    "null value in column tenant_id of relation payment_record violates not-null constraint"）。
        //    这与会话内下单不同：那条路径有租户上下文，自动填充才有效。
        record.setTenantId(tenantId);
        record.setRequestId(request == null ? null : request.getId());
        record.setChannel(channel);   // 渠道码由控制器从路径传入（PaymentCallbackResult 里没有该字段）
        record.setChannelOrderNo(result.channelOrderNo());
        record.setChannelTradeNo(channelTradeNo);
        record.setAmount(result.paidAmount());
        record.setStatus(2);
        record.setCallbackTime(LocalDateTime.now());
        record.setCallbackData(result.rawPayload());
        // 主键无数据库默认值：BaseMapper.insert 会自动生成雪花 id，而手写 INSERT 不会 ⇒ 显式给
        record.setId(IdWorker.getId());

        // ★ 幂等落点（审计 A6）：唯一索引 uk_payment_record_channel_trade + ON CONFLICT DO NOTHING。
        //   同一渠道交易号的第二个**并发**回调会阻塞在该唯一索引上，等第一个事务提交后插 0 行 ——
        //   所以这挡得住真正的并发，不是"先 select 再 insert"那种假幂等。
        //   返回 0 行 = 该笔交易此前已入账，直接按"已处理"返回成功（并让网关停止重推）。
        int inserted = recordMapper.insertIgnoreDuplicate(record);
        if (inserted == 0) {
            log.info("重复支付回调，已幂等忽略（未重复入账）：tenantId={}, channel={}, channelTradeNo={}",
                    tenantId, channel, channelTradeNo);
            return recordMapper.selectOne(new LambdaQueryWrapper<PaymentRecord>()
                    .eq(PaymentRecord::getChannel, channel)
                    .eq(PaymentRecord::getChannelTradeNo, channelTradeNo)
                    .last("LIMIT 1"));
        }

        if (request == null) {
            // 没有对应支付请求：记录已留痕，但状态无从更新 —— 明确抛出让渠道重推（网关会再发）
            throw new IllegalArgumentException("回调找不到对应的支付请求：merchantOrderNo="
                    + result.merchantOrderNo() + ", channelOrderNo=" + result.channelOrderNo());
        }
        if (request.getStatus() != null && request.getStatus() != 2) {
            request.setStatus(2);
            request.setChannelTradeNo(result.channelOrderNo());
            request.setPaidTime(LocalDateTime.now());
            requestMapper.updateById(request);
        }
        log.info("支付回调入账成功：tenantId={}, bizNo={}, amount={}", tenantId,
                request.getBizNo(), result.paidAmount());
        return record;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmOfflinePayment(Long id, String channelOrderNo) {
        PaymentRequest request = requestMapper.selectById(id);
        if (request == null) {
            throw new IllegalArgumentException("支付请求不存在");
        }
        if (request.getStatus() != 1) {
            throw new IllegalArgumentException("支付状态不正确");
        }
        // 仅「线下」渠道可人工确认收款（与前端展示条件一致：CASH 现金 / BANK 银行转账）。
        // 在线渠道（ALIPAY / WECHAT / UNIONPAY）必须由渠道回调驱动入账，不得人工置为已支付——
        // 否则绕过前端即可把任意「支付中」的在线支付单确认收款。
        String ch = request.getChannel();
        if (!"CASH".equalsIgnoreCase(ch) && !"BANK".equalsIgnoreCase(ch)) {
            throw new IllegalArgumentException(
                    "渠道 " + ch + " 为在线支付，须由渠道回调确认，不支持人工确认收款");
        }

        request.setStatus(2);
        request.setChannelOrderNo(channelOrderNo);
        request.setPaidTime(LocalDateTime.now());
        requestMapper.updateById(request);

        PaymentRecord record = new PaymentRecord();
        record.setRequestId(id);
        record.setChannel(request.getChannel());
        record.setChannelOrderNo(channelOrderNo);
        record.setAmount(request.getAmount());
        record.setStatus(2);
        record.setCallbackTime(LocalDateTime.now());
        recordMapper.insert(record);
    }

    @Override
    public PageResult<PaymentRecord> pagePaymentRecord(Integer pageNum, Integer pageSize, String channel, Integer status,
                                                       String channelOrderNo, String startTime, String endTime) {
        LambdaQueryWrapper<PaymentRecord> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(channel != null, PaymentRecord::getChannel, channel);
        wrapper.eq(status != null, PaymentRecord::getStatus, status);
        wrapper.like(hasText(channelOrderNo), PaymentRecord::getChannelOrderNo, channelOrderNo);
        LocalDateTime from = TimeParsers.parse(startTime);
        LocalDateTime to = TimeParsers.parse(endTime);
        // 支付时间口径 = 回调时间（payment_record 无独立「支付时间」列）
        wrapper.ge(from != null, PaymentRecord::getCallbackTime, from);
        wrapper.lt(to != null, PaymentRecord::getCallbackTime, TimeParsers.endOfRange(to));
        wrapper.orderByDesc(PaymentRecord::getCallbackTime).orderByDesc(PaymentRecord::getId);

        Page<PaymentRecord> page = recordMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    @Override
    public Map<String, Object> statPaymentRecord(String channel) {
        LambdaQueryWrapper<PaymentRecord> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(channel != null, PaymentRecord::getChannel, channel);
        List<PaymentRecord> records = recordMapper.selectList(wrapper);

        long successCount = records.stream().filter(r -> r.getStatus() != null && r.getStatus() == 2).count();
        BigDecimal successAmount = records.stream()
                .filter(r -> r.getStatus() != null && r.getStatus() == 2)
                .map(r -> r.getAmount() == null ? BigDecimal.ZERO : r.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", records.size());
        data.put("successCount", successCount);
        data.put("failedCount", records.size() - successCount);
        data.put("successAmount", successAmount);
        return data;
    }

    @Override
    public Map<String, Object> statPaymentRequest(String channel) {
        LambdaQueryWrapper<PaymentRequest> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(channel != null, PaymentRequest::getChannel, channel);
        List<PaymentRequest> records = requestMapper.selectList(wrapper);

        long pending = records.stream()
                .filter(r -> r.getStatus() != null && (r.getStatus() == 0 || r.getStatus() == 1)).count();
        long success = records.stream().filter(r -> r.getStatus() != null && r.getStatus() == 2).count();
        long failed = records.stream()
                .filter(r -> r.getStatus() != null && (r.getStatus() == 3 || r.getStatus() == 4)).count();
        BigDecimal totalAmount = records.stream()
                .map(r -> r.getAmount() == null ? BigDecimal.ZERO : r.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("pendingCount", pending);
        data.put("successCount", success);
        data.put("failedCount", failed);
        data.put("totalAmount", totalAmount);
        return data;
    }

    // ── 查询参数宽松解析：统一走 cn.aiedge.common.utils.TimeParsers（core-base 依赖已在 pom 里） ──

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    @Override
    public List<ChannelInfo> getAvailableChannels(BigDecimal amount) {
        return channels.stream()
                .filter(PaymentChannel::isAvailable)
                .filter(c -> amount.compareTo(c.getMinAmount()) >= 0 && amount.compareTo(c.getMaxAmount()) <= 0)
                .map(c -> new ChannelInfo(c.getChannelCode(), c.getChannelName(), c.getMinAmount(), c.getMaxAmount(), true))
                .collect(Collectors.toList());
    }
}