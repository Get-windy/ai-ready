<template>
  <PageContainer title="伙伴结算管理" full-height>
    <template #headerExtra>
      <a-space>
        <a-button size="small" :loading="loading" @click="load">刷新</a-button>
        <a-button type="primary" size="small" @click="openCreate">生成结算单</a-button>
      </a-space>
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
      :scroll="{ x: 1100 }"
      @change="onTableChange"
    >
      <a-table-column title="结算单号" data-index="settlementNo" width="190" fixed="left" />
      <a-table-column title="伙伴" width="160">
        <template #default="{ record }">{{ partnerName(record.partnerId) }}</template>
      </a-table-column>
      <a-table-column title="结算周期" width="210">
        <template #default="{ record }">{{ record.periodStart }} ~ {{ record.periodEnd }}</template>
      </a-table-column>
      <a-table-column title="佣金笔数" data-index="commissionCount" width="100" align="right" />
      <a-table-column title="结算金额(元)" width="130" align="right">
        <template #default="{ record }">{{ formatMoney(record.totalAmount) }}</template>
      </a-table-column>
      <a-table-column title="状态" width="100" align="center">
        <template #default="{ record }">
          <a-tag :color="statusMeta(record.status).color">{{ statusMeta(record.status).text }}</a-tag>
        </template>
      </a-table-column>
      <a-table-column title="发票" data-index="invoiceStatus" width="100" />
      <a-table-column title="付款时间" data-index="paymentTime" width="170" />
      <a-table-column title="操作" width="170" fixed="right">
        <template #default="{ record }">
          <a-space>
            <a v-if="record.status === 0" @click="confirm(record)">确认</a>
            <a v-if="record.status === 1" @click="pay(record)">标记已付款</a>
            <span v-if="record.status === 2" class="muted">已完成</span>
          </a-space>
        </template>
      </a-table-column>
    </a-table>

    <a-modal
      v-model:open="createOpen"
      title="生成结算单"
      :confirm-loading="saving"
      destroy-on-close
      @ok="createSettlement"
    >
      <a-alert
        type="info"
        show-icon
        class="mb"
        message="结算单会归集周期内「可结算」的佣金；生成后这些佣金标记为已结算，不可重复归集。"
      />
      <a-form :model="form" layout="vertical">
        <a-form-item label="伙伴" required>
          <a-select
            v-model:value="form.partnerId"
            show-search
            option-filter-prop="label"
            :options="partnerOptions"
            placeholder="选择伙伴"
          />
        </a-form-item>
        <a-space>
          <a-form-item label="周期开始" required>
            <a-date-picker v-model:value="form.periodStart" value-format="YYYY-MM-DD" />
          </a-form-item>
          <a-form-item label="周期结束" required>
            <a-date-picker v-model:value="form.periodEnd" value-format="YYYY-MM-DD" />
          </a-form-item>
        </a-space>
        <a-form-item label="备注">
          <a-textarea v-model:value="form.remark" :rows="2" />
        </a-form-item>
      </a-form>
    </a-modal>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import dayjs from 'dayjs'
import { partnerAdminApi, SETTLEMENT_STATUS, formatMoney } from '@/api/partnerAdmin'

defineOptions({ name: 'PartnerCenterSettlements' })

const loading = ref(false)
const saving = ref(false)
const records = ref<any[]>([])
const total = ref(0)
const partnerOptions = ref<{ value: number; label: string }[]>([])
const query = reactive<any>({ partnerId: undefined, status: undefined, page: 1, size: 10 })
const createOpen = ref(false)
const form = reactive<any>({})

const pagination = computed(() => ({
  current: query.page,
  pageSize: query.size,
  total: total.value,
  showSizeChanger: true,
  showTotal: (t: number) => `共 ${t} 条`
}))

const statusOptions = Object.entries(SETTLEMENT_STATUS).map(([v, meta]) => ({
  value: Number(v),
  label: meta.text
}))

function statusMeta(status: number) {
  return SETTLEMENT_STATUS[status] || { text: '-', color: 'default' }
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
    const res: any = await partnerAdminApi.settlements({
      partnerId: query.partnerId,
      status: query.status,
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
  reload()
}

function onTableChange(p: any) {
  query.page = p.current
  query.size = p.pageSize
  load()
}

function openCreate() {
  const start = dayjs().startOf('month').format('YYYY-MM-DD')
  const end = dayjs().endOf('month').format('YYYY-MM-DD')
  Object.assign(form, { partnerId: undefined, periodStart: start, periodEnd: end, remark: '' })
  createOpen.value = true
}

async function createSettlement() {
  if (!form.partnerId || !form.periodStart || !form.periodEnd) {
    message.warning('伙伴与结算周期必填')
    return
  }
  saving.value = true
  try {
    await partnerAdminApi.createSettlement(form)
    message.success('结算单已生成')
    createOpen.value = false
    load()
  } finally {
    saving.value = false
  }
}

function confirm(record: any) {
  Modal.confirm({
    title: '确认结算单',
    content: `${record.settlementNo} · ${formatMoney(record.totalAmount)} 元`,
    onOk: async () => {
      await partnerAdminApi.confirmSettlement(record.id)
      message.success('已确认')
      load()
    }
  })
}

function pay(record: any) {
  Modal.confirm({
    title: '标记已付款',
    content: `确认已向伙伴支付 ${formatMoney(record.totalAmount)} 元？`,
    onOk: async () => {
      await partnerAdminApi.paySettlement(record.id)
      message.success('已标记付款')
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
.mb {
  margin-bottom: 12px;
}
.muted {
  color: var(--text-3);
}
</style>
