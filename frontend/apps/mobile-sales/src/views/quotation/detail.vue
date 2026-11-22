<template>
  <div class="page">
    <van-nav-bar title="报价详情" left-arrow @click-left="router.back()" />

    <van-loading v-if="loading && !detail" class="center-loading" vertical>加载中...</van-loading>

    <van-empty v-else-if="!detail" description="报价单加载失败">
      <van-button type="primary" size="small" @click="load">重新加载</van-button>
    </van-empty>

    <template v-else>
      <div class="header-card">
        <div class="header-top">
          <span class="title">{{ detail.title || detail.quotationNo || '报价单' }}</span>
          <van-tag :type="statusType" size="medium">
            {{ detail.statusDesc || statusText(detail.status) }}
          </van-tag>
        </div>
        <p class="no">{{ detail.quotationNo || '—' }}</p>
        <div class="header-foot">
          <span class="amount">¥{{ money(detail.finalAmount) }}</span>
          <span class="date">报价日期 {{ fmtDate(detail.quotationDate) }}</span>
        </div>
      </div>

      <van-cell-group inset title="基本信息">
        <van-cell title="报价单号" :value="detail.quotationNo || '—'" />
        <van-cell title="标题" :value="detail.title || '—'" />
        <van-cell title="客户" :value="detail.customerName || '—'" />
        <van-cell title="商机" :value="detail.opportunityName || '—'" />
        <van-cell v-if="detail.contactName" title="联系人" :value="detail.contactName" />
        <van-cell title="报价日期" :value="fmtDate(detail.quotationDate)" />
        <van-cell title="有效期" :value="`${fmtDate(detail.validFrom)} ~ ${fmtDate(detail.validTo)}`" />
        <van-cell title="销售员" :value="detail.salesPersonName || '—'" />
        <van-cell title="状态" :value="detail.statusDesc || statusText(detail.status)" />
        <van-cell title="金额合计" :value="`¥${money(detail.totalAmount)}`" />
        <van-cell
          title="优惠"
          :value="`${detail.discountRate != null ? `${detail.discountRate}% / ` : ''}¥${money(detail.discountAmount)}`"
        />
        <van-cell
          title="税额"
          :value="`${detail.taxRate != null ? `${detail.taxRate}% / ` : ''}¥${money(detail.taxAmount)}`"
        />
        <van-cell title="最终金额" :value="`¥${money(detail.finalAmount)}`" />
        <van-cell title="付款条款" :value="detail.paymentTerms || '—'" />
        <van-cell title="交付条款" :value="detail.deliveryTerms || '—'" />
        <van-cell v-if="detail.description" title="说明" :value="detail.description" />
        <van-cell v-if="detail.remark" title="备注" :value="detail.remark" />
      </van-cell-group>

      <div class="sub-title">报价明细</div>
      <div v-if="items.length" class="item-list">
        <div v-for="(it, idx) in items" :key="it.id || idx" class="item">
          <div class="item-head">
            <span class="item-name">
              {{ it.productName || it.productCode || `明细 ${idx + 1}` }}
            </span>
            <span class="item-total">¥{{ money(itemAmount(it)) }}</span>
          </div>
          <div class="item-sub">
            <span v-if="it.productSpec">{{ it.productSpec }}</span>
            <span>
              {{ qty(it.quantity) }}{{ it.productUnit ? ` ${it.productUnit}` : '' }}
              × ¥{{ money(it.unitPrice) }}
            </span>
            <span v-if="it.taxRate != null">税率 {{ it.taxRate }}%</span>
          </div>
          <p v-if="it.remark" class="item-remark">{{ it.remark }}</p>
        </div>
      </div>
      <van-empty v-else image-size="56" description="暂无报价明细" />
    </template>

    <div v-if="detail && showActions" class="footer">
      <van-button
        v-if="canSubmit"
        type="primary"
        block
        :loading="acting"
        @click="doSubmit"
      >
        提交审批
      </van-button>
      <van-button
        v-if="canSend"
        type="primary"
        block
        :loading="acting"
        @click="sendPickerVisible = true"
      >
        发送客户
      </van-button>
      <van-button
        v-if="canAccept"
        type="success"
        block
        :loading="acting"
        @click="doAccept"
      >
        客户已接受
      </van-button>
    </div>

    <van-action-sheet
      v-model:show="sendPickerVisible"
      :actions="sendActions"
      cancel-text="取消"
      title="选择发送方式"
      @select="onSendSelect"
    />
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onActivated } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, unwrap, pageRecords } from '@/api'

const route = useRoute()
const router = useRouter()
const id = computed(() => String(route.params.id ?? ''))

const STATUS_TEXT: Record<number, string> = {
  0: '草稿',
  1: '待审批',
  2: '已审批',
  3: '已发送',
  4: '已接受',
  5: '已拒绝',
  6: '已过期',
  7: '已转订单',
  8: '已取消'
}

const statusText = (s: any) => STATUS_TEXT[Number(s)] || '—'

const detail = ref<any>(null)
const items = ref<any[]>([])
const loading = ref(false)
const acting = ref(false)

const statusNum = computed(() => Number(detail.value?.status))
const statusType = computed<any>(() => {
  const n = statusNum.value
  if (n === 1) return 'warning'
  if (n === 3) return 'primary'
  if (n === 4 || n === 7) return 'success'
  if (n === 5 || n === 6 || n === 8) return 'danger'
  return 'default'
})

const canSubmit = computed(() => statusNum.value === 0)
// 只有已审批（2）才允许发送客户；待审批（1）发送会被后端按状态拒绝
const canSend = computed(() => statusNum.value === 2)
const canAccept = computed(() => statusNum.value === 3)
const showActions = computed(() => canSubmit.value || canSend.value || canAccept.value)

const errMsg = (e: any) => e?.response?.data?.message || e?.message || '操作失败'

const money = (v: any) =>
  v === null || v === undefined || v === ''
    ? '0.00'
    : Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const qty = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))
const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

/** 明细行金额：优先后端行合计，缺失时用单价×数量兜底 */
const itemAmount = (it: any) => {
  if (it?.lineTotal != null) return it.lineTotal
  if (it?.lineAmount != null) return it.lineAmount
  const price = Number(it?.unitPrice)
  const quantity = Number(it?.quantity)
  if (Number.isFinite(price) && Number.isFinite(quantity)) return price * quantity
  return null
}

const loadItems = async () => {
  items.value = []
  try {
    const res = await api.quotation.items(id.value)
    const d = unwrap(res)
    items.value = Array.isArray(d) ? d : pageRecords(res)
  } catch {
    // 明细失败时保留空状态，详情主信息仍可用
  }
}

const load = async () => {
  if (!id.value) return
  loading.value = true
  try {
    const res = await api.quotation.detail(id.value)
    detail.value = unwrap(res) || null
    if (detail.value) await loadItems()
  } catch (e: any) {
    detail.value = null
    showToast(errMsg(e) || '报价单加载失败')
  } finally {
    loading.value = false
  }
}

const runAction = async (fn: () => Promise<unknown>, successText: string) => {
  if (acting.value) return
  acting.value = true
  try {
    await fn()
    showToast(successText)
    await load()
  } catch (e: any) {
    showToast(errMsg(e))
  } finally {
    acting.value = false
  }
}

const doSubmit = () => runAction(() => api.quotation.submit(id.value), '已提交审批')
const doAccept = () => runAction(() => api.quotation.accept(id.value), '已标记为客户接受')

/** 后端 POST /{id}/send 的 method 为必填，取值与 PC 端 SentMethod 字典对齐 */
const sendPickerVisible = ref(false)
const sendActions = [
  { name: '邮件', method: 'email' },
  { name: '微信', method: 'wechat' },
  { name: '短信', method: 'sms' },
  { name: '传真', method: 'fax' },
  { name: '人工送达', method: 'hand_delivery' },
  { name: '在线查看', method: 'online' }
]
const onSendSelect = (action: { method: string }) => {
  sendPickerVisible.value = false
  runAction(() => api.quotation.send(id.value, action.method), '已发送客户')
}

// keep-alive 下二次进入 onMounted 不会执行，用 onActivated 保证每次进入/切换报价都刷新
onActivated(load)
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 96px;
}

.center-loading {
  padding: 60px 0;
}

.header-card {
  margin: 12px;
  background: #fff;
  border-radius: 12px;
  padding: 16px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .header-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  .title {
    flex: 1;
    font-size: 16px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }

  .no {
    margin: 6px 0 0;
    font-size: 12px;
    color: var(--text-2, #475569);
  }

  .header-foot {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
    margin-top: 12px;

    .amount {
      font-size: 18px;
      font-weight: 600;
      color: var(--brand-500, #2f6bff);
    }

    .date {
      font-size: 12px;
      color: var(--text-2, #475569);
    }
  }
}

.sub-title {
  margin: 18px 16px 8px;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
}

.item-list {
  margin: 0 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.item {
  background: #fff;
  border-radius: 12px;
  padding: 12px 14px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .item-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }

  .item-name {
    flex: 1;
    font-size: 14px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }

  .item-total {
    font-size: 14px;
    font-weight: 600;
    color: var(--brand-500, #2f6bff);
  }

  .item-sub {
    display: flex;
    flex-wrap: wrap;
    gap: 8px 12px;
    margin-top: 6px;
    font-size: 12px;
    color: var(--text-2, #475569);
  }

  .item-remark {
    margin: 6px 0 0;
    font-size: 12px;
    color: var(--text-2, #475569);
  }
}

.footer {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  padding: 10px 12px calc(10px + env(safe-area-inset-bottom, 0px));
  background: #fff;
  box-shadow: 0 -2px 12px rgba(15, 23, 42, 0.06);
}
</style>
