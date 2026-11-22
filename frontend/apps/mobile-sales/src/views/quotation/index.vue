<template>
  <div class="page">
    <van-nav-bar title="我的报价" left-arrow @click-left="router.back()" />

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
              <span class="no">{{ item.quotationNo || '—' }}</span>
              <van-tag :type="statusType(item.status)">
                {{ item.statusDesc || statusText(item.status) }}
              </van-tag>
            </div>
            <p class="name">{{ item.title || item.customerName || '未命名报价' }}</p>
            <p class="customer">{{ item.customerName || '未关联客户' }}</p>
            <div class="card-foot">
              <span class="amount">¥{{ money(item.finalAmount) }}</span>
              <span class="date">{{ fmtDate(item.quotationDate) }}</span>
            </div>
            <p class="valid">
              有效期：{{ fmtDate(item.validFrom) }} ~ {{ fmtDate(item.validTo) }}
            </p>
          </div>
        </div>
        <van-empty
          v-if="finished && !list.length && !loading"
          description="暂无报价单"
        />
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, onActivated, watch } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, pageTotal } from '@/api'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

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
const statusType = (s: any): any => {
  const n = Number(s)
  if (n === 1) return 'warning'
  if (n === 3) return 'primary'
  if (n === 4) return 'success'
  if (n === 7) return 'success'
  if (n === 5 || n === 6 || n === 8) return 'danger'
  return 'default'
}

const status = ref<number>(-1)
const statusOptions = [
  { text: '全部状态', value: -1 },
  { text: '草稿', value: 0 },
  { text: '待审批', value: 1 },
  { text: '已审批', value: 2 },
  { text: '已发送', value: 3 },
  { text: '已接受', value: 4 },
  { text: '已拒绝', value: 5 },
  { text: '已过期', value: 6 },
  { text: '已转订单', value: 7 },
  { text: '已取消', value: 8 }
]

const list = ref<any[]>([])
const pageNum = ref(1)
const pageSize = 10
const loading = ref(false)
const finished = ref(false)
const refreshing = ref(false)

const money = (v: any) =>
  v === null || v === undefined || v === ''
    ? '0.00'
    : Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

const errMsg = (e: any) => e?.response?.data?.message || e?.message || '报价加载失败'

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
    const res = await api.quotation.page({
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
    showToast(errMsg(e))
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

const openDetail = (item: any) => {
  if (!item?.id) return
  router.push(`/quotation/${item.id}`)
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
    gap: 8px;
  }

  .no {
    font-size: 13px;
    color: var(--text-2, #475569);
  }

  .name {
    margin: 8px 0 4px;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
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
      color: var(--brand-500, #2f6bff);
    }

    .date {
      font-size: 12px;
      color: var(--text-2, #475569);
    }
  }

  .valid {
    margin: 6px 0 0;
    font-size: 12px;
    color: var(--text-2, #475569);
  }
}
</style>
