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
        <van-cell title="业务员" :value="detail.salesmanName" />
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

      <van-cell-group inset title="收款信息">
        <van-cell
          v-for="r in receipts"
          :key="r.id"
          :title="r.receiptNo || '—'"
          :value="`¥${money(r.receiptAmount)}`"
          :label="`${fmtDate(r.receiptDate)} · ${r.statusDesc || statusOfReceipt(r.status)}`"
        />
        <van-cell v-if="!receipts.length" title="暂无收款记录" />
      </van-cell-group>

      <p class="readonly-tip">本页仅供查看，审批与收款操作请在管理端完成</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onActivated, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, unwrap, pageRecords } from '@/api'

const route = useRoute()
const router = useRouter()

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

const detail = ref<any>(null)
const receipts = ref<any[]>([])
const loading = ref(false)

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
  const id = String(route.params.id)
  try {
    const o: any = unwrap(await api.order.detail(id))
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

/** 订单收款单：接口可能返回数组或分页对象；无权限/失败时静默 */
const loadReceipts = async () => {
  try {
    const rv: any = unwrap(await api.receipt.byOrder(String(route.params.id)))
    receipts.value = Array.isArray(rv) ? rv : pageRecords(rv)
  } catch {
    receipts.value = []
  }
}

// App.vue 用 keep-alive 缓存页面；用 activated 保证每次进入（含切换不同订单）都重新取数
onActivated(() => {
  loadDetail()
  loadReceipts()
})
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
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
  background: linear-gradient(135deg, var(--brand-500, #2f6bff) 0%, #1f55e0 100%);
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
  border-bottom: 1px solid #f1f5f9;

  &:last-child {
    border-bottom: none;
  }

  .item-main {
    flex: 1;
    min-width: 0;
  }

  .item-name {
    font-size: 14px;
    color: var(--text-1, #0f172a);
  }

  .item-spec {
    margin-top: 2px;
    font-size: 12px;
    color: var(--text-2, #475569);
  }

  .item-right {
    text-align: right;
  }

  .item-amount {
    font-size: 14px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }

  .item-qty {
    margin-top: 2px;
    font-size: 12px;
    color: var(--text-2, #475569);
  }
}

:deep(.total-amount) {
  color: #ee0a24;
  font-weight: 600;
}

.readonly-tip {
  margin: 16px;
  font-size: 12px;
  color: #64748b;
  text-align: center;
}
</style>
