<template>
  <div class="page">
    <van-nav-bar title="客户档案">
      <template #right>
        <span class="nav-action" @click="router.push('/visit')">拜访</span>
      </template>
    </van-nav-bar>

    <van-search
      v-model="keyword"
      placeholder="搜索客户名称/编码/联系人"
      show-action
      @search="reload"
      @cancel="onCancel"
      @clear="reload"
    />

    <van-dropdown-menu>
      <van-dropdown-item v-model="status" :options="statusOptions" @change="reload" />
    </van-dropdown-menu>

    <van-pull-refresh v-model="refreshing" @refresh="reload">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        :finished-text="list.length ? '没有更多了' : ''"
        @load="loadMore"
      >
        <div class="card-list">
          <div v-for="item in list" :key="item.id" class="card" @click="goDetail(item)">
            <div class="card-head">
              <span class="name">{{ item.partnerName || '—' }}</span>
              <div class="tags">
                <van-tag v-if="item.statusDesc" :type="item.statusDesc === '停用' ? 'default' : 'success'">
                  {{ item.statusDesc }}
                </van-tag>
                <van-tag v-if="item.gradeName" type="warning">{{ item.gradeName }}</van-tag>
              </div>
            </div>
            <p class="contact">
              <van-icon name="manager-o" />
              <span>{{ dash(item.contactPerson) }}</span>
              <span class="sep">|</span>
              <van-icon name="phone-o" />
              <span>{{ dash(item.phone || item.contactPhone) }}</span>
            </p>
            <div class="card-foot">
              <span class="date">负责人：{{ dash(item.defaultHandlerName) }}</span>
              <span class="debt" :class="{ owe: Number(item.currentDebt) > 0 }">
                欠款 ¥{{ money(item.currentDebt) }}
              </span>
            </div>
          </div>
        </div>
        <van-empty v-if="!loading && !list.length" description="暂无客户档案" />
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, onActivated } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, pageTotal } from '@/api'

const router = useRouter()

const PAGE_SIZE = 10

const keyword = ref('')
const status = ref('ALL')
const refreshing = ref(false)
const loading = ref(false)
const finished = ref(false)
const pageNum = ref(1)
const list = ref<any[]>([])

const statusOptions = [
  { text: '全部状态', value: 'ALL' },
  { text: '正常', value: 'ENABLED' },
  { text: '停用', value: 'DISABLED' }
]

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))
const money = (v: any) => {
  if (v === null || v === undefined || v === '') return '0.00'
  const n = Number(v)
  return Number.isFinite(n)
    ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    : '0.00'
}

const loadMore = async () => {
  loading.value = true
  try {
    const res = await api.mdCustomer.page({
      partnerType: 'customer',
      keyword: keyword.value.trim() || undefined,
      status: status.value === 'ALL' ? undefined : status.value,
      pageNum: pageNum.value,
      pageSize: PAGE_SIZE
    })
    const records = pageRecords(res)
    list.value = pageNum.value === 1 ? records : list.value.concat(records)
    finished.value = records.length === 0 || list.value.length >= pageTotal(res)
    if (!finished.value) pageNum.value += 1
  } catch (e: any) {
    showToast(e?.response?.data?.message || '客户加载失败')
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

const goDetail = (item: any) => {
  router.push(`/customer/${item.id}`)
}

onActivated(() => {
  if (!list.value.length) reload()
})
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 16px;
}

.nav-action {
  font-size: 14px;
  color: var(--brand-500, #2f6bff);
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
    min-width: 0;
    font-size: 16px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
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
    color: var(--text-2, #475569);

    .sep {
      margin: 0 4px;
      color: #cbd5e1;
    }
  }

  .card-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-top: 10px;
    font-size: 12px;
    color: var(--text-2, #475569);

    .debt {
      font-weight: 600;
    }

    .debt.owe {
      color: #ee0a24;
    }
  }
}
</style>
