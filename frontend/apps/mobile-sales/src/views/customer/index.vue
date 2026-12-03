<template>
  <div class="page">
    <van-nav-bar title="客户池">
      <template #right>
        <span class="nav-action" @click="router.push('/visit')">拜访</span>
      </template>
    </van-nav-bar>

    <van-tabs v-model:active="scopeTab" @change="reload">
      <van-tab title="我的客户" />
      <van-tab title="公海客户" />
    </van-tabs>

    <van-search
      v-model="keyword"
      placeholder="搜索客户名称/编码"
      show-action
      @search="reload"
      @cancel="onCancel"
      @clear="reload"
    />

    <van-dropdown-menu v-if="scopeTab === 0">
      <van-dropdown-item v-model="status" :options="statusOptions" @change="reload" />
    </van-dropdown-menu>

    <!-- 公海按区域过滤：所有销售/业务/客服可见，但可按省/市/区缩小范围 -->
    <div v-if="scopeTab === 1" class="area-filter">
      <van-field v-model="province" placeholder="省" />
      <van-field v-model="city" placeholder="市" />
      <van-field v-model="district" placeholder="区/县" />
      <van-button size="small" type="primary" @click="reload">筛选</van-button>
    </div>

    <van-pull-refresh v-model="refreshing" @refresh="reload">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        :finished-text="list.length ? '没有更多了' : ''"
        @load="loadMore"
      >
        <div class="card-list">
          <div v-for="item in list" :key="String(item.id)" class="card" @click="goDetail(item)">
            <div class="card-head">
              <span class="name">{{ item.customerName || '—' }}</span>
              <div class="tags">
                <van-tag v-if="scopeTab === 1" type="warning">公海</van-tag>
                <van-tag :type="Number(item.status) === 1 ? 'success' : 'default'">
                  {{ item.statusDesc || (Number(item.status) === 1 ? '正常' : '停用') }}
                </van-tag>
                <van-tag v-if="item.customerLevelDesc" type="warning">
                  {{ item.customerLevelDesc }}
                </van-tag>
                <van-tag v-if="Number(item.acquisitionType) === 2" type="danger">公海回捞</van-tag>
              </div>
            </div>
            <p class="contact">
              <van-icon name="phone-o" />
              <span>{{ dash(item.phone) }}</span>
            </p>
            <p v-if="areaText(item)" class="contact">
              <van-icon name="location-o" />
              <span>{{ areaText(item) }}</span>
            </p>
            <div class="card-foot">
              <template v-if="scopeTab === 0">
                <span class="trade">
                  成交 {{ item.tradeCount ?? 0 }} 笔 · ¥{{ money(item.tradeAmount) }}
                </span>
                <span class="debt" :class="{ owe: Number(item.currentDebt) > 0 }">
                  欠款 ¥{{ money(item.currentDebt) }}
                </span>
              </template>
              <template v-else>
                <span class="trade">负责人：{{ item.salesPersonName || '未分配' }}</span>
                <van-button
                  size="mini"
                  type="primary"
                  round
                  :loading="claimingId === String(item.id)"
                  @click.stop="claimCustomer(item)"
                >
                  领取
                </van-button>
              </template>
            </div>
          </div>
        </div>
        <van-empty v-if="!loading && !list.length" :description="emptyText" />
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, onActivated, watch } from 'vue'
import { useRouter } from 'vue-router'
import { showToast, showSuccessToast } from 'vant'
import { api, pageRecords, pageTotal } from '@/api'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const userStore = useUserStore()

const PAGE_SIZE = 10

/** 0=我的客户（按当前用户） 1=公海客户（未分配，所有人可见） */
const scopeTab = ref(0)
const keyword = ref('')
const status = ref<number>(-1)
const province = ref('')
const city = ref('')
const district = ref('')
const refreshing = ref(false)
const loading = ref(false)
const finished = ref(false)
const pageNum = ref(1)
const list = ref<any[]>([])
const claimingId = ref('')

const statusOptions = [
  { text: '全部状态', value: -1 },
  { text: '正常', value: 1 },
  { text: '停用', value: 0 }
]

const emptyText = computed(() => {
  if (keyword.value.trim()) return '未找到匹配的客户'
  return scopeTab.value === 1 ? '公海暂无客户' : '暂无我的客户'
})

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))
const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '0.00'
  const n = Number(v)
  return Number.isFinite(n)
    ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    : '0.00'
}
const areaText = (item: any) =>
  [item.province, item.city, item.district].filter(Boolean).join(' / ')

const loadMore = async () => {
  loading.value = true
  try {
    const res = scopeTab.value === 1
      ? await api.customer.poolPage({
          keyword: keyword.value.trim() || undefined,
          province: province.value.trim() || undefined,
          city: city.value.trim() || undefined,
          district: district.value.trim() || undefined,
          pageNum: pageNum.value,
          pageSize: PAGE_SIZE
        })
      : await api.customer.page({
          salesPersonId: userStore.salesPersonId || undefined,
          keyword: keyword.value.trim() || undefined,
          status: status.value >= 0 ? status.value : undefined,
          pageNum: pageNum.value,
          pageSize: PAGE_SIZE
        })
    const records = pageRecords(res)
    list.value = pageNum.value === 1 ? records : list.value.concat(records)
    finished.value = records.length === 0 || list.value.length >= pageTotal(res)
    if (!finished.value) pageNum.value += 1
  } catch (e: any) {
    if (e?.response?.status === 403) {
      showToast('没有 CRM 客户查看权限')
    } else {
      showToast(e?.response?.data?.message || '客户加载失败')
    }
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

const onCancel = () => {
  keyword.value = ''
  reload()
}

const claimCustomer = async (item: any) => {
  if (claimingId.value) return
  claimingId.value = String(item.id)
  try {
    await api.customer.claim(String(item.id))
    showSuccessToast('领取成功')
    reload()
  } catch (e: any) {
    showToast(e?.response?.data?.message || e?.message || '领取失败')
  } finally {
    claimingId.value = ''
  }
}

const goDetail = (item: any) => {
  router.push(`/customer/${item.id}`)
}

watch(
  () => userStore.salesPersonId,
  (sid) => {
    if (sid && scopeTab.value === 0) reload()
  }
)

onActivated(() => {
  if (!list.value.length) reload()
})
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 16px;
}

.nav-action {
  font-size: 14px;
  color: var(--brand-500);
}

.area-filter {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
  background: var(--surface);

  :deep(.van-field) {
    padding: 4px 6px;
    background: var(--surface-sunken);
    border-radius: var(--radius-sm);
  }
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
    gap: 8px;
  }

  .name {
    flex: 1;
    min-width: 0;
    font-size: 16px;
    font-weight: 600;
    color: var(--text-1);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .tags {
    display: flex;
    gap: 6px;
    flex-shrink: 0;
  }

  .contact {
    display: flex;
    align-items: center;
    gap: 4px;
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-2);
    word-break: break-all;
  }

  .card-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
    margin-top: 10px;
    font-size: 12px;
    color: var(--text-2);

    .trade {
      flex: 1;
      min-width: 0;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .debt {
      flex-shrink: 0;
      font-weight: 600;
    }

    .debt.owe {
      color: var(--danger-500);
    }
  }
}
</style>
