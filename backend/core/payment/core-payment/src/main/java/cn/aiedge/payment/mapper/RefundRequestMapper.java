package cn.aiedge.payment.mapper;

import cn.aiedge.payment.entity.RefundRequest;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;

/**
 * 退款请求 Mapper。
 *
 * <p>{@link #sumActiveAmount} 供「累计退款金额不得超过原单金额」的校验使用（审计 A6）。
 * 只统计<b>未拒绝</b>（{@code status <> 3}）的退款申请：被拒绝的申请不占可退额度，
 * 若把它也算进去，一次误操作（申请了又拒绝）会永久吃掉额度。</p>
 */
@Mapper
public interface RefundRequestMapper extends BaseMapper<RefundRequest> {

    /**
     * 某支付请求下「未拒绝」退款申请的金额合计。
     *
     * <p>⚠️ 调用方必须先对 {@code payment_request} 行加悲观锁（{@code SELECT ... FOR UPDATE}），
     * 否则两个并发退款申请会各自读到同样的旧合计、双双通过校验 —— 即典型的「先查后写」竞态。
     * 加锁后同一支付单的退款申请串行化，本方法读到的合计才是可信的。</p>
     */
    @Select("SELECT COALESCE(SUM(amount), 0) FROM refund_request "
            + "WHERE payment_id = #{paymentId} AND deleted = 0 AND (status IS NULL OR status <> 3)")
    BigDecimal sumActiveAmount(@Param("paymentId") Long paymentId);
}