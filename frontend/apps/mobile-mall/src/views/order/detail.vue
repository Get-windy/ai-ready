<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Steps, Step, Cell, CellGroup, Button, Tag, Image, Popup, showDialog, showLoadingToast, showToast, closeToast } from 'vant'
import { api, type OrderInfo, type LogisticsItem, type OfflinePayment } from '@/api'

const router = useRouter()
const route = useRoute()

const orderId = route.params.id as string
const order = ref<OrderInfo | null>(null)
const logistics = ref<LogisticsItem[]>([])
/** F-06 发货信息：{ logisticsCompany, trackingNo, deliveryStatus, traces, traceTip } */
const tracking = ref<any>(null)

/** 线下付款单（唯一可信来源是后端；前端不本地伪造已支付） */
const payment = ref<OfflinePayment | null>(null)
const paymentPopup = ref(false)
const paySubmitting = ref(false)
const refreshingPayment = ref(false)
let paymentPollTimer: number | null = null

// 显式 Record<string, ...>：状态来自后端字符串，不能让 TS 推导成固定键集合，
// 否则 statusMap[...] 会报 TS7053（隐式 any 索引）。
const statusMap: Record<string, { label: string; color: string }> = {
  pending: { label: '待付款', color: 'var(--warning-500)' },
  paid: { label: '待发货', color: 'var(--brand-500)' },
  shipped: { label: '待收货', color: 'var(--success-500)' },
  completed: { label: '已完成', color: 'var(--text-3)' },
  cancelled: { label: '已取消', color: 'var(--text-3)' }
}

/**
 * 后端订单状态（PENDING_PAYMENT/PAID/...）→ 页面展示键。
 * 后端 OrderDetailDTO 的字段是 orderStatus；兼容旧字段 status。
 */
const toUiStatus = (raw?: string): string => {
  const map: Record<string, string> = {
    PENDING_PAYMENT: 'pending',
    PAID: 'paid',
    APPROVED: 'paid',
    SHIPPED: 'shipped',
    COMPLETED: 'completed',
    CANCELLED: 'cancelled',
    REJECTED: 'cancelled',
    pending: 'pending',
    paid: 'paid',
    shipped: 'shipped',
    completed: 'completed',
    cancelled: 'cancelled'
  }
  return map[raw ?? ''] || 'pending'
}

const currentStatus = computed(() => {
  const o = order.value as any
  return toUiStatus(o?.orderStatus ?? o?.status)
})

const statusInfo = computed(() => statusMap[currentStatus.value] || statusMap.pending)

const paymentStatusText = computed(() => {
  // 订单取消后，历史支付单可能仍为 PENDING；此时不能继续提示“待财务确认”
  if (payment.value?.status === 'PENDING' && currentStatus.value === 'cancelled') {
    return '订单已取消'
  }
  if (payment.value?.statusText) return payment.value.statusText
  const map: Record<string, string> = {
    PENDING: '待财务确认',
    CONFIRMED: '已确认收款',
    CANCELLED: '已取消'
  }
  return map[payment.value?.status ?? ''] || '—'
})

const fmtTime = (value?: string) => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')

// 后端 OrderDetailDTO 的收货字段是扁平的 consignee/phone/address（address 为字符串），
// 这里统一归一化，避免模板里出现 undefined。
const receiver = computed(() => order.value?.consignee || '—')
const receiverPhone = computed(() => order.value?.phone || '—')
const receiverAddress = computed(() => order.value?.address || '—')

/** 商品金额：优先用明细小计求和（后端真实字段），缺失时回退订单实付/总额 */
const productAmount = computed(() => {
  const items = order.value?.items
  if (Array.isArray(items) && items.length > 0) {
    const sum = items.reduce((acc, it) => {
      const sub = it.subtotal ?? Number(it.price ?? 0) * Number(it.quantity ?? 0)
      return acc + Number(sub ?? 0)
    }, 0)
    if (Number.isFinite(sum)) return sum
  }
  return Number(order.value?.payAmount ?? order.value?.totalAmount ?? 0)
})

const totalAmount = computed(() =>
  Number(order.value?.payAmount ?? order.value?.totalAmount ?? 0)
)

const errMessage = (err: any, fallback: string) =>
  err?.response?.data?.message || err?.response?.data?.msg || err?.message || fallback

onMounted(async () => {
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const res = await api.order.getDetail(orderId)
    order.value = res.data

    // F-06：取发货信息（物流公司/运单号）。真实轨迹需承运商接口，后端 traces 恒空，
    // 故这里显示"已发货但暂无轨迹"的说明，而不是把有运单号伪装成有轨迹。
    try {
      const trackRes: any = await api.order.track(orderId)
      tracking.value = trackRes?.data ?? trackRes
      logistics.value = tracking.value?.traces || []
    } catch (err: any) {
      console.warn('[订单详情] 物流信息加载失败', errMessage(err, '未知错误'))
      tracking.value = null
    }

    await loadPayment()
    // 订单列表「去支付」跳转过来时自动打开发起/查看付款指引
    if (route.query.pay === '1' && currentStatus.value === 'pending') {
      await openPayDialog()
    }
  } catch (err) {
    console.warn('[订单详情] 加载订单失败', err)
  } finally {
    closeToast()
  }
})

onUnmounted(stopPolling)

const getStepActive = () => {
  const stepMap: Record<string, number> = {
    pending: 0,
    paid: 1,
    shipped: 2,
    completed: 3
  }
  return stepMap[currentStatus.value] ?? 0
}

const loadOrder = async () => {
  const res = await api.order.getDetail(orderId)
  order.value = res.data
}

const loadPayment = async () => {
  try {
    const res: any = await api.payment.getLatestByOrder(orderId)
    payment.value = res?.data ?? null
  } catch (err: any) {
    // 没有支付单不是错误；查询失败也不影响订单展示
    console.warn('[订单详情] 支付单加载失败', errMessage(err, '未知错误'))
    payment.value = null
  }
}

/**
 * 打开付款指引：已有 PENDING 支付单直接展示，否则由后端创建/复用。
 * paySubmitting 防抖，避免连点生成多张支付单（后端也有唯一索引兜底）。
 */
const openPayDialog = async () => {
  if (paySubmitting.value) return
  if (currentStatus.value !== 'pending') {
    showDialog({ message: '当前订单状态无需付款' })
    return
  }
  if (payment.value?.status === 'PENDING') {
    paymentPopup.value = true
    startPolling()
    return
  }

  paySubmitting.value = true
  showLoadingToast({ message: '正在生成付款指引...', forbidClick: true })
  try {
    const res: any = await api.payment.createOfflinePayment({ orderId })
    payment.value = res?.data ?? null
    if (!payment.value) throw new Error('未能生成付款单，请稍后重试')
    paymentPopup.value = true
    startPolling()
  } catch (err: any) {
    showDialog({ message: errMessage(err, '发起付款失败，请稍后重试') })
  } finally {
    closeToast()
    paySubmitting.value = false
  }
}

const startPolling = () => {
  stopPolling()
  paymentPollTimer = window.setInterval(() => {
    if (!paymentPopup.value) {
      stopPolling()
      return
    }
    if (payment.value?.status === 'PENDING') {
      refreshPayment(true)
    } else {
      stopPolling()
    }
  }, 10000)
}

function stopPolling() {
  if (paymentPollTimer !== null) {
    window.clearInterval(paymentPollTimer)
    paymentPollTimer = null
  }
}

/**
 * 刷新支付单状态。silent=true 用于轮询，不弹“尚未确认”的提示。
 * 只有后端返回 CONFIRMED 才认为收款完成，并重新拉订单（订单状态由后端事务推进）。
 */
const refreshPayment = async (silent = false) => {
  if (!payment.value || refreshingPayment.value) return
  refreshingPayment.value = true
  if (!silent) showLoadingToast({ message: '查询中...', forbidClick: true })
  try {
    const res: any = await api.payment.getPaymentStatus(payment.value.paymentId)
    const latest: OfflinePayment | null = res?.data ?? null
    if (latest) payment.value = latest

    if (payment.value?.status === 'CONFIRMED') {
      stopPolling()
      paymentPopup.value = false
      await loadOrder()
      if (!silent) closeToast()
      showToast({ type: 'success', message: '财务已确认收款' })
    } else if (payment.value?.status === 'CANCELLED') {
      stopPolling()
      if (!silent) {
        closeToast()
        showToast('支付单已取消')
      }
    } else if (!silent) {
      closeToast()
      showToast('财务尚未确认收款，请稍后再查')
    }
  } catch (err: any) {
    if (!silent) showDialog({ message: errMessage(err, '查询支付状态失败，请稍后重试') })
  } finally {
    refreshingPayment.value = false
    if (!silent) closeToast()
  }
}

const handleCancel = async () => {
  showLoadingToast({ message: '取消中...', forbidClick: true })
  try {
    await api.order.cancel(orderId)
    closeToast()
    await loadOrder()
    await loadPayment()
  } catch (err: any) {
    console.warn('[订单详情] 取消订单失败', errMessage(err, '未知错误'))
    closeToast()
    showToast(errMessage(err, '取消订单失败'))
  }
}

const handleConfirmReceive = async () => {
  showLoadingToast({ message: '确认中...', forbidClick: true })
  try {
    await api.order.confirm(orderId)
    closeToast()
    loadOrder()
  } catch (err: any) {
    console.warn('[订单详情] 确认收货失败', errMessage(err, '未知错误'))
    closeToast()
    showToast(errMessage(err, '确认收货失败'))
  }
}

const onPaymentPopupClosed = () => {
  stopPolling()
}
</script>

<template>
  <div class="order-detail-page">
    <NavBar 
      title="订单详情" 
      left-arrow
      @click-left="router.back()"
    />
    
    <div v-if="order" class="detail-content">
      <div class="status-section">
        <Steps :active="getStepActive()" active-color="#16a34a">
          <Step>提交订单</Step>
          <Step>付款成功</Step>
          <Step>商品发货</Step>
          <Step>交易完成</Step>
        </Steps>
      </div>
      
      <CellGroup inset title="订单状态">
        <Cell :title="statusInfo.label">
          <template #value>
            <Tag :color="statusInfo.color">{{ statusInfo.label }}</Tag>
          </template>
        </Cell>
      </CellGroup>

      <!-- 线下付款：支付单状态来自后端；财务确认前订单始终显示待付款 -->
      <CellGroup v-if="payment" inset title="付款信息">
        <Cell title="付款渠道" :value="payment?.guidance?.channelLabel || '—'" />
        <Cell title="应付金额" :value="`¥${payment?.amount ?? totalAmount}`" value-class="amount-value" />
        <Cell title="支付单状态">
          <template #value>
            <Tag :color="payment?.status === 'CONFIRMED' ? 'var(--success-500)' : (payment?.status === 'CANCELLED' ? 'var(--text-3)' : 'var(--warning-500)')">
              {{ paymentStatusText }}
            </Tag>
          </template>
        </Cell>
        <Cell v-if="payment?.status === 'PENDING'" title="提示" value="已提交付款意向，待财务确认收款" />
        <Cell title="发起时间" :value="fmtTime(payment?.createdAt)" />
        <Cell v-if="payment?.confirmedAt" title="确认时间" :value="fmtTime(payment?.confirmedAt)" />
      </CellGroup>
      <CellGroup v-else-if="currentStatus === 'pending'" inset title="付款信息">
        <Cell title="支付状态" value="尚未发起付款" />
        <Cell title="提示" value="点击「立即付款」查看线下付款指引" />
      </CellGroup>

      <CellGroup v-if="tracking" inset title="物流信息">
        <Cell title="物流公司" :value="tracking.logisticsCompany || '—'" />
        <Cell title="运单号" :value="tracking.trackingNo || '—'" />
        <!-- 轨迹节点：真实数据需对接承运商，暂无时不编造 -->
        <Cell v-if="!logistics.length" title="物流轨迹" :value="tracking.traceTip || '暂无轨迹'" />
        <div v-else class="logistics-list">
          <div
            v-for="(item, index) in logistics"
            :key="index"
            class="logistics-item"
          >
            <div class="logistics-time">{{ item.time }}</div>
            <div class="logistics-content">{{ item.content }}</div>
          </div>
        </div>
      </CellGroup>
      
      <CellGroup inset title="收货信息">
        <Cell title="收货人" :value="receiver" />
        <Cell title="联系电话" :value="receiverPhone" />
        <Cell title="收货地址" :value="receiverAddress" />
      </CellGroup>
      
      <CellGroup inset title="商品信息">
        <div class="items-list">
          <div
            v-for="item in order.items"
            :key="item.id"
            class="item-row"
          >
            <Image
              v-if="item.productImage"
              :src="item.productImage"
              width="60"
              height="60"
              fit="cover"
            />
            <div v-else class="item-image-empty">
              <van-icon name="photo-o" size="20" color="var(--text-4)" />
            </div>
            <div class="item-info">
              <div class="item-name">{{ item.productName || '—' }}</div>
              <div class="item-quantity">x{{ item.quantity }}</div>
            </div>
            <div class="item-price">¥{{ Number(item.price ?? 0).toFixed(2) }}</div>
          </div>
        </div>
      </CellGroup>

      <CellGroup inset title="订单信息">
        <Cell title="订单编号" :value="order.orderNo || '—'" />
        <!-- 后端 OrderDetailDTO 的创建时间字段是 createdAt -->
        <Cell title="创建时间" :value="fmtTime(order.createdAt)" />
      </CellGroup>

      <CellGroup inset title="金额信息">
        <Cell title="商品金额" :value="`¥${productAmount.toFixed(2)}`" />
        <!-- 后端 DTO 没有运费字段，不展示"免运费"这类无来源文案 -->
        <Cell title="订单总额" :value="`¥${totalAmount.toFixed(2)}`" value-class="amount-value" />
      </CellGroup>
      
      <div class="action-buttons">
        <Button
          v-if="currentStatus === 'pending'"
          type="default"
          size="large"
          block
          @click="handleCancel"
        >
          取消订单
        </Button>
        <Button
          v-if="currentStatus === 'pending'"
          type="primary"
          size="large"
          block
          :loading="paySubmitting"
          @click="openPayDialog"
        >
          {{ payment?.status === 'PENDING' ? '查看付款指引' : '立即付款' }}
        </Button>
        <Button
          v-if="currentStatus === 'shipped'"
          type="primary"
          size="large"
          block
          @click="handleConfirmReceive"
        >
          确认收货
        </Button>
      </div>
    </div>

    <!-- 线下付款指引弹窗：只展示后端返回的状态，确认前不出现"已支付" -->
    <Popup
      v-model:show="paymentPopup"
      position="bottom"
      round
      :style="{ maxHeight: '85%' }"
      @closed="onPaymentPopupClosed"
    >
      <div class="pay-sheet">
        <div class="pay-sheet-title">{{ payment?.guidance?.title || '线下付款' }}</div>

        <div class="pay-sheet-amount">
          <span class="currency">¥</span>{{ payment?.amount ?? totalAmount }}
        </div>

        <div class="pay-sheet-row">
          <span class="label">订单编号</span>
          <span class="value">{{ payment?.orderNo || order?.orderNo }}</span>
        </div>
        <div class="pay-sheet-row">
          <span class="label">付款渠道</span>
          <span class="value">{{ payment?.guidance?.channelLabel || '—' }}</span>
        </div>
        <div class="pay-sheet-row">
          <span class="label">支付单状态</span>
          <Tag :color="payment?.status === 'CONFIRMED' ? 'var(--success-500)' : (payment?.status === 'CANCELLED' ? 'var(--text-3)' : 'var(--warning-500)')">
            {{ paymentStatusText }}
          </Tag>
        </div>

        <div v-if="payment?.guidance?.tips?.length" class="pay-tips">
          <div class="pay-tips-title">付款指引</div>
          <div v-for="(tip, index) in (payment?.guidance?.tips || [])" :key="index" class="pay-tip">
            {{ index + 1 }}. {{ tip }}
          </div>
        </div>

        <div class="pay-note">
          财务确认收款前，订单不会显示为已支付，请勿重复转账。
        </div>

        <div class="pay-sheet-actions">
          <Button
            type="primary"
            block
            :loading="refreshingPayment"
            :disabled="payment?.status !== 'PENDING'"
            @click="refreshPayment(false)"
          >
            刷新状态
          </Button>
          <Button block @click="paymentPopup = false">关闭</Button>
        </div>
      </div>
    </Popup>
  </div>
</template>

<style lang="scss" scoped>
.order-detail-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 20px;
}

.status-section {
  padding: 16px;
  background: var(--surface);
}

.logistics-list {
  padding: 12px;
  
  .logistics-item {
    padding: 8px 0;
    
    .logistics-time {
      font-size: 12px;
      color: var(--text-3);
    }
    
    .logistics-content {
      font-size: 14px;
      color: var(--text-1);
      margin-top: 4px;
    }
  }
}

.items-list {
  padding: 12px;
  
  .item-row {
    display: flex;
    align-items: center;
    padding: 8px 0;

    .item-image-empty {
      width: 60px;
      height: 60px;
      border-radius: var(--radius-xs);
      background: var(--surface-hover);
      display: flex;
      align-items: center;
      justify-content: center;
      flex-shrink: 0;
    }

    .item-info {
      flex: 1;
      margin-left: 12px;
      
      .item-name {
        font-size: 14px;
        color: var(--text-1);
      }
      
      .item-spec {
        font-size: 12px;
        color: var(--text-3);
        margin-top: 2px;
      }
      
      .item-quantity {
        font-size: 12px;
        color: var(--text-3);
        margin-top: 2px;
      }
    }
    
    .item-price {
      font-size: 14px;
      color: var(--text-1);
    }
  }
}

.amount-value {
  color: var(--danger-500);
  font-weight: 600;
}

.action-buttons {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pay-sheet {
  padding: 20px 16px 24px;

  .pay-sheet-title {
    font-size: 16px;
    font-weight: 600;
    color: var(--text-1);
    text-align: center;
  }

  .pay-sheet-amount {
    margin: 16px 0;
    text-align: center;
    font-size: 30px;
    font-weight: 700;
    color: var(--danger-500);

    .currency {
      font-size: 18px;
      margin-right: 2px;
    }
  }

  .pay-sheet-row {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 8px 0;
    font-size: 14px;

    .label {
      color: var(--text-3);
    }

    .value {
      color: var(--text-1);
      max-width: 65%;
      text-align: right;
      word-break: break-all;
    }
  }

  .pay-tips {
    margin-top: 16px;
    padding: 12px;
    background: var(--surface-sunken);
    border-radius: var(--radius-control);

    .pay-tips-title {
      font-size: 14px;
      font-weight: 600;
      color: var(--text-1);
      margin-bottom: 6px;
    }

    .pay-tip {
      font-size: 13px;
      line-height: 1.7;
      color: var(--text-2);
    }
  }

  .pay-note {
    margin-top: 12px;
    font-size: 12px;
    color: var(--text-3);
  }

  .pay-sheet-actions {
    margin-top: 20px;
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
}
</style>