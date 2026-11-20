<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import {
  NavBar,
  CellGroup,
  Field,
  RadioGroup,
  Radio,
  Button,
  Popup,
  Empty,
  Loading,
  showToast,
  showDialog,
  showLoadingToast,
  closeToast
} from 'vant'
import { api } from '@/api'
import { afterSaleApi, readRecords, readErrorMessage } from '@/api/afterSale'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

/** 只有已付款之后的状态才允许申请售后（PENDING_PAYMENT / CANCELLED 由后端同样拒绝） */
const APPLICABLE_ORDER_STATUS = ['PAID', 'APPROVED', 'SHIPPED', 'COMPLETED']

const orderStatusLabelMap: Record<string, string> = {
  PENDING_PAYMENT: '待付款',
  PAID: '待发货',
  APPROVED: '待发货',
  SHIPPED: '待收货',
  COMPLETED: '已完成',
  CANCELLED: '已取消'
}

const quickReasons = [
  '商品质量问题',
  '商品与描述不符',
  '尺寸/规格不合适',
  '收到商品破损',
  '少件/漏发'
]

const form = ref({
  orderId: '',
  type: 'RETURN' as 'RETURN' | 'EXCHANGE',
  reason: '',
  description: ''
})

const orders = ref<any[]>([])
const ordersLoading = ref(false)
const ordersError = ref('')
const ordersLoaded = ref(false)
const showOrderPicker = ref(false)

const submitting = ref(false)

const selectedOrder = computed(() =>
  orders.value.find((o) => String(o.id) === String(form.value.orderId)) || null
)

const loadOrders = async () => {
  ordersLoading.value = true
  ordersError.value = ''
  try {
    const res: any = await api.order.getList({ page: 1, size: 50 })
    orders.value = readRecords<any>(res).filter((o) => APPLICABLE_ORDER_STATUS.includes(o.orderStatus))
    ordersLoaded.value = true
  } catch (err: any) {
    ordersError.value = readErrorMessage(err, '订单加载失败，请稍后重试')
  } finally {
    ordersLoading.value = false
  }
}

const openOrderPicker = async () => {
  showOrderPicker.value = true
  if (!ordersLoaded.value && !ordersLoading.value) {
    await loadOrders()
  }
}

const chooseOrder = (order: any) => {
  form.value.orderId = String(order.id)
  showOrderPicker.value = false
}

const pickReason = (reason: string) => {
  form.value.reason = reason
}

const statusLabel = (status?: string) => {
  if (status === 'PENDING') return '待处理'
  if (status === 'PROCESSING') return '处理中'
  if (status === 'COMPLETED') return '已完成'
  if (status === 'REJECTED') return '已驳回'
  return status || '未知状态'
}

const submit = async () => {
  if (!form.value.orderId) {
    showToast('请选择订单')
    return
  }
  if (!form.value.type) {
    showToast('请选择售后类型')
    return
  }
  if (!form.value.reason.trim()) {
    showToast('请填写售后原因')
    return
  }

  submitting.value = true
  showLoadingToast({ message: '提交中...', forbidClick: true, duration: 0 })
  try {
    const res: any = await afterSaleApi.create({
      orderId: form.value.orderId,
      type: form.value.type,
      reason: form.value.reason.trim(),
      description: form.value.description.trim() || undefined
    })
    closeToast()

    // 不伪造状态：直接展示后端返回的 status 原文
    const status = res?.data?.status || 'PENDING'
    await showDialog({
      title: '提交成功',
      message: `售后申请已提交，当前状态：${statusLabel(status)}（${status}）。商家会尽快处理。`
    }).catch(() => undefined)

    router.replace('/after-sale')
  } catch (err: any) {
    closeToast()
    showToast(readErrorMessage(err, '提交失败，请稍后重试'))
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  if (!userStore.isLoggedIn) return
  loadOrders()
})
</script>

<template>
  <div class="apply-page">
    <NavBar title="申请售后" left-arrow @click-left="router.back()" />

    <div v-if="!userStore.isLoggedIn" class="state">
      <Empty description="登录后可申请售后">
        <Button type="primary" size="small" @click="router.push('/login?redirect=/after-sale/create')">
          去登录
        </Button>
      </Empty>
    </div>

    <template v-else>
      <CellGroup inset class="form-group">
        <Field
          label="订单"
          readonly
          is-link
          :model-value="selectedOrder ? selectedOrder.orderNo : ''"
          placeholder="请选择订单"
          @click="openOrderPicker"
        />
        <Field v-if="selectedOrder" label="订单金额" readonly>
          <span class="amount">¥{{ Number(selectedOrder.totalAmount || 0).toFixed(2) }}</span>
        </Field>

        <Field label="售后类型">
          <RadioGroup v-model="form.type" direction="horizontal">
            <Radio name="RETURN">退货</Radio>
            <Radio name="EXCHANGE">换货</Radio>
          </RadioGroup>
        </Field>

        <Field
          v-model="form.reason"
          label="售后原因"
          placeholder="请填写售后原因"
          maxlength="200"
          show-word-limit
        />

        <Field
          v-model="form.description"
          type="textarea"
          rows="3"
          autosize
          label="问题描述"
          placeholder="补充说明（选填）"
          maxlength="1000"
          show-word-limit
        />
      </CellGroup>

      <div class="quick-reasons">
        <div class="quick-title">常见原因</div>
        <div class="chips">
          <span
            v-for="reason in quickReasons"
            :key="reason"
            class="chip"
            :class="{ active: form.reason === reason }"
            @click="pickReason(reason)"
          >
            {{ reason }}
          </span>
        </div>
      </div>

      <div class="tips">
        提交后申请状态为「待处理」，请留意商家处理结果；退货物流与取件由商家另行联系，本页不发起物流。
      </div>

      <div class="submit-bar">
        <Button block type="primary" round :loading="submitting" :disabled="submitting" @click="submit">
          提交申请
        </Button>
      </div>
    </template>

    <Popup v-model:show="showOrderPicker" position="bottom" round :style="{ height: '70%' }">
      <div class="picker">
        <div class="picker-head">
          <span>选择订单</span>
          <span class="close" @click="showOrderPicker = false">关闭</span>
        </div>

        <div v-if="ordersLoading" class="picker-state">
          <Loading size="24px" vertical>加载中...</Loading>
        </div>
        <div v-else-if="ordersError" class="picker-state">
          <Empty :description="ordersError">
            <Button size="small" @click="loadOrders">重新加载</Button>
          </Empty>
        </div>
        <div v-else-if="orders.length === 0" class="picker-state">
          <Empty description="暂无可申请售后的订单（需已付款）" />
        </div>
        <div v-else class="picker-list">
          <div v-for="order in orders" :key="order.id" class="order-option" @click="chooseOrder(order)">
            <div class="opt-head">
              <span class="opt-no">{{ order.orderNo }}</span>
              <span class="amount">¥{{ Number(order.totalAmount || 0).toFixed(2) }}</span>
            </div>
            <div class="opt-sub">
              {{ orderStatusLabelMap[order.orderStatus] || order.orderStatus }} · {{ order.itemCount ?? 0 }} 件商品
            </div>
          </div>
        </div>
      </div>
    </Popup>
  </div>
</template>

<style lang="scss" scoped>
.apply-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: calc(90px + env(safe-area-inset-bottom, 0px));
}

.state {
  padding: 60px 20px;
  text-align: center;
}

.form-group {
  margin-top: 12px;
}

.amount {
  color: #ee0a24;
  font-weight: 600;
}

.quick-reasons {
  padding: 0 16px;
  margin-top: 12px;

  .quick-title {
    font-size: 13px;
    color: var(--text-3, #64748b);
    margin-bottom: 8px;
  }

  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }

  .chip {
    padding: 6px 12px;
    border-radius: 999px;
    background: var(--surface, #fff);
    border: 1px solid var(--border-1, #e2e8f0);
    font-size: 12px;
    color: var(--text-2, #334155);

    &.active {
      border-color: var(--brand-500, #2f6bff);
      color: var(--brand-500, #2f6bff);
      background: rgba(47, 107, 255, 0.06);
    }
  }
}

.tips {
  margin: 16px;
  font-size: 12px;
  line-height: 18px;
  color: var(--text-3, #64748b);
}

.submit-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  padding: 10px 16px calc(10px + env(safe-area-inset-bottom, 0px));
  background: var(--surface, #fff);
  box-shadow: 0 -2px 10px rgba(15, 23, 42, 0.06);
}

.picker {
  display: flex;
  flex-direction: column;
  height: 100%;

  .picker-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 16px;
    font-size: 16px;
    font-weight: 600;
    border-bottom: 1px solid var(--border-1, #eef2f7);

    .close {
      font-size: 14px;
      font-weight: 400;
      color: var(--brand-500, #2f6bff);
    }
  }

  .picker-state {
    flex: 1;
    display: flex;
    align-items: center;
    justify-content: center;
  }

  .picker-list {
    flex: 1;
    overflow-y: auto;
    padding: 8px 16px calc(16px + env(safe-area-inset-bottom, 0px));
  }

  .order-option {
    padding: 12px;
    margin-top: 8px;
    border: 1px solid var(--border-1, #eef2f7);
    border-radius: 8px;

    .opt-head {
      display: flex;
      align-items: center;
      justify-content: space-between;

      .opt-no {
        font-size: 14px;
        color: var(--text-1, #0f172a);
        word-break: break-all;
      }
    }

    .opt-sub {
      margin-top: 6px;
      font-size: 12px;
      color: var(--text-3, #64748b);
    }
  }
}
</style>
