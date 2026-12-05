<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">佣金明细</h1>
        <p class="page-subtitle">按实际到账计提；退款会自动生成负数冲回，已结算部分在下一期抵扣。</p>
      </div>
      <a-button :loading="loading" @click="load">刷新</a-button>
    </div>

    <div class="summary panel panel-pad">
      <div>
        <div class="muted">待结算佣金</div>
        <div class="summary-value">¥{{ formatMoney(summary?.unsettled) }}</div>
      </div>
      <div class="summary-tip">
        首年 50% · 续费 10%，佣金基数按含税实收计算。
      </div>
    </div>

    <div class="panel panel-pad mt-16">
      <div class="toolbar" style="margin-bottom: 14px">
        <a-select
          v-model:value="filters.status"
          placeholder="状态"
          allow-clear
          style="width: 140px"
          :options="statusOptions"
        />
        <a-select
          v-model:value="filters.type"
          placeholder="佣金类型"
          allow-clear
          style="width: 150px"
          :options="typeOptions"
        />
        <a-button type="primary" @click="reload">查询</a-button>
      </div>

      <a-table
        size="middle"
        row-key="id"
        :loading="loading"
        :data-source="records"
        :pagination="pagination"
        :scroll="{ x: 1200 }"
        @change="onTableChange"
      >
        <a-table-column title="客户" data-index="tenantName" width="170" />
        <a-table-column title="订单号" data-index="orderNo" width="190" />
        <a-table-column title="类型" width="120">
          <template #default="{ record }">
            <a-tag :color="record.commissionType === 'REVERSAL' ? 'red' : 'blue'">
              {{ COMMISSION_TYPE[record.commissionType] || record.commissionType }}
            </a-tag>
          </template>
        </a-table-column>
        <a-table-column title="计费基数(元)" width="130" align="right">
          <template #default="{ record }">{{ formatMoney(record.baseAmount) }}</template>
        </a-table-column>
        <a-table-column title="基数口径" width="100" align="center">
          <template #default="{ record }">
            <a-tag :color="record.baseMode === 'EXCLUSIVE' ? 'cyan' : 'blue'">
              {{ record.baseMode === 'EXCLUSIVE' ? '不含税' : '含税' }}
            </a-tag>
          </template>
        </a-table-column>
        <a-table-column title="比例" width="90" align="right">
          <template #default="{ record }">{{ (Number(record.rate || 0) * 100).toFixed(1) }}%</template>
        </a-table-column>
        <a-table-column title="佣金(元)" width="120" align="right">
          <template #default="{ record }">
            <span class="money" :class="{ 'money-negative': Number(record.commissionAmount) < 0 }">
              {{ formatMoney(record.commissionAmount) }}
            </span>
          </template>
        </a-table-column>
        <a-table-column title="状态" width="110">
          <template #default="{ record }">
            <a-tag :color="statusMeta(record.status).color">{{ statusMeta(record.status).text }}</a-tag>
          </template>
        </a-table-column>
        <a-table-column title="生成时间" width="170">
          <template #default="{ record }">{{ formatDateTime(record.createTime) }}</template>
        </a-table-column>
      </a-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import dayjs from 'dayjs'
import {
  partnerApi,
  formatMoney,
  COMMISSION_STATUS,
  COMMISSION_TYPE
} from '@/api/partner'

defineOptions({ name: 'PartnerCommissions' })

const loading = ref(false)
const records = ref<any[]>([])
const total = ref(0)
const summary = ref<any>({})
const filters = reactive<{ status?: number; type?: string }>({})
const query = ref({ page: 1, size: 10 })

const pagination = computed(() => ({
  current: query.value.page,
  pageSize: query.value.size,
  total: total.value,
  showSizeChanger: true,
  showTotal: (t: number) => `共 ${t} 条`
}))

const statusOptions = Object.entries(COMMISSION_STATUS).map(([value, meta]) => ({
  value: Number(value),
  label: meta.text
}))
const typeOptions = Object.entries(COMMISSION_TYPE).map(([value, label]) => ({ value, label }))

function statusMeta(status: number) {
  return COMMISSION_STATUS[status] || { text: '-', color: 'default' }
}

function formatDateTime(value?: string) {
  return value ? dayjs(value).format('YYYY-MM-DD HH:mm') : '-'
}

async function load() {
  loading.value = true
  try {
    const res: any = await partnerApi.commissions({
      status: filters.status,
      type: filters.type,
      page: query.value.page,
      size: query.value.size
    })
    records.value = res?.records || []
    total.value = Number(res?.total || 0)
    summary.value = res?.summary || {}
  } finally {
    loading.value = false
  }
}

function reload() {
  query.value.page = 1
  load()
}

function onTableChange(p: any) {
  query.value.page = p.current
  query.value.size = p.pageSize
  load()
}

onMounted(load)
</script>

<style scoped>
.summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
}

.summary-value {
  font-size: 28px;
  font-weight: 800;
  color: var(--brand-600);
  margin-top: 6px;
  font-variant-numeric: tabular-nums;
}

.summary-tip {
  font-size: 12px;
  color: var(--text-3);
  max-width: 360px;
  line-height: 1.7;
  text-align: right;
}
</style>
