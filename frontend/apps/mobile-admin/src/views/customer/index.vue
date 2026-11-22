<template>
  <div class="customer-page">
    <van-search
      v-model="searchText"
      placeholder="搜索客户名称/编码/联系人"
      show-action
      @search="onSearch"
      @cancel="onCancel"
    />

    <van-dropdown-menu>
      <van-dropdown-item v-model="filter.status" :options="statusOptions" title="状态" @change="reload" />
    </van-dropdown-menu>

    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        :finished-text="customerList.length ? '没有更多了' : ''"
        @load="onLoad"
      >
        <van-empty v-if="!loading && !customerList.length" :description="emptyDescription" />
        <van-cell-group v-else inset>
          <van-cell
            v-for="customer in customerList"
            :key="customer.id"
            is-link
            @click="goDetail(customer)"
          >
            <template #title>
              <div class="customer-title">
                <span class="customer-name">{{ customer.name }}</span>
                <van-tag v-if="customer.gradeName" type="warning">{{ customer.gradeName }}</van-tag>
                <van-tag v-if="customer.statusDesc === '停用'" type="default">停用</van-tag>
              </div>
            </template>
            <template #label>
              <div class="customer-info">
                <div class="info-row">
                  <van-icon name="manager-o" />
                  <span>{{ customer.contact }}</span>
                </div>
                <div class="info-row">
                  <van-icon name="phone-o" />
                  <span>{{ customer.phone }}</span>
                </div>
                <div class="info-row">
                  <van-icon name="location-o" />
                  <span>{{ customer.address }}</span>
                </div>
              </div>
            </template>
            <template #value>
              <div class="customer-stats">
                <div class="stat-item">
                  <span class="stat-value debt">{{ customer.debt }}</span>
                  <span class="stat-label">欠款</span>
                </div>
              </div>
            </template>
          </van-cell>
        </van-cell-group>
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, pageRecords, pageTotal } from '@/api'

const router = useRouter()

const searchText = ref('')
const refreshing = ref(false)
const loading = ref(false)
const finished = ref(false)
const pageNum = ref(1)

/**
 * 2026-11-20：客户主数据源改接 ERP 客户档案（biz_party）。
 * 外链同步平台（ql361）同步的是 biz_party / 销售出库，crm_customer 为 0 行；
 * 原来查 `/crm/customer/page` 必然空列表，不是筛选条件的问题。
 * 状态值域：ENABLED=正常 / DISABLED=停用（MdCustomerController.resolveStatus）。
 */
const filter = reactive({ status: 'ALL' })

const statusOptions = [
  { text: '全部状态', value: 'ALL' },
  { text: '正常', value: 'ENABLED' },
  { text: '停用', value: 'DISABLED' }
]

const customerList = ref<any[]>([])
/** 403（无 md:customer:list 权限）不能吞成「暂无客户」，空态要如实说是权限问题 */
const forbidden = ref(false)
const emptyDescription = computed(() => (forbidden.value ? '没有客户查看权限' : '没有符合条件的客户'))

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))
const formatMoney = (v: any) => {
  const n = Number(v)
  return Number.isFinite(n)
    ? `¥${n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
    : '¥0.00'
}

const loadData = async (reset = false) => {
  if (reset) {
    pageNum.value = 1
    finished.value = false
    forbidden.value = false
  }
  loading.value = true
  try {
    const res = await api.mdCustomer.page({
      partnerType: 'customer',
      pageNum: pageNum.value,
      pageSize: 20,
      keyword: searchText.value || undefined,
      status: filter.status === 'ALL' ? undefined : filter.status
    })
    const records = pageRecords(res)
    const rows = records.map((c: any) => ({
      // 雪花 ID 必须以字符串承载（本仓有 JS 大整数丢精度的前车之鉴）
      id: String(c.id ?? ''),
      name: dash(c.partnerName),
      contact: dash(c.contactPerson),
      phone: dash(c.phone || c.contactPhone),
      address: dash(c.address),
      gradeName: c.gradeName || '',
      statusDesc: c.statusDesc || '',
      debt: formatMoney(c.currentDebt)
    }))
    customerList.value = reset ? rows : customerList.value.concat(rows)
    finished.value = customerList.value.length >= pageTotal(res) || rows.length === 0
    if (!finished.value) pageNum.value += 1
  } catch (e: any) {
    console.warn('[移动端客户] 加载失败', e)
    if (e?.response?.status === 403) {
      forbidden.value = true
      showToast('没有客户查看权限')
      customerList.value = []
    } else if (reset) {
      customerList.value = []
    }
    finished.value = true
  } finally {
    loading.value = false
  }
}

const reload = () => loadData(true)

const onRefresh = async () => {
  await loadData(true)
  refreshing.value = false
}

const onLoad = () => {
  if (finished.value) {
    loading.value = false
    return
  }
  loadData()
}

const onSearch = () => loadData(true)

const onCancel = () => {
  searchText.value = ''
  loadData(true)
}

const goDetail = (customer: any) => {
  router.push(`/customer/${customer.id}`)
}
</script>

<style scoped lang="scss">
.customer-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 20px;
}

.customer-title {
  display: flex;
  align-items: center;
  gap: 8px;

  .customer-name {
    font-size: 15px;
    font-weight: 500;
  }
}

.customer-info {
  margin-top: 4px;

  .info-row {
    display: flex;
    align-items: center;
    gap: 4px;
    font-size: 12px;
    color: var(--text-3, #64748b);
    margin-top: 2px;
    overflow: hidden;

    span {
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
  }
}

.customer-stats {
  display: flex;
  gap: 12px;
  text-align: center;

  .stat-item {
    display: flex;
    flex-direction: column;

    .stat-value {
      font-size: 14px;
      font-weight: 500;
      color: var(--text-1, #0f172a);

      &.debt {
        color: #ee0a24;
      }
    }

    .stat-label {
      font-size: 10px;
      color: var(--text-3, #64748b);
    }
  }
}
</style>
