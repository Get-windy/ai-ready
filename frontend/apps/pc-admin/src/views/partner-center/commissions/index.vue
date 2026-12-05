<template>
  <PageContainer title="伙伴佣金台账" full-height>
    <template #headerExtra>
      <a-button size="small" :loading="loading" @click="load">刷新</a-button>
    </template>

    <a-card size="small">
      <a-space wrap>
        <a-select
          v-model:value="query.partnerId"
          placeholder="伙伴"
          allow-clear
          show-search
          option-filter-prop="label"
          :options="partnerOptions"
          style="width: 220px"
        />
        <a-select
          v-model:value="query.status"
          placeholder="状态"
          allow-clear
          :options="statusOptions"
          style="width: 130px"
        />
        <a-select
          v-model:value="query.type"
          placeholder="佣金类型"
          allow-clear
          :options="typeOptions"
          style="width: 140px"
        />
        <a-button type="primary" @click="reload">查询</a-button>
        <a-button @click="resetQuery">重置</a-button>
      </a-space>
    </a-card>

    <a-table
      class="mt"
      size="small"
      row-key="id"
      :loading="loading"
      :data-source="records"
      :pagination="pagination"
      :scroll="{ x: 1380 }"
      @change="onTableChange"
    >
      <a-table-column title="伙伴" data-index="partnerName" width="160" fixed="left">
        <template #default="{ record }">{{ partnerName(record.partnerId) }}</template>
      </a-table-column>
      <a-table-column title="租户" data-index="tenantName" width="180" />
      <a-table-column title="订单号" data-index="orderNo" width="190" />
      <a-table-column title="类型" width="110" align="center">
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
          <span :class="{ negative: Number(record.commissionAmount) < 0 }">
            {{ formatMoney(record.commissionAmount) }}
          </span>
        </template>
      </a-table-column>
      <a-table-column title="状态" width="100" align="center">
        <template #default="{ record }">
          <a-tag :color="statusMeta(record.status).color">{{ statusMeta(record.status).text }}</a-tag>
        </template>
      </a-table-column>
      <a-table-column title="生成时间" data-index="createTime" width="170" />
      <a-table-column title="操作" width="150" fixed="right">
        <template #default="{ record }">
          <a-space v-if="record.status === 0">
            <a @click="audit(record, true)">通过</a>
            <a class="danger" @click="audit(record, false)">驳回</a>
          </a-space>
          <span v-else class="muted">-</span>
        </template>
      </a-table-column>
    </a-table>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  partnerAdminApi,
  COMMISSION_STATUS,
  COMMISSION_TYPE,
  formatMoney
} from '@/api/partnerAdmin'

defineOptions({ name: 'PartnerCenterCommissions' })

const loading = ref(false)
const records = ref<any[]>([])
const total = ref(0)
const partnerOptions = ref<{ value: number; label: string }[]>([])
const query = reactive<any>({ partnerId: undefined, status: undefined, type: undefined, page: 1, size: 10 })

const pagination = computed(() => ({
  current: query.page,
  pageSize: query.size,
  total: total.value,
  showSizeChanger: true,
  showTotal: (t: number) => `共 ${t} 条`
}))

const statusOptions = Object.entries(COMMISSION_STATUS).map(([v, meta]) => ({
  value: Number(v),
  label: meta.text
}))
const typeOptions = Object.entries(COMMISSION_TYPE).map(([v, label]) => ({ value: v, label }))

function statusMeta(status: number) {
  return COMMISSION_STATUS[status] || { text: '-', color: 'default' }
}

function partnerName(id: number) {
  return partnerOptions.value.find(p => p.value === id)?.label || `#${id}`
}

async function loadPartners() {
  const res: any = await partnerAdminApi.partners({ page: 1, size: 500 })
  partnerOptions.value = (res?.records || []).map((p: any) => ({
    value: p.id,
    label: `${p.partnerName}（${p.partnerCode}）`
  }))
}

async function load() {
  loading.value = true
  try {
    const res: any = await partnerAdminApi.commissions({
      partnerId: query.partnerId,
      status: query.status,
      type: query.type,
      page: query.page,
      size: query.size
    })
    records.value = res?.records || []
    total.value = Number(res?.total || 0)
  } finally {
    loading.value = false
  }
}

function reload() {
  query.page = 1
  load()
}

function resetQuery() {
  query.partnerId = undefined
  query.status = undefined
  query.type = undefined
  reload()
}

function onTableChange(p: any) {
  query.page = p.current
  query.size = p.pageSize
  load()
}

function audit(record: any, approved: boolean) {
  Modal.confirm({
    title: approved ? '通过佣金审核' : '驳回佣金',
    content: `${record.orderNo || ''} · ${formatMoney(record.commissionAmount)} 元`,
    okType: approved ? 'primary' : 'danger',
    onOk: async () => {
      await partnerAdminApi.auditCommission(record.id, approved, approved ? '审核通过' : '审核驳回')
      message.success('已处理')
      load()
    }
  })
}

onMounted(async () => {
  await loadPartners()
  await load()
})
</script>

<style scoped>
.mt {
  margin-top: 12px;
}
.negative {
  color: var(--error-500, #ff4d4f);
}
.danger {
  color: var(--error-500, #ff4d4f);
}
.muted {
  color: var(--text-3);
}
</style>
