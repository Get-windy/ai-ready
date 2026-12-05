<template>
  <PageContainer title="伙伴考核" full-height>
    <template #headerExtra>
      <a-space>
        <a-button size="small" :loading="loading" @click="load">刷新</a-button>
        <a-button type="primary" size="small" @click="openCreate">新建考核</a-button>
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
        <a-input v-model:value="query.period" placeholder="周期，如 2026Q4" allow-clear style="width: 160px" />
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
      :scroll="{ x: 1280 }"
      @change="onTableChange"
    >
      <a-table-column title="伙伴" width="170" fixed="left">
        <template #default="{ record }">{{ partnerName(record.partnerId) }}</template>
      </a-table-column>
      <a-table-column title="周期" data-index="period" width="100" align="center" />
      <a-table-column title="租户目标" data-index="targetTenants" width="100" align="right" />
      <a-table-column title="实际新增" data-index="actualTenants" width="100" align="right" />
      <a-table-column title="实收目标(元)" width="140" align="right">
        <template #default="{ record }">{{ formatMoney(record.targetRevenue) }}</template>
      </a-table-column>
      <a-table-column title="实际实收(元)" width="140" align="right">
        <template #default="{ record }">{{ formatMoney(record.actualRevenue) }}</template>
      </a-table-column>
      <a-table-column title="得分" width="90" align="right">
        <template #default="{ record }">{{ Number(record.score || 0).toFixed(1) }}</template>
      </a-table-column>
      <a-table-column title="结论" width="100" align="center">
        <template #default="{ record }">
          <a-tag :color="resultMeta(record.result).color">{{ resultMeta(record.result).text }}</a-tag>
        </template>
      </a-table-column>
      <a-table-column title="操作" width="150" fixed="right">
        <template #default="{ record }">
          <a-space>
            <a @click="refresh(record)">重算</a>
            <a @click="openEdit(record)">编辑</a>
          </a-space>
        </template>
      </a-table-column>
    </a-table>

    <a-modal
      v-model:open="editOpen"
      :title="editingId ? '编辑考核目标' : '新建考核'"
      :confirm-loading="saving"
      destroy-on-close
      @ok="save"
    >
      <a-form :model="form" layout="vertical">
        <a-form-item label="伙伴" required>
          <a-select
            v-model:value="form.partnerId"
            show-search
            option-filter-prop="label"
            :options="partnerOptions"
            :disabled="!!editingId"
          />
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="考核周期" required>
              <a-input v-model:value="form.period" placeholder="2026Q4" :disabled="!!editingId" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="开始日期" required>
              <a-date-picker v-model:value="form.periodStart" value-format="YYYY-MM-DD" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="结束日期" required>
              <a-date-picker v-model:value="form.periodEnd" value-format="YYYY-MM-DD" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="新增租户目标">
              <a-input-number v-model:value="form.targetTenants" :min="0" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="实收目标（分）">
              <a-input-number v-model:value="form.targetRevenue" :min="0" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="备注">
          <a-textarea v-model:value="form.remark" :rows="2" />
        </a-form-item>
      </a-form>
    </a-modal>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import dayjs from 'dayjs'
import { partnerAdminApi, ASSESSMENT_RESULT, formatMoney } from '@/api/partnerAdmin'

defineOptions({ name: 'PartnerCenterAssessments' })

const loading = ref(false)
const saving = ref(false)
const records = ref<any[]>([])
const total = ref(0)
const partnerOptions = ref<{ value: number; label: string }[]>([])
const query = reactive<any>({ partnerId: undefined, period: '', page: 1, size: 10 })
const editOpen = ref(false)
const editingId = ref<number | null>(null)
const form = reactive<any>({})

const pagination = computed(() => ({
  current: query.page,
  pageSize: query.size,
  total: total.value,
  showSizeChanger: true,
  showTotal: (t: number) => `共 ${t} 条`
}))

function resultMeta(result: string) {
  return ASSESSMENT_RESULT[result] || { text: result || '-', color: 'default' }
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
    const res: any = await partnerAdminApi.assessments({
      partnerId: query.partnerId,
      period: query.period || undefined,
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
  query.period = ''
  reload()
}

function onTableChange(p: any) {
  query.page = p.current
  query.size = p.pageSize
  load()
}

function defaultPeriod() {
  const now = dayjs()
  const q = Math.floor(now.month() / 3) + 1
  return `${now.year()}Q${q}`
}

function openCreate() {
  editingId.value = null
  const period = defaultPeriod()
  // dayjs 默认未加载 quarterOfYear 插件，不能用 startOf('quarter')；
  // 按季度首月手工算出起止日期，避免依赖额外插件。
  const now = dayjs()
  const quarterStartMonth = Math.floor(now.month() / 3) * 3
  const start = now.month(quarterStartMonth).startOf('month').format('YYYY-MM-DD')
  const end = now.month(quarterStartMonth + 2).endOf('month').format('YYYY-MM-DD')
  Object.assign(form, {
    partnerId: undefined,
    period,
    periodStart: start,
    periodEnd: end,
    targetTenants: 0,
    targetRevenue: 0,
    remark: ''
  })
  editOpen.value = true
}

function openEdit(record: any) {
  editingId.value = record.id
  Object.assign(form, {
    partnerId: record.partnerId,
    period: record.period,
    periodStart: record.periodStart,
    periodEnd: record.periodEnd,
    targetTenants: record.targetTenants,
    targetRevenue: record.targetRevenue,
    remark: record.remark
  })
  editOpen.value = true
}

async function save() {
  if (!form.partnerId || !form.period || !form.periodStart || !form.periodEnd) {
    message.warning('伙伴与考核周期必填')
    return
  }
  saving.value = true
  try {
    await partnerAdminApi.saveAssessment(form)
    message.success('已保存并重算')
    editOpen.value = false
    load()
  } finally {
    saving.value = false
  }
}

async function refresh(record: any) {
  await partnerAdminApi.refreshAssessment(record.id)
  message.success('已重算')
  load()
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
</style>
