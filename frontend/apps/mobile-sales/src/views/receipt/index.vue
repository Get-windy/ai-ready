<template>
  <div class="page">
    <van-nav-bar title="回款/收款" left-arrow @click-left="router.back()" />

    <p class="scope-tip">仅显示当前账号有权限查看的收款单</p>

    <van-empty
      v-if="forbidden"
      image="error"
      description="当前角色没有回款查看权限"
    />

    <template v-else>
      <van-search
        v-model="keyword"
        placeholder="收款单号/订单号/客户名"
        @search="reload"
        @clear="reload"
      />

      <van-dropdown-menu>
        <van-dropdown-item v-model="status" :options="statusOptions" @change="reload" />
      </van-dropdown-menu>

      <van-pull-refresh v-model="refreshing" @refresh="reload">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        finished-text="没有更多了"
        @load="loadMore"
      >
        <div class="card-list">
          <div v-for="item in list" :key="item.id" class="card" @click="openDetail(item)">
            <div class="card-head">
              <span class="no">{{ item.receiptNo || '—' }}</span>
              <van-tag :type="statusType(item.status)">{{ statusLabel(item) }}</van-tag>
            </div>
            <p class="customer">{{ item.customerName || '—' }}</p>
            <div class="card-foot">
              <span class="amount">¥{{ money(item.receiptAmount) }}</span>
              <span class="date">{{ fmtDate(item.receiptDate) }}</span>
            </div>
          </div>
        </div>
        <van-empty v-if="!loading && !list.length" description="暂无收款单" />
      </van-list>
      </van-pull-refresh>
    </template>

    <van-popup v-model:show="showDetail" position="bottom" round :style="{ height: '82%' }">
      <div v-if="detail" class="detail">
        <van-nav-bar :title="detail.receiptNo || '收款单详情'" @click-left="showDetail = false">
          <template #left><van-icon name="cross" /></template>
        </van-nav-bar>

        <div class="detail-body">
          <van-cell-group inset>
            <van-cell title="收款单号" :value="dash(detail.receiptNo)" />
            <van-cell title="客户" :value="dash(detail.customerName)" />
            <van-cell title="状态" :value="statusLabel(detail)" />
            <van-cell title="收款金额" :value="`¥${money(detail.receiptAmount)}`" value-class="amount-cell" />
            <van-cell title="已核销金额" :value="`¥${money(detail.verifiedAmount)}`" />
            <van-cell title="待核销金额" :value="`¥${money(detail.pendingAmount)}`" />
            <van-cell title="收款日期" :value="fmtDate(detail.receiptDate)" />
            <van-cell title="关联订单" :value="dash(detail.orderNo)" />
            <van-cell title="收款方式" :value="dash(detail.paymentMethod)" />
            <van-cell title="收款账户" :value="dash(detail.bankAccount || detail.receiptAccount1)" />
            <van-cell title="摘要" :value="dash(detail.summary)" />
            <van-cell title="备注" :value="dash(detail.remark)" />
          </van-cell-group>

          <div class="sub-title">收款明细</div>
          <van-cell-group v-if="items.length" inset>
            <van-cell
              v-for="(it, idx) in items"
              :key="it.id || idx"
              :title="it.settlementNo || it.orderNo || `第 ${it.lineNo ?? idx + 1} 行`"
              :label="it.remark || undefined"
              :value="`¥${money(it.billAmount)}`"
            />
          </van-cell-group>
          <van-empty v-else image-size="56" description="暂无收款明细" />
        </div>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, pageTotal, unwrap } from '@/api'

const router = useRouter()

/** 收款单状态值域（ReceiptStatus）：0草稿 1待审批 2已审批 3已拒绝 4待核销 5核销中 6已核销 7已完成 8已取消 */
const STATUS_TEXT: Record<number, string> = {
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

type TagType = 'primary' | 'success' | 'warning' | 'danger' | 'default'

const STATUS_TYPE: Record<number, TagType> = {
  0: 'default',
  1: 'warning',
  2: 'primary',
  3: 'danger',
  4: 'warning',
  5: 'primary',
  6: 'success',
  7: 'success',
  8: 'danger'
}

const statusType = (s: any): TagType => STATUS_TYPE[Number(s)] || 'default'

/** 优先用后端 statusDesc，未知状态回退为「状态N」，不编造映射 */
const statusLabel = (row: any) => {
  if (row?.statusDesc) return String(row.statusDesc)
  const s = Number(row?.status)
  if (Number.isFinite(s) && STATUS_TEXT[s]) return STATUS_TEXT[s]
  return row?.status === null || row?.status === undefined ? '—' : `状态${row.status}`
}

const status = ref<number>(-1)
const statusOptions = [
  { text: '全部状态', value: -1 },
  { text: '草稿', value: 0 },
  { text: '待审批', value: 1 },
  { text: '已审批', value: 2 },
  { text: '已拒绝', value: 3 },
  { text: '待核销', value: 4 },
  { text: '核销中', value: 5 },
  { text: '已核销', value: 6 },
  { text: '已完成', value: 7 },
  { text: '已取消', value: 8 }
]

const keyword = ref('')
const list = ref<any[]>([])
const pageNum = ref(1)
const pageSize = 10
const loading = ref(false)
const finished = ref(false)
const refreshing = ref(false)
/** SALES_REP 没有 finance:* 权限：403 时展示明确说明，不能空白或假装「暂无收款单」 */
const forbidden = ref(false)

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isFinite(n) ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2 }) : '—'
}

const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

const loadMore = async () => {
  loading.value = true
  try {
    const res: any = await api.receipt.page({
      pageNum: pageNum.value,
      pageSize,
      keyword: keyword.value.trim() || undefined,
      status: status.value >= 0 ? status.value : undefined
    })
    const records = pageRecords(res)
    list.value = pageNum.value === 1 ? records : [...list.value, ...records]
    finished.value = list.value.length >= pageTotal(res)
    pageNum.value += 1
  } catch (e: any) {
    finished.value = true
    if (e?.response?.status === 403) {
      forbidden.value = true
      list.value = []
    } else {
      showToast(e?.response?.data?.message || '收款单加载失败')
    }
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

const reload = () => {
  pageNum.value = 1
  finished.value = false
  list.value = []
  forbidden.value = false
  loadMore()
}

const showDetail = ref(false)
const detail = ref<any>(null)
const items = ref<any[]>([])

const openDetail = async (item: any) => {
  detail.value = item
  items.value = []
  showDetail.value = true
  try {
    const d: any = unwrap(await api.receipt.detail(String(item.id)))
    if (d) detail.value = d
    const its = Array.isArray(d?.items) ? d.items : []
    items.value = its
  } catch (e: any) {
    if (e?.response?.status === 403) {
      showDetail.value = false
      forbidden.value = true
      showToast('当前角色没有回款查看权限')
    } else {
      showToast(e?.response?.data?.message || '收款详情加载失败')
    }
  }
}
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 20px;
}

.scope-tip {
  margin: 0;
  padding: 8px 16px;
  font-size: 12px;
  color: var(--text-3);
  background: var(--surface);
}

.card-list {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.card {
  background: var(--surface);
  border-radius: var(--radius-lg);
  padding: 14px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .card-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
  }

  .no {
    font-size: 15px;
    font-weight: 600;
    color: var(--text-1);
  }

  .customer {
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-2);
  }

  .card-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-top: 10px;

    .amount {
      font-size: 16px;
      font-weight: 600;
      color: var(--danger-500);
    }

    .date {
      font-size: 12px;
      color: var(--text-3);
    }
  }
}

.detail {
  height: 100%;
  display: flex;
  flex-direction: column;

  .detail-body {
    flex: 1;
    overflow-y: auto;
    padding-bottom: 24px;
  }

  .sub-title {
    margin: 18px 16px 8px;
    font-size: 14px;
    font-weight: 600;
    color: var(--text-1);
  }
}

:deep(.amount-cell) {
  color: var(--danger-500);
  font-weight: 600;
}
</style>
