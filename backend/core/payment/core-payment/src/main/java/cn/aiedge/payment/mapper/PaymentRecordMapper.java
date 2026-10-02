package cn.aiedge.payment.mapper;

import cn.aiedge.payment.entity.PaymentRecord;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 支付记录 Mapper。
 *
 * <p>{@link #insertIgnoreDuplicate} 是<b>支付回调幂等</b>的落点（审计 A6）：
 * 依赖部分唯一索引 {@code uk_payment_record_channel_trade}
 * （{@code (tenant_id, channel, channel_trade_no) WHERE deleted = 0}，
 * 见迁移 {@code V11.587.0}），插入冲突时返回 0 行而不是抛异常 ——
 * <b>必须用 {@code ON CONFLICT DO NOTHING} 而不是「捕获 DuplicateKeyException」</b>：
 * PostgreSQL 里一条语句失败后整个事务进入 aborted 状态，后续语句一律报
 * 「current transaction is aborted」，捕获异常再继续写是行不通的。</p>
 */
@Mapper
public interface PaymentRecordMapper extends BaseMapper<PaymentRecord> {

    /**
     * 写入支付记录；当 {@code (tenant_id, channel, channel_trade_no)} 已存在（同一渠道交易号的
     * 重复回调）时<b>不插入</b>，返回 0。
     *
     * <p>返回 1 = 本次是首次入账；返回 0 = 重复回调，调用方应直接按「已处理」返回成功。</p>
     *
     * <p>⚠️ 手写 SQL 的两条本仓纪律：① 不走多租户插件 ⇒ {@code tenant_id} 必须显式给；
     * ② 不走 {@code @TableLogic} ⇒ 逻辑删除标记 {@code deleted} 显式写 0。
     * 另外 {@code id} 无数据库默认值（由 MP 雪花算法在应用侧赋值），故这里也必须显式写入。</p>
     */
    @Insert("INSERT INTO payment_record "
            + "(id, tenant_id, request_id, channel, channel_order_no, channel_trade_no, "
            + "amount, status, callback_time, callback_data, create_time, update_time, deleted, version) "
            + "VALUES (#{id}, #{tenantId}, #{requestId}, #{channel}, #{channelOrderNo}, #{channelTradeNo}, "
            + "#{amount}, #{status}, #{callbackTime}, #{callbackData}, now(), now(), 0, 0) "
            + "ON CONFLICT (tenant_id, channel, channel_trade_no) WHERE deleted = 0 DO NOTHING")
    int insertIgnoreDuplicate(PaymentRecord record);
}