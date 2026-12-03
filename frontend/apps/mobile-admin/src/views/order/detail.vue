<template>
  <div class="order-detail-page">
    <van-nav-bar
      title="订单详情"
      left-arrow
      @click-left="goBack"
    />

    <van-empty v-if="!loading && !orderDetail" description="订单不存在或无权查看" />

    <div class="detail-content" v-if="orderDetail">
      <div class="status-card">
        <div class="status-icon">
          <van-icon :name="getStatusIcon(orderDetail.status)" size="32" />
        </div>
        <div class="status-text">{{ orderDetail.statusName }}</div>
        <div class="status-desc">{{ getStatusDesc(orderDetail.status) }}</div>
      </div>

      <van-cell-group inset title="订单信息">
        <van-cell title="订单编号" :value="orderDetail.orderNo" />
        <van-cell title="订单日期" :value="orderDetail.orderDate" />
        <van-cell title="业务员" :value="orderDetail.salesmanName" />
        <van-cell title="制单人" :value="orderDetail.creatorName" />
        <van-cell title="备注" :value="orderDetail.remark" />
      </van-cell-group>

      <van-cell-group inset title="客户信息">
        <van-cell
          :title="orderDetail.customerName"
          :label="orderDetail.contactPhone"
          is-link
          @click="goCustomer"
        />
        <van-cell title="收货人" :value="orderDetail.receiverName" />
        <van-cell title="收货地址" :value="orderDetail.shippingAddress" is-link @click="openMap" />
      </van-cell-group>

      <van-cell-group inset title="商品明细">
        <div class="product-list">
          <div
            v-for="item in orderDetail.items"
            :key="item.id"
            class="product-item"
          >
            <van-image
              width="60"
              height="60"
              radius="4"
              :src="item.image || defaultProductImage"
            />
            <div class="product-info">
              <div class="product-name">{{ item.productName }}</div>
              <div class="product-spec">{{ item.specification }}</div>
              <div class="product-price">
                <span class="price">¥{{ item.unitPrice }}</span>
                <span class="quantity">x{{ item.quantity }}{{ item.unit }}</span>
              </div>
            </div>
            <div class="product-subtotal">¥{{ item.amount }}</div>
          </div>
          <van-cell v-if="!orderDetail.items.length" title="无明细" />
        </div>
      </van-cell-group>

      <van-cell-group inset title="费用明细">
        <van-cell title="商品金额" :value="orderDetail.productAmount" />
        <van-cell title="优惠金额" :value="orderDetail.discountAmount" />
        <van-cell title="其他费用" :value="orderDetail.otherFee" />
        <van-cell title="订单总额" :value="orderDetail.billAmount" value-class="total-amount" />
        <van-cell title="已收金额" :value="orderDetail.receivedAmount" />
      </van-cell-group>

      <!-- 单据流转：只渲染当前用户有权限、且当前状态后端确实允许的动作，无权限不占位 -->
      <van-cell-group v-if="hasAnyAction" inset title="订单操作">
        <div class="action-list">
          <van-button
            v-if="canSubmit"
            block
            round
            type="primary"
            :loading="acting === 'submit'"
            :disabled="!!acting"
            @click="handleSubmit"
          >
            提交审核
          </van-button>
          <van-button
            v-if="canAudit"
            block
            round
            type="success"
            :loading="acting === 'approve'"
            :disabled="!!acting"
            @click="handleApprove"
          >
            审核通过
          </van-button>
          <van-button
            v-if="canAudit"
            block
            round
            plain
            type="danger"
            :disabled="!!acting"
            @click="openReject"
          >
            拒绝
          </van-button>
          <van-button
            v-if="canShip"
            block
            round
            type="primary"
            :loading="acting === 'ship'"
            :disabled="!!acting"
            @click="handleShip"
          >
            确认发货
          </van-button>
          <van-button
            v-if="canPayment"
            block
            round
            type="primary"
            :disabled="!!acting"
            @click="openPayment"
          >
            登记收款
          </van-button>
          <van-button
            v-if="canCancel"
            block
            round
            plain
            type="danger"
            :loading="acting === 'cancel'"
            :disabled="!!acting"
            @click="handleCancel"
          >
            取消订单
          </van-button>
        </div>
      </van-cell-group>
    </div>

    <div v-if="orderDetail && canPrint" class="print-bar">
      <van-button block round type="primary" icon="printer" aria-label="打印订单" @click="printDialogRef?.open()">
        打印
      </van-button>
    </div>

    <PrintSelectDialog
      ref="printDialogRef"
      page-code="sale"
      :document-id="String(orderDetail?.id || '')"
      :document-no="orderDetail?.orderNo === '—' ? undefined : orderDetail?.orderNo"
    />

    <van-dialog
      v-model:show="rejectDialogVisible"
      title="拒绝订单"
      show-cancel-button
      :before-close="onRejectDialogClose"
    >
      <div class="action-dialog">
        <van-field
          v-model="rejectReason"
          type="textarea"
          rows="3"
          maxlength="200"
          show-word-limit
          placeholder="请输入拒绝原因（必填）"
        />
      </div>
    </van-dialog>

    <van-dialog
      v-model:show="paymentDialogVisible"
      title="登记收款"
      show-cancel-button
      :before-close="onPaymentDialogClose"
    >
      <div class="action-dialog">
        <van-field
          v-model="paymentAmount"
          type="number"
          label="收款金额"
          placeholder="请输入本次收款金额"
        />
        <div class="dialog-tip">
          订单总额 ¥{{ orderDetail?.billAmount }} · 已收 ¥{{ orderDetail?.receivedAmount }}
        </div>
      </div>
    </van-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showDialog, showToast } from 'vant'
import { api, unwrap } from '@/api'
import { useUserStore } from '@/stores/user'
import PrintSelectDialog from '@/components/PrintSelectDialog.vue'

const printDialogRef = ref<InstanceType<typeof PrintSelectDialog> | null>(null)

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const defaultProductImage = 'https://fastly.jsdelivr.net/npm/@vant/assets/ipad.jpeg'
const orderDetail = ref<any>(null)
const loading = ref(false)

/**
 * 权限：`/api/profile` 不返回权限码，store 里 permissions 恒为空，
 * 直接调 hasPermission 会永远 false、按钮永远不显示。这里拉一次当前用户权限
 * （PermissionController:36）并回填 store，之后统一走 userStore.hasPermission。
 */
const permissionCodes = ref<string[]>([])
const loadPermissions = async () => {
  try {
    const res: any = await api.user.getPermissions()
    const payload = unwrap(res)
    const list = Array.isArray(payload) ? payload.map((c: any) => String(c)) : []
    permissionCodes.value = list
    if (userStore.user) userStore.user.permissions = list
  } catch (e) {
    console.warn('[移动端订单详情] 权限加载失败', e)
  }
}
/** 租户超管在 UnifiedPermissionCacheService 里拿到的是通配符 "*"（不是逐个权限码） */
const hasPerm = (code: string) => {
  if (userStore.hasPermission(code)) return true
  return permissionCodes.value.includes(code) || permissionCodes.value.includes('*')
}

/**
 * 打印入口：本地预览只依赖 print:format:view（render 接口守卫），
 * 打印链/任务权限只影响「发送到打印客户端」，不再拿它们挡住整个入口。
 */
const canPrint = computed(
  () =>
    hasPerm('print:format:view') ||
    (hasPerm('print:task:execute') &&
      hasPerm('print:template:list') &&
      hasPerm('print:chain:list'))
)

/** 后端真实校验的状态（SaleOrderServiceImpl）：提交仅草稿；审批仅待审核；发货 2/3 */
const orderStatus = computed<number | null>(() => {
  const s = orderDetail.value?.status
  return s === null || s === undefined || s === '' ? null : Number(s)
})

const canSubmit = computed(() => orderStatus.value === 0 && hasPerm('sale:order:submit'))
const canAudit = computed(() => orderStatus.value === 1 && hasPerm('sale:order:approve'))
// SaleOrderController:251 的权限码是 sale:order:cancel（不是 delete）
const canCancel = computed(() => (orderStatus.value === 0 || orderStatus.value === 1) && hasPerm('sale:order:cancel'))
const canShip = computed(() => (orderStatus.value === 2 || orderStatus.value === 3) && hasPerm('sale:order:ship'))
const canPayment = computed(() => orderStatus.value === 4 && hasPerm('sale:order:payment'))
const hasAnyAction = computed(() => canSubmit.value || canAudit.value || canCancel.value || canShip.value || canPayment.value)

/** 当前动作：防重复点击，并驱动按钮 loading */
const acting = ref('')
const rejectDialogVisible = ref(false)
const rejectReason = ref('')
const paymentDialogVisible = ref(false)
const paymentAmount = ref('')

const getErrorMessage = (e: any, fallback: string) => {
  const data = e?.response?.data
  if (typeof data === 'string' && data.trim()) return data
  return data?.message || data?.msg || e?.message || fallback
}

/** 后端信封 success=false 时不算成功（HTTP 200 也不能当成功） */
const ensureOk = (res: any) => {
  if (res && res.success === false) throw new Error(res.message || '操作失败')
  return res
}

const confirmAction = async (message: string) => {
  try {
    await showDialog({ title: '确认操作', message, showCancelButton: true })
    return true
  } catch {
    return false
  }
}

const currentId = () => (orderDetail.value?.id == null ? '' : String(orderDetail.value.id))

/** 成功 → toast + 重新拉详情（状态以服务端为准，不在本地改） */
const runAction = async (key: string, request: () => Promise<any>, okText: string) => {
  acting.value = key
  try {
    ensureOk(await request())
    showToast({ type: 'success', message: okText })
    await loadDetail()
    return true
  } catch (e) {
    showToast(getErrorMessage(e, '操作失败'))
    return false
  } finally {
    acting.value = ''
  }
}

const handleSubmit = async () => {
  if (!(await confirmAction('确定提交该订单进行审核吗？'))) return
  await runAction('submit', () => api.order.submit(currentId()), '提交成功')
}

const handleApprove = async () => {
  if (!(await confirmAction('确定审核通过该订单吗？'))) return
  await runAction('approve', () => api.order.approve(currentId()), '审核通过')
}

const openReject = () => {
  rejectReason.value = ''
  rejectDialogVisible.value = true
}

/** before-close 返回 false 时不关闭，失败可继续修改原因 */
const onRejectDialogClose = async (action: string) => {
  if (action !== 'confirm') return true
  const reason = rejectReason.value.trim()
  if (!reason) {
    showToast('请输入拒绝原因')
    return false
  }
  const ok = await runAction('reject', () => api.order.reject(currentId(), reason), '已拒绝')
  if (ok) rejectReason.value = ''
  return ok
}

const handleCancel = async () => {
  if (!(await confirmAction('取消后不可恢复，确定取消该订单吗？'))) return
  await runAction('cancel', () => api.order.cancel(currentId()), '已取消')
}

const handleShip = async () => {
  const warehouseId = String(orderDetail.value?.warehouseId || '')
  if (!warehouseId) {
    showToast('该订单未指定发货仓库，请在 PC 端完成发货')
    return
  }
  if (!(await confirmAction('确定该订单已完成出库发货吗？'))) return
  await runAction('ship', () => api.order.ship(currentId(), warehouseId), '发货成功')
}

/** 未收金额：用原始数值算，不能用格式化后的 "58,000"（Number 会得到 NaN） */
const unpaidAmount = computed(() => {
  const bill = Number(orderDetail.value?.billAmountValue ?? 0)
  const received = Number(orderDetail.value?.receivedAmountValue ?? 0)
  const rest = bill - received
  return Number.isFinite(rest) ? Math.max(rest, 0) : 0
})

const openPayment = () => {
  paymentAmount.value = unpaidAmount.value > 0 ? String(unpaidAmount.value) : ''
  paymentDialogVisible.value = true
}

const onPaymentDialogClose = async (action: string) => {
  if (action !== 'confirm') return true
  const amount = Number(paymentAmount.value)
  if (!paymentAmount.value.trim() || !Number.isFinite(amount) || amount <= 0) {
    showToast('请输入大于 0 的收款金额')
    return false
  }
  const ok = await runAction('payment', () => api.order.payment(currentId(), amount), '收款已登记')
  if (ok) paymentAmount.value = ''
  return ok
}

/**
 * 2026-10-02 T5 接线：本页原先 `loadDetail()` 是**一整坨写死的假订单**，
 * 详情改读真实端点 `GET /api/erp/sale/order/{id}`（SaleOrderController:93）。
 *
 * 单据流转：早期版本把所有动作都删了；现在按后端真实端点补回，
 * 且**权限码 + 当前状态**双重校验后才渲染按钮（无权限/状态不允许就不占位）。
 * 状态口径以 SaleOrderServiceImpl 的校验为准：
 *   提交=仅草稿(0)；审核/拒绝=待审核(1)；发货=2/3；收款=发货完成(4)；取消=0/1。
 */
const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isFinite(n) ? n.toLocaleString() : '—'
}

/** 销售订单状态值域：0草稿 1待审核 2待发货 3部分发货 4发货完成 5交易完成 6已取消 */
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

const loadDetail = async () => {
  loading.value = true
  try {
    const o: any = unwrap(await api.order.getDetail(String(route.params.id)))
    if (!o) {
      orderDetail.value = null
      return
    }
    const items = Array.isArray(o.items) ? o.items : []
    orderDetail.value = {
      id: o.id,
      orderNo: dash(o.orderNo),
      status: o.status ?? null,
      statusName: dash(o.statusName),
      orderDate: dash(o.orderDate),
      salesmanName: dash(o.salesmanName),
      creatorName: dash(o.creatorName),
      remark: o.remark ? String(o.remark) : '无',
      customerId: o.customerId ?? null,
      // 发货必须传 warehouseId（SaleOrderController:262 为必填 RequestParam）
      warehouseId: o.warehouseId != null ? String(o.warehouseId) : '',
      customerName: dash(o.customerName),
      contactPhone: o.contactPhone ? String(o.contactPhone) : '',
      receiverName: dash(o.receiverName),
      shippingAddress: dash(o.shippingAddress),
      productAmount: money(o.productAmount),
      discountAmount: money(o.discountAmount),
      otherFee: money(o.otherFee),
      billAmount: money(o.billAmount),
      receivedAmount: money(o.receivedAmount),
      // 原始数值（money() 已转成带千分位的展示串，不能反算）
      billAmountValue: Number(o.billAmount ?? 0) || 0,
      receivedAmountValue: Number(o.receivedAmount ?? 0) || 0,
      items: items.map((it: any) => ({
        id: it.id,
        productName: dash(it.productName),
        specification: dash(it.specification),
        unit: it.unit ? String(it.unit) : '',
        // 数量可能是小数（换算单位），用原值不四舍五入
        quantity: it.quantity ?? 0,
        unitPrice: money(it.unitPrice),
        amount: money(it.amount),
        image: it.image || ''
      }))
    }
  } catch (e) {
    console.warn('[移动端订单详情] 加载失败', e)
    orderDetail.value = null
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadPermissions()
  loadDetail()
})

const getStatusIcon = (status: number) => STATUS_ICON[status] || 'todo-list-o'
const getStatusDesc = (status: number) => STATUS_DESC[status] || ''

const goBack = () => router.back()

const goCustomer = () => {
  if (!orderDetail.value?.customerId) {
    showToast('该订单没有关联客户')
    return
  }
  router.push(`/customer/${orderDetail.value.customerId}`)
}

const openMap = () => {
  const address = orderDetail.value?.shippingAddress
  if (!address || address === '—') {
    showToast('该订单没有收货地址')
    return
  }
  showDialog({
    title: '收货地址',
    message: address,
    confirmButtonText: '打开地图',
    showCancelButton: true
  }).then(() => {
    // 用关键词检索而不是 marker：`position=` 为空时 marker 链接是坏的（原先就写坏在这里）
    window.open(`https://uri.amap.com/search?keyword=${encodeURIComponent(address)}`, '_blank')
  }).catch(() => {})
}
</script>

<style scoped lang="scss">
.order-detail-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: calc(80px + env(safe-area-inset-bottom, 0px));
}

.print-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  padding: 10px 16px calc(10px + env(safe-area-inset-bottom, 0px));
  background: var(--surface);
  box-shadow: 0 -2px 12px rgba(15, 23, 42, 0.06);
  z-index: 10;
}

.status-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 24px;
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

.product-list {
  .product-item {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px;

    .product-info {
      flex: 1;
      min-width: 0;

      .product-name {
        font-size: 14px;
        color: var(--text-1);
      }

      .product-spec {
        font-size: 12px;
        color: var(--text-3);
        margin-top: 2px;
      }

      .product-price {
        margin-top: 4px;
        font-size: 12px;

        .price {
          color: var(--danger-500);
        }

        .quantity {
          color: var(--text-3);
          margin-left: 8px;
        }
      }
    }

    .product-subtotal {
      font-size: 14px;
      font-weight: 500;
      color: var(--text-1);
    }
  }
}

.action-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
}

.action-dialog {
  padding: 4px 0 8px;

  .dialog-tip {
    padding: 8px 16px 0;
    font-size: 12px;
    color: var(--text-3);
  }
}

:deep(.total-amount) {
  color: var(--danger-500);
  font-weight: 600;
}
</style>
