<template>
  <div class="page">
    <van-search
      v-model="searchText"
      placeholder="搜索订单号"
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
          <div v-for="item in list" :key="item.id" class="card" @click="goDetail(item)">
            <div class="card-head">
              <span class="no">{{ item.orderNo || '—' }}</span>
              <van-tag :type="statusType(item.status)">
                {{ item.statusName || statusText(item.status) }}
              </van-tag>
            </div>
            <p class="customer">{{ item.customerName || '—' }}</p>
            <div class="card-foot">
              <span class="amount">¥{{ money(item.billAmount) }}</span>
              <span class="date">{{ fmtDate(item.orderDate) }}</span>
            </div>
          </div>
        </div>
        <van-empty v-if="!loading && !list.length" description="暂无订单" />
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, pageTotal } from '@/api'

const router = useRouter()

/**
 * 销售订单状态值域：0草稿 1待审核 2待发货 3部分发货 4发货完成 5交易完成 6已取消
 * （与 SaleOrder 实体 / mobile-admin 已接线口径一致）
 */
const STATUS_TEXT: Record<number, string> = {
  0: '草稿',
  1: '待审核',
  2: '待发货',
  3: '部分发货',
  4: '发货完成',
  5: '交易完成',
  6: '已取消'
}

type TagType = 'primary' | 'success' | 'warning' | 'danger' | 'default'

const STATUS_TYPE: Record<number, TagType> = {
  0: 'default',
  1: 'warning',
  2: 'primary',
  3: 'warning',
  4: 'success',
  5: 'success',
  6: 'danger'
}

const statusText = (s: any) => STATUS_TEXT[Number(s)] || '—'
const statusType = (s: any): TagType => STATUS_TYPE[Number(s)] || 'default'

const status = ref<number>(-1)
const statusOptions = [
  { text: '全部状态', value: -1 },
  { text: '草稿', value: 0 },
  { text: '待审核', value: 1 },
  { text: '待发货', value: 2 },
  { text: '部分发货', value: 3 },
  { text: '发货完成', value: 4 },
  { text: '交易完成', value: 5 },
  { text: '已取消', value: 6 }
]

const searchText = ref('')
const list = ref<any[]>([])
const pageNum = ref(1)
const pageSize = 10
const loading = ref(false)
const finished = ref(false)
const refreshing = ref(false)

const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isFinite(n) ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2 }) : '—'
}

const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

/**
 * 订单分页：后端对没有 doc:view-others 的用户自动按 create_by 限本人，
 * 因此不传 salesmanId 就是「我的订单」。
 */
const loadMore = async () => {
  loading.value = true
  try {
    const res: any = await api.order.page({
      pageNum: pageNum.value,
      pageSize,
      orderNo: searchText.value.trim() || undefined,
      status: status.value >= 0 ? status.value : undefined
    })
    const records = pageRecords(res)
    list.value = pageNum.value === 1 ? records : [...list.value, ...records]
    finished.value = list.value.length >= pageTotal(res)
    pageNum.value += 1
  } catch (e: any) {
    showToast(e?.response?.data?.message || '订单加载失败')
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

const goDetail = (item: any) => {
  // 雪花 ID 以字符串承载，避免 JS 大整数精度丢失
  router.push(`/order/${String(item.id)}`)
}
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
    font-size: 15px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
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
      font-size: 16px;
      font-weight: 600;
      color: #ee0a24;
    }

    .date {
      font-size: 12px;
      color: #64748b;
    }
  }
}
</style>
