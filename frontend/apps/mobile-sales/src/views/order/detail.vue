<template>
  <div class="page">
    <van-nav-bar title="订单详情" left-arrow @click-left="router.back()" />

    <van-empty v-if="!loading && !detail" description="订单不存在或无权查看" />

    <div v-if="detail" class="detail-content">
      <div class="status-card">
        <van-icon :name="statusIcon(detail.status)" size="30" />
        <div class="status-text">{{ detail.statusName }}</div>
        <div class="status-desc">{{ statusDesc(detail.status) }}</div>
      </div>

      <van-cell-group inset title="订单信息">
        <van-cell title="订单编号" :value="detail.orderNo" />
        <van-cell title="下单日期" :value="detail.orderDate" />
        <van-cell title="业务员" :value="salesmanText" />
        <van-cell title="制单人" :value="detail.creatorName" />
        <van-cell title="备注" :value="detail.remark" />
      </van-cell-group>

      <van-cell-group inset title="客户信息">
        <van-cell title="客户" :value="detail.customerName" />
        <van-cell title="联系电话" :value="detail.contactPhone" />
        <van-cell title="收货人" :value="detail.receiverName" />
        <van-cell title="收货地址" :value="detail.shippingAddress" />
      </van-cell-group>

      <van-cell-group inset title="商品明细">
        <div v-if="detail.items.length" class="item-list">
          <div v-for="(it, idx) in detail.items" :key="it.id || idx" class="item">
            <div class="item-main">
              <div class="item-name">{{ it.productName }}</div>
              <div class="item-spec">{{ it.specification }}</div>
            </div>
            <div class="item-right">
              <div class="item-amount">¥{{ it.amount }}</div>
              <div class="item-qty">¥{{ it.unitPrice }} × {{ it.quantity }}{{ it.unit }}</div>
            </div>
          </div>
        </div>
        <van-cell v-else title="暂无明细" />
      </van-cell-group>

      <van-cell-group inset title="费用明细">
        <van-cell title="商品金额" :value="detail.productAmount" />
        <van-cell title="优惠金额" :value="detail.discountAmount" />
        <van-cell title="其他费用" :value="detail.otherFee" />
        <van-cell title="订单总额" :value="detail.billAmount" value-class="total-amount" />
        <van-cell title="已收金额" :value="detail.receivedAmount" />
      </van-cell-group>

      <van-cell-group v-if="canViewOutbounds" inset title="出库单">
        <van-cell
          v-for="o in outbounds"
          :key="o.id"
          :title="o.outboundNo || '—'"
          :label="`${fmtDate(o.outboundDate)}${o.generationMethod ? ' · ' + o.generationMethod : ''}`"
        >
          <template #value>
            <van-button
              v-if="Number(o.status) === 0 && canSubmitOutbound"
              size="mini"
              type="primary"
              plain
              :loading="outboundSubmittingId === String(o.id)"
              @click.stop="submitOutbound(o)"
            >
              提交审批
            </van-button>
            <span v-else>{{ o.statusDesc || statusOfOutbound(o.status) }}</span>
          </template>
        </van-cell>
        <van-cell v-if="!outbounds.length" title="暂无出库单" />
        <van-cell
          v-if="canCreateOutbound"
          title="说明"
          label="生成的出库单为草稿，需提交审批后才能出库"
        />
      </van-cell-group>

      <van-cell-group v-if="canViewReceipts" inset title="收款信息">
        <van-cell
          v-for="r in receipts"
          :key="r.id"
          :title="r.receiptNo || '—'"
          :value="`¥${money(r.receiptAmount)}`"
          :label="`${fmtDate(r.receiptDate)} · ${r.statusDesc || statusOfReceipt(r.status)}`"
        />
        <van-cell v-if="!receipts.length" title="暂无收款记录" />
      </van-cell-group>

      <p v-if="!canPrint && !canSubmit && !canCancel && !canCreateOutbound && !canCopyOrder" class="readonly-tip">
        当前角色没有可用的订单操作权限
      </p>
    </div>

    <div v-if="detail && (canPrint || canSubmit || canCancel || canCreateOutbound || canCopyOrder)" class="action-bar">
      <van-button
        v-if="canPrint"
        size="small"
        plain
        type="primary"
        @click="printRef?.open()"
      >
        打印
      </van-button>
      <van-button
        v-if="canCopyOrder"
        size="small"
        plain
        type="primary"
        @click="copyOrder"
      >
        再来一单
      </van-button>
      <van-button
        v-if="canSubmit"
        size="small"
        type="primary"
        :loading="acting"
        @click="onSubmit"
      >
        提交审核
      </van-button>
      <van-button
        v-if="canCreateOutbound"
        size="small"
        type="primary"
        :loading="creatingOutbound"
        :disabled="creatingOutbound"
        @click="onCreateOutbound"
      >
        生成出库单
      </van-button>
      <van-button
        v-if="canCancel"
        size="small"
        plain
        type="danger"
        :loading="acting"
        @click="onCancel"
      >
        取消作业
      </van-button>
    </div>

    <PrintSelectDialog
      ref="printRef"
      page-code="sale"
      :document-id="orderId"
      :document-no="detail?.orderNo"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onActivated, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showDialog, showToast } from 'vant'
import { api, unwrap, pageRecords } from '@/api'
import { useUserStore } from '@/stores/user'
import PrintSelectDialog from '@/components/PrintSelectDialog.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/** 雪花 ID 全程字符串 */
const orderId = computed(() => String(route.params.id ?? ''))

/** 销售订单状态：0草稿 1待审核 2待发货 3部分发货 4发货完成 5交易完成 6已取消 */
const STATUS_TEXT: Record<number, string> = {
  0: '草稿',
  1: '待审核',
  2: '待发货',
  3: '部分发货',
  4: '发货完成',
  5: '交易完成',
  6: '已取消'
}

const STATUS_ICON: Record<number, string> = {
  0: 'edit',
  1: 'clock-o',
  2: 'todo-list-o',
  3: 'logistics',
  4: 'logistics',
  5: 'passed',
  6: 'close'
}

const STATUS_DESC: Record<number, string> = {
  0: '订单草稿，尚未提交',
  1: '等待审核',
  2: '已审核，等待发货',
  3: '部分商品已发货',
  4: '商品已全部发出',
  5: '交易完成',
  6: '订单已取消'
}

/** 收款单状态：0草稿 1待审批 2已审批 3已拒绝 4待核销 5核销中 6已核销 7已完成 8已取消 */
const RECEIPT_STATUS: Record<number, string> = {
  0: '草稿',
  1: '待审批',
  2: '已审批',
  3: '已拒绝',
  4: '待核销',
  5: '核销中',
  6: '已核销',
  7: '已完成',
  8: '已取消'
}

const statusOfReceipt = (s: any) => RECEIPT_STATUS[Number(s)] || '—'

/** 出库单状态：OutboundStatus 枚举 */
const OUTBOUND_STATUS: Record<number, string> = {
  0: '草稿',
  1: '待审批',
  2: '已审批',
  3: '待拣货',
  4: '拣货中',
  5: '已拣货',
  6: '待打包',
  7: '打包中',
  8: '已打包',
  9: '待发货',
  10: '已发货',
  11: '已完成',
  12: '已取消'
}
const statusOfOutbound = (s: any) => OUTBOUND_STATUS[Number(s)] || '—'

const detail = ref<any>(null)
const receipts = ref<any[]>([])
const outbounds = ref<any[]>([])
const loading = ref(false)
const acting = ref(false)
const creatingOutbound = ref(false)
const printRef = ref<any>(null)

/**
 * 打印入口：本地预览只需要 print:format:view（后端 render 接口的守卫），
 * 没有打印链/模板权限时仍可预览，只是不能远程打印。
 */
const canPrint = computed(
  () =>
    userStore.hasPermission('print:format:view') ||
    (userStore.hasPermission('print:task:execute') &&
      userStore.hasPermission('print:template:list') &&
      userStore.hasPermission('print:chain:list'))
)
/** 后端 submit 只接受草稿(0) */
const canSubmit = computed(
  () => Number(detail.value?.status) === 0 && userStore.hasPermission('sale:order:submit')
)
/** 后端 cancel 接受状态 0~3 */
const canCancel = computed(() => {
  const s = Number(detail.value?.status)
  return s >= 0 && s <= 3 && userStore.hasPermission('sale:order:cancel')
})
/** 收款单详情守卫是 finance:receipt:detail，销售员没有；无权限不请求也不展示 */
const canViewReceipts = computed(() => userStore.hasPermission('finance:receipt:detail'))

/**
 * 出库单：列表看 sale:outbound:detail；生成要求订单已审批且仍有待发量。
 * 2=待发货、3=部分发货 才可能有未清数量；4/5 已发完，点后端也只会报「没有待出库明细」。
 */
const canViewOutbounds = computed(() => userStore.hasPermission('sale:outbound:detail'))
const canCreateOutbound = computed(() => {
  const s = Number(detail.value?.status)
  return [2, 3].includes(s) && userStore.hasPermission('sale:outbound:create')
})
/** 草稿出库单可提交审批；审批/发货由主管与仓库执行 */
const canSubmitOutbound = computed(() => userStore.hasPermission('sale:outbound:submit'))
/** 再来一单：复用原单开新单 */
const canCopyOrder = computed(() => userStore.hasPermission('sale:order:create'))
const outboundSubmittingId = ref('')

/** 新建订单的后端目前不落 salesman_name 快照，本人经手时用当前账号昵称兜底 */
const salesmanText = computed(() => {
  const d = detail.value
  if (!d) return '—'
  if (d.salesmanName && d.salesmanName !== '—') return d.salesmanName
  return String(d.salesmanId) === String(userStore.user?.id)
    ? (userStore.user?.nickname || '—')
    : '—'
})

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isFinite(n) ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2 }) : '—'
}

const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

const statusDesc = (s: any) => STATUS_DESC[Number(s)] || ''
const statusIcon = (s: any) => STATUS_ICON[Number(s)] || 'todo-list-o'

const loadDetail = async () => {
  loading.value = true
  try {
    const o: any = unwrap(await api.order.detail(orderId.value))
    if (!o) {
      detail.value = null
      return
    }
    const items = Array.isArray(o.items) ? o.items : []
    detail.value = {
      status: o.status ?? null,
      statusName: o.statusName || STATUS_TEXT[Number(o.status)] || '—',
      orderNo: dash(o.orderNo),
      orderDate: fmtDate(o.orderDate),
      salesmanId: o.salesmanId ?? null,
      salesmanName: dash(o.salesmanName),
      creatorName: dash(o.creatorName),
      remark: dash(o.remark),
      customerId: o.customerId ?? null,
      customerName: dash(o.customerName),
      contactPhone: dash(o.contactPhone),
      receiverName: dash(o.receiverName),
      shippingAddress: dash(o.shippingAddress),
      productAmount: money(o.productAmount),
      discountAmount: money(o.discountAmount),
      otherFee: money(o.otherFee),
      billAmount: money(o.billAmount),
      receivedAmount: money(o.receivedAmount),
      items: items.map((it: any) => ({
        id: it.id ?? null,
        productName: dash(it.productName),
        specification: dash(it.specification),
        unit: it.unit ? String(it.unit) : '',
        quantity: it.quantity ?? 0,
        unitPrice: money(it.unitPrice),
        amount: money(it.amount)
      }))
    }
  } catch {
    detail.value = null
  } finally {
    loading.value = false
  }
}

/** 订单收款单：接口可能返回数组或分页对象；无权限不请求 */
const loadReceipts = async () => {
  if (!canViewReceipts.value) {
    receipts.value = []
    return
  }
  try {
    const rv: any = unwrap(await api.receipt.byOrder(orderId.value))
    receipts.value = Array.isArray(rv) ? rv : pageRecords(rv)
  } catch {
    receipts.value = []
  }
}

/** 订单已生成的出库单；后端直接返回列表 */
const loadOutbounds = async () => {
  if (!canViewOutbounds.value) {
    outbounds.value = []
    return
  }
  try {
    const rv: any = unwrap(await api.outbound.byOrder(orderId.value))
    outbounds.value = Array.isArray(rv) ? rv : pageRecords(rv)
  } catch {
    outbounds.value = []
  }
}

const errMsg = (e: any) => {
  if (e?.response?.status === 403) {
    return e?.response?.data?.message || '当前角色没有该操作权限'
  }
  return e?.response?.data?.message || '操作失败，请稍后重试'
}

const onSubmit = async () => {
  if (acting.value) return
  const ok = await showDialog({
    title: '提交审核',
    message: '确认提交该订单审核？',
    showCancelButton: true,
    confirmButtonText: '提交',
    cancelButtonText: '取消'
  })
    .then(() => true)
    .catch(() => false)
  if (!ok) return
  acting.value = true
  try {
    await api.order.submit(orderId.value)
    showToast({ type: 'success', message: '已提交审核' })
    await loadDetail()
  } catch (e: any) {
    showToast(errMsg(e))
  } finally {
    acting.value = false
  }
}

const onCancel = async () => {
  if (acting.value) return
  const ok = await showDialog({
    title: '取消作业',
    message: '确认取消该订单？取消后不可恢复。',
    confirmButtonText: '取消订单',
    cancelButtonText: '再想想'
  })
    .then(() => true)
    .catch(() => false)
  if (!ok) return
  acting.value = true
  try {
    await api.order.cancel(orderId.value)
    showToast({ type: 'success', message: '订单已取消' })
    await loadDetail()
  } catch (e: any) {
    showToast(errMsg(e))
  } finally {
    acting.value = false
  }
}

/** 按订单未出库数量生成一张草稿出库单（重复点击不会重复占用已生成的量） */
const onCreateOutbound = async () => {
  if (creatingOutbound.value) return
  const ok = await showDialog({
    title: '生成出库单',
    message: '按该订单的未出库数量生成一张草稿出库单？',
    showCancelButton: true,
    confirmButtonText: '生成',
    cancelButtonText: '取消'
  })
    .then(() => true)
    .catch(() => false)
  if (!ok) return
  creatingOutbound.value = true
  try {
    const res: any = unwrap(await api.outbound.createFromOrder(orderId.value)) || {}
    let submitFailed = ''
    if (canSubmitOutbound.value && Number(res.status) === 0 && res.id) {
      const submitNow = await showDialog({
        title: '提交出库单',
        message: `已生成草稿出库单${res.outboundNo ? ` ${res.outboundNo}` : ''}，是否立即提交审批？`,
        showCancelButton: true,
        confirmButtonText: '提交审批',
        cancelButtonText: '稍后'
      })
        .then(() => true)
        .catch(() => false)
      if (submitNow) {
        try {
          await api.outbound.submit(String(res.id))
        } catch (e: any) {
          submitFailed = errMsg(e)
        }
      }
    }
    if (submitFailed) {
      showToast(`出库单已生成，但提交失败：${submitFailed}`)
    } else {
      showToast({
        type: 'success',
        message: res.outboundNo ? `已生成出库单 ${res.outboundNo}` : '已生成草稿出库单'
      })
    }
    await loadOutbounds()
  } catch (e: any) {
    showToast(errMsg(e))
  } finally {
    creatingOutbound.value = false
  }
}

const submitOutbound = async (outbound: any) => {
  if (outboundSubmittingId.value) return
  const ok = await showDialog({
    title: '提交出库单',
    message: `确认提交出库单 ${outbound.outboundNo || ''} 审批？`,
    showCancelButton: true,
    confirmButtonText: '提交',
    cancelButtonText: '取消'
  })
    .then(() => true)
    .catch(() => false)
  if (!ok) return
  outboundSubmittingId.value = String(outbound.id)
  try {
    await api.outbound.submit(String(outbound.id))
    showToast({ type: 'success', message: '出库单已提交审批' })
    await loadOutbounds()
  } catch (e: any) {
    showToast(errMsg(e))
  } finally {
    outboundSubmittingId.value = ''
  }
}

const copyOrder = () => {
  router.push({ path: '/order/create', query: { copyFrom: orderId.value } })
}

// 权限码晚于页面到达时，补拉一次收款/出库信息
watch(canViewReceipts, (allowed) => {
  if (allowed) loadReceipts()
})
watch(canViewOutbounds, (allowed) => {
  if (allowed) loadOutbounds()
})

// App.vue 用 keep-alive 缓存页面；用 activated 保证每次进入（含切换不同订单）都重新取数
onActivated(() => {
  loadDetail()
  loadReceipts()
  loadOutbounds()
})
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 24px;
}

.detail-content {
  padding-bottom: 20px;
}

.status-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 24px;
  margin-bottom: 12px;
  background: linear-gradient(135deg, var(--brand-500) 0%, var(--brand-600) 100%);
  color: #fff;

  .status-text {
    font-size: 18px;
    font-weight: 500;
    margin-top: 8px;
  }

  .status-desc {
    font-size: 12px;
    opacity: 0.85;
    margin-top: 4px;
  }
}

.item-list {
  padding: 4px 0;
}

.item {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 16px;
  border-bottom: 1px solid var(--border-subtle);

  &:last-child {
    border-bottom: none;
  }

  .item-main {
    flex: 1;
    min-width: 0;
  }

  .item-name {
    font-size: 14px;
    color: var(--text-1);
  }

  .item-spec {
    margin-top: 2px;
    font-size: 12px;
    color: var(--text-2);
  }

  .item-right {
    text-align: right;
  }

  .item-amount {
    font-size: 14px;
    font-weight: 600;
    color: var(--text-1);
  }

  .item-qty {
    margin-top: 2px;
    font-size: 12px;
    color: var(--text-2);
  }
}

:deep(.total-amount) {
  color: var(--danger-500);
  font-weight: 600;
}

.readonly-tip {
  margin: 16px;
  font-size: 12px;
  color: var(--text-3);
  text-align: center;
}

.action-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 10px;
  padding: 10px 12px calc(10px + env(safe-area-inset-bottom, 0px));
  background: var(--surface);
  box-shadow: 0 -2px 12px rgba(15, 23, 42, 0.06);
  z-index: 20;
}

// 底部固定操作条留出安全距离（按两行按钮预留，无操作条时多出的空白不影响阅读）
.page {
  padding-bottom: calc(116px + env(safe-area-inset-bottom, 0px));
}
</style>
