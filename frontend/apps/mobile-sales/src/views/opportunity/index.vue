<template>
  <div class="page">
    <van-nav-bar title="我的商机" left-arrow @click-left="router.back()" />

    <van-dropdown-menu>
      <van-dropdown-item v-model="stage" :options="stageOptions" @change="reload" />
    </van-dropdown-menu>

    <div v-if="stats" class="stats">
      <div class="stat">
        <span class="stat-value">{{ stats.totalCount ?? 0 }}</span>
        <span class="stat-label">商机总数</span>
      </div>
      <div class="stat">
        <span class="stat-value">{{ moneyOrDash(stats.totalEstimated) }}</span>
        <span class="stat-label">预估总额</span>
      </div>
      <div class="stat">
        <span class="stat-value">{{ stats.winRate != null ? `${stats.winRate}%` : '—' }}</span>
        <span class="stat-label">赢单率</span>
      </div>
    </div>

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
              <span class="name">{{ item.opportunityName || '未命名商机' }}</span>
              <van-tag :type="stageType(item.opportunityStage)">
                {{ item.opportunityStageDesc || stageText(item.opportunityStage) }}
              </van-tag>
            </div>
            <p class="customer">{{ item.customerName || '未关联客户' }}</p>
            <div class="card-foot">
              <span class="amount">预估 ¥{{ money(item.estimatedAmount) }}</span>
              <span class="probability">
                概率 {{ item.probability != null ? `${item.probability}%` : '—' }}
              </span>
            </div>
            <p class="date">预计成交：{{ fmtDate(item.expectedCloseDate) }}</p>
            <p v-if="item.statusDesc" class="status">{{ item.statusDesc }}</p>
          </div>
        </div>
        <van-empty
          v-if="finished && !list.length && !loading"
          description="暂无商机"
        />
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onActivated, watch } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, unwrap, pageRecords, pageTotal } from '@/api'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

const STAGE_TEXT: Record<number, string> = {
  1: '初步接触',
  2: '需求确认',
  3: '方案报价',
  4: '商务谈判',
  5: '成交'
}

const stageText = (s: any) => STAGE_TEXT[Number(s)] || '—'
const stageType = (s: any): any => {
  const n = Number(s)
  if (n === 5) return 'success'
  if (n === 4) return 'warning'
  if (n === 3) return 'primary'
  return 'default'
}

const stage = ref<number>(-1)
const stageOptions = [
  { text: '全部阶段', value: -1 },
  { text: '1 初步接触', value: 1 },
  { text: '2 需求确认', value: 2 },
  { text: '3 方案报价', value: 3 },
  { text: '4 商务谈判', value: 4 },
  { text: '5 成交', value: 5 }
]

const list = ref<any[]>([])
const pageNum = ref(1)
const pageSize = 10
const loading = ref(false)
const finished = ref(false)
const refreshing = ref(false)

const stats = ref<any>(null)

const money = (v: any) =>
  v === null || v === undefined || v === ''
    ? '0.00'
    : Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const moneyOrDash = (v: any) =>
  v === null || v === undefined || v === '' ? '—' : money(v)
const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

const errMsg = (e: any) => e?.response?.data?.message || e?.message || '操作失败'

const loadStats = async () => {
  stats.value = null
  const sid = userStore.salesPersonId
  // salesPersonId 为空时后端不按人过滤，会拉全租户；此时宁可不请求
  if (!sid) return
  try {
    const res = await api.opportunity.statistics(sid)
    const d = unwrap(res)
    if (d && typeof d === 'object') stats.value = d
  } catch {
    // 统计失败不影响列表展示
  }
}

const loadMore = async () => {
  const sid = userStore.salesPersonId
  if (!sid) {
    // 用户信息未就绪：不请求，等 watch 到 id 后由 reload 加载
    loading.value = false
    refreshing.value = false
    finished.value = true
    return
  }
  loading.value = true
  try {
    const res = await api.opportunity.page({
      salesPersonId: sid,
      opportunityStage: stage.value > 0 ? stage.value : undefined,
      pageNum: pageNum.value,
      pageSize
    })
    const records = pageRecords(res)
    list.value = pageNum.value === 1 ? records : [...list.value, ...records]
    finished.value = list.value.length >= pageTotal(res)
    pageNum.value += 1
  } catch (e: any) {
    showToast(errMsg(e) || '商机加载失败')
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
  loadStats()
  loadMore()
}

const openDetail = (item: any) => {
  if (!item?.id) return
  router.push(`/opportunity/${item.id}`)
}

let firstActivated = true
onMounted(() => {
  // van-list 会自动触发首次 load；这里只并行拉一次统计
  if (userStore.salesPersonId) loadStats()
})

// 从详情返回时重新加载（keep-alive 下 onMounted 不会再次执行）
onActivated(() => {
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

.stats {
  display: flex;
  gap: 10px;
  padding: 12px 12px 0;
}

.stat {
  flex: 1;
  background: #fff;
  border-radius: 12px;
  padding: 12px 10px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .stat-value {
    font-size: 16px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }

  .stat-label {
    font-size: 12px;
    color: var(--text-2, #475569);
  }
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
    gap: 8px;
  }

  .name {
    flex: 1;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .customer {
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-2, #475569);
  }

  .card-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-top: 10px;

    .amount {
      font-size: 15px;
      font-weight: 600;
      color: var(--brand-500, #2f6bff);
    }

    .probability {
      font-size: 13px;
      color: var(--text-2, #475569);
    }
  }

  .date {
    margin: 8px 0 0;
    font-size: 12px;
    color: var(--text-2, #475569);
  }

  .status {
    margin: 6px 0 0;
    font-size: 12px;
    color: var(--text-2, #475569);
  }
}
</style>
