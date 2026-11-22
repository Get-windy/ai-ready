<template>
  <div class="page">
    <van-nav-bar title="我的合同" left-arrow @click-left="router.back()" />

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
          <div
            v-for="item in list"
            :key="item.id"
            class="card"
            @click="openDetail(item)"
          >
            <div class="card-head">
              <span class="no">{{ item.contractNo }}</span>
              <van-tag :type="statusType(item.status)">{{ statusText(item.status) }}</van-tag>
            </div>
            <p class="name">{{ item.contractName || item.title || '—' }}</p>
            <p class="customer">{{ item.customerName || '—' }}</p>
            <div class="card-foot">
              <span class="amount">¥{{ money(item.contractAmount) }}</span>
              <span class="date">{{ item.signDate || item.startDate || '—' }}</span>
            </div>
          </div>
        </div>
        <van-empty v-if="!loading && !list.length" description="暂无合同" />
      </van-list>
    </van-pull-refresh>

    <van-popup v-model:show="showDetail" position="bottom" round :style="{ height: '82%' }">
      <div v-if="detail" class="detail">
        <van-nav-bar :title="detail.contractNo || '合同详情'" @click-left="showDetail = false">
          <template #left><van-icon name="cross" /></template>
        </van-nav-bar>
        <div class="detail-body">
          <van-cell-group inset>
            <van-cell title="合同名称" :value="detail.contractName || '—'" />
            <van-cell title="客户" :value="detail.customerName || '—'" />
            <van-cell title="状态" :value="statusText(detail.status)" />
            <van-cell title="合同金额" :value="`¥${money(detail.contractAmount)}`" />
            <van-cell title="已收金额" :value="`¥${money(detail.paidAmount)}`" />
            <van-cell title="待收金额" :value="`¥${money(detail.pendingAmount)}`" />
            <van-cell title="签订日期" :value="detail.signDate || '—'" />
            <van-cell title="有效期" :value="`${detail.startDate || '—'} ~ ${detail.endDate || '—'}`" />
            <van-cell title="付款条款" :value="detail.paymentTerms || '—'" />
          </van-cell-group>

          <div class="sub-title">收款计划</div>
          <van-cell-group v-if="payments.length" inset>
            <van-cell
              v-for="p in payments"
              :key="p.id"
              :title="p.paymentName || `第${p.paymentNo}期`"
              :label="`计划日期：${fmtDate(p.planDate)}`"
              :value="`¥${money(p.planAmount)}`"
            >
              <template #right-icon>
                <span class="paid">实收 ¥{{ money(p.actualAmount) }}</span>
              </template>
            </van-cell>
          </van-cell-group>
          <van-empty v-else image-size="56" description="暂无收款计划" />
        </div>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, onActivated, watch } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, unwrap, pageTotal } from '@/api'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

const STATUS_TEXT: Record<number, string> = {
  0: '草稿', 1: '待审批', 2: '已审批', 3: '待签署', 4: '已签署',
  5: '生效中', 6: '执行中', 7: '已完成', 8: '已终止', 9: '已过期', 10: '已取消'
}
const statusText = (s: number) => STATUS_TEXT[s] || '—'
const statusType = (s: number) =>
  (({ 1: 'warning', 3: 'primary', 4: 'success', 5: 'success', 6: 'success', 7: 'success', 8: 'danger', 9: 'danger', 10: 'danger' } as Record<number, any>)[s] || 'default')

const status = ref<number>(-1)
const statusOptions = [
  { text: '全部状态', value: -1 },
  { text: '待签署', value: 3 },
  { text: '已签署', value: 4 },
  { text: '生效中', value: 5 },
  { text: '执行中', value: 6 },
  { text: '已完成', value: 7 }
]

const list = ref<any[]>([])
const pageNum = ref(1)
const pageSize = 10
const loading = ref(false)
const finished = ref(false)
const refreshing = ref(false)

const money = (v: any) => (v === null || v === undefined ? '0.00' : Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2 }))
const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

const loadMore = async () => {
  const sid = userStore.salesPersonId
  if (!sid) {
    // 用户信息未就绪：传空会把全租户合同拉回来，宁可不请求
    loading.value = false
    refreshing.value = false
    finished.value = true
    return
  }
  loading.value = true
  try {
    const res = await api.contract.page({
      salesPersonId: sid,
      status: status.value >= 0 ? status.value : undefined,
      pageNum: pageNum.value,
      pageSize
    })
    const records = pageRecords(res)
    list.value = pageNum.value === 1 ? records : [...list.value, ...records]
    finished.value = list.value.length >= pageTotal(res)
    pageNum.value += 1
  } catch (e: any) {
    showToast(e?.response?.data?.message || '合同加载失败')
    finished.value = true
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

const reload = () => {
  pageNum.value = 1
  finished.value = false
  list.value = []
  loadMore()
}

const showDetail = ref(false)
const detail = ref<any>(null)
const payments = ref<any[]>([])

const openDetail = async (item: any) => {
  detail.value = item
  payments.value = []
  showDetail.value = true
  try {
    const [d, p] = await Promise.all([api.contract.detail(item.id), api.contract.payments(item.id)])
    detail.value = unwrap(d) || item
    const pv = unwrap(p)
    payments.value = Array.isArray(pv) ? pv : pageRecords(p)
  } catch {
    // 详情接口失败时保留列表行数据
  }
}

let firstActivated = true
onActivated(() => {
  // 从详情返回时重新加载，避免列表停留在旧状态
  if (firstActivated) {
    firstActivated = false
    return
  }
  reload()
})

watch(
  () => userStore.salesPersonId,
  (sid) => {
    if (sid) reload()
  }
)
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 20px;
}

.card-list {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.card {
  background: #fff;
  border-radius: 12px;
  padding: 14px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .card-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
  }

  .no {
    font-size: 13px;
    color: var(--text-3, #64748b);
  }

  .name {
    margin: 8px 0 4px;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }

  .customer {
    margin: 0;
    font-size: 13px;
    color: var(--text-2, #475569);
  }

  .card-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-top: 10px;

    .amount {
      font-size: 16px;
      font-weight: 600;
      color: #ee0a24;
    }

    .date {
      font-size: 12px;
      color: var(--text-3, #64748b);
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
    color: var(--text-1, #0f172a);
  }

  .paid {
    font-size: 12px;
    color: var(--text-3, #64748b);
  }
}
</style>
