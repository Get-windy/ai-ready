<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">结算单</h1>
        <p class="page-subtitle">平台按结算周期归集「可结算」佣金并付款；发票状态同步展示。</p>
      </div>
      <a-button :loading="loading" @click="load">刷新</a-button>
    </div>

    <div class="panel panel-pad">
      <div class="toolbar" style="margin-bottom: 14px">
        <a-select
          v-model:value="status"
          placeholder="结算状态"
          allow-clear
          style="width: 150px"
          :options="statusOptions"
        />
        <a-button type="primary" @click="reload">查询</a-button>
      </div>

      <a-table
        size="middle"
        row-key="id"
        :loading="loading"
        :data-source="records"
        :pagination="pagination"
        :scroll="{ x: 980 }"
        @change="onTableChange"
      >
        <a-table-column title="结算单号" data-index="settlementNo" width="200" />
        <a-table-column title="结算周期" width="220">
          <template #default="{ record }">{{ record.periodStart }} ~ {{ record.periodEnd }}</template>
        </a-table-column>
        <a-table-column title="佣金笔数" data-index="commissionCount" width="100" align="right" />
        <a-table-column title="结算金额(元)" width="140" align="right">
          <template #default="{ record }">
            <span class="money">¥{{ formatMoney(record.totalAmount) }}</span>
          </template>
        </a-table-column>
        <a-table-column title="状态" width="110">
          <template #default="{ record }">
            <a-tag :color="statusMeta(record.status).color">{{ statusMeta(record.status).text }}</a-tag>
          </template>
        </a-table-column>
        <a-table-column title="发票状态" data-index="invoiceStatus" width="110" />
        <a-table-column title="付款时间" width="180">
          <template #default="{ record }">
            {{ record.paymentTime ? formatDateTime(record.paymentTime) : '-' }}
          </template>
        </a-table-column>
      </a-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import dayjs from 'dayjs'
import { partnerApi, formatMoney, SETTLEMENT_STATUS } from '@/api/partner'

defineOptions({ name: 'PartnerSettlements' })

const loading = ref(false)
const records = ref<any[]>([])
const total = ref(0)
const status = ref<number | undefined>()
const query = ref({ page: 1, size: 10 })

const pagination = computed(() => ({
  current: query.value.page,
  pageSize: query.value.size,
  total: total.value,
  showSizeChanger: true,
  showTotal: (t: number) => `共 ${t} 张结算单`
}))

const statusOptions = Object.entries(SETTLEMENT_STATUS).map(([value, meta]) => ({
  value: Number(value),
  label: meta.text
}))

function statusMeta(value: number) {
  return SETTLEMENT_STATUS[value] || { text: '-', color: 'default' }
}

function formatDateTime(value?: string) {
  return value ? dayjs(value).format('YYYY-MM-DD HH:mm') : '-'
}

async function load() {
  loading.value = true
  try {
    const res: any = await partnerApi.settlements({
      status: status.value,
      page: query.value.page,
      size: query.value.size
    })
    records.value = res?.records || []
    total.value = Number(res?.total || 0)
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
