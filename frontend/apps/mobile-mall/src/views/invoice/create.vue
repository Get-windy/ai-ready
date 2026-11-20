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
import { invoiceApi, readRecords, readErrorMessage } from '@/api/afterSale'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

/** 只有已付款之后的状态才允许申请开票（PENDING_PAYMENT / CANCELLED 由后端同样拒绝） */
const APPLICABLE_ORDER_STATUS = ['PAID', 'APPROVED', 'SHIPPED', 'COMPLETED']

const orderStatusLabelMap: Record<string, string> = {
  PENDING_PAYMENT: '待付款',
  PAID: '待发货',
  APPROVED: '待发货',
  SHIPPED: '待收货',
  COMPLETED: '已完成',
  CANCELLED: '已取消'
}

const form = ref({
  orderId: '',
  invoiceType: 'NORMAL' as 'NORMAL' | 'SPECIAL',
  title: '',
  taxNo: '',
  bankAccount: '',
  addressPhone: '',
  email: ''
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

const isSpecial = computed(() => form.value.invoiceType === 'SPECIAL')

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

const statusLabel = (status?: string) => {
  if (status === 'PENDING') return '待开票'
  if (status === 'ISSUED') return '已开票'
  if (status === 'REJECTED') return '已驳回'
  return status || '未知状态'
}

const emailValid = (value: string) => /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(value)

const submit = async () => {
  if (!form.value.orderId) {
    showToast('请选择订单')
    return
  }
  if (!form.value.invoiceType) {
    showToast('请选择发票类型')
    return
  }
  if (!form.value.title.trim()) {
    showToast('请填写发票抬头')
    return
  }
  if (isSpecial.value && !form.value.taxNo.trim()) {
    showToast('专用发票需要填写纳税人识别号')
    return
  }
  if (!form.value.email.trim()) {
    showToast('请填写接收发票的邮箱')
    return
  }
  if (!emailValid(form.value.email.trim())) {
    showToast('邮箱格式不正确')
    return
  }

  submitting.value = true
  showLoadingToast({ message: '提交中...', forbidClick: true, duration: 0 })
  try {
    const res: any = await invoiceApi.create({
      orderId: form.value.orderId,
      invoiceType: form.value.invoiceType,
      title: form.value.title.trim(),
      taxNo: form.value.taxNo.trim() || undefined,
      bankAccount: form.value.bankAccount.trim() || undefined,
      addressPhone: form.value.addressPhone.trim() || undefined,
      email: form.value.email.trim()
    })
    closeToast()

    // 不伪造状态：展示后端返回的 status，开票金额以后端从订单取到的值为准
    const status = res?.data?.status || 'PENDING'
    const amount = Number(res?.data?.amount || 0).toFixed(2)
    await showDialog({
      title: '提交成功',
      message: `发票申请已提交，开票金额 ¥${amount}，当前状态：${statusLabel(status)}（${status}）。`
    }).catch(() => undefined)

    router.replace('/invoice')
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
    <NavBar title="申请开票" left-arrow @click-left="router.back()" />

    <div v-if="!userStore.isLoggedIn" class="state">
      <Empty description="登录后可申请开票">
        <Button type="primary" size="small" @click="router.push('/login?redirect=/invoice/create')">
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
        <Field v-if="selectedOrder" label="开票金额" readonly>
          <span class="amount">¥{{ Number(selectedOrder.totalAmount || 0).toFixed(2) }}</span>
        </Field>

        <Field label="发票类型">
          <RadioGroup v-model="form.invoiceType" direction="horizontal">
            <Radio name="NORMAL">普通发票</Radio>
            <Radio name="SPECIAL">专用发票</Radio>
          </RadioGroup>
        </Field>

        <Field
          v-model="form.title"
          label="发票抬头"
          placeholder="个人姓名或单位名称"
          maxlength="200"
          show-word-limit
        />

        <Field
          v-model="form.taxNo"
          label="税号"
          :placeholder="isSpecial ? '专用发票必填' : '选填'"
          maxlength="50"
        />

        <Field
          v-model="form.email"
          label="接收邮箱"
          type="email"
          placeholder="用于接收电子发票"
          maxlength="100"
        />

        <template v-if="isSpecial">
          <Field
            v-model="form.bankAccount"
            label="开户行及账号"
            placeholder="选填"
            maxlength="100"
          />
          <Field
            v-model="form.addressPhone"
            label="地址电话"
            placeholder="选填"
            maxlength="200"
          />
        </template>
      </CellGroup>

      <div class="tips">
        本期只登记开票申请，不直连税控系统：提交后状态为「待开票」，由财务开具后推进状态。
        开票金额由服务端按订单总额计算，不以页面填写为准。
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
          <Empty description="暂无可开票的订单（需已付款）" />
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
