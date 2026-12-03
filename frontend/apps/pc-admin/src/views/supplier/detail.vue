<template>
  <DetailLayout
    :breadcrumb-items="breadcrumbItems"
    :title="supplier?.supplierName || ''"
    :status="getStatusLabel(supplier?.cooperationStatus)"
    :status-type="getStatusType(supplier?.cooperationStatus)"
    :show-pager="true"
    :current-index="currentIndex"
    :total-count="totalCount"
    :tabs="tabs"
    :active-tab="activeTab"
    :show-related-documents="false"
    :show-activity-log="true"
    :activity-logs="activityLogs"
    :loading="loading"
    :error="error"
    @breadcrumb-click="handleBreadcrumbClick"
    @prev="handlePrev"
    @next="handleNext"
    @tab-change="handleTabChange"
  >
    <template #header-extra>
      <a-tag :color="getLevelColor(supplier?.supplierLevel)">
        {{ supplier?.supplierLevel }}级供应商
      </a-tag>

        
      <span class="shortcut-hints">
        <span class="shortcut-hint"><kbd>Ctrl+R</kbd> 刷新</span>
        <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
      </span>
    </template>

    <template #actions>
      <a-button
        type="primary"
        @click="handleEdit"
      >
        编辑
      </a-button>
      <a-button @click="handleEvaluate">
        绩效评估
      </a-button>
      <a-button @click="handleAddPoints">
        增加积分
      </a-button>
      <a-button @click="handleConsumePoints">
        消费积分
      </a-button>
    </template>

    <!-- 基本信息 Tab -->
    <template #tab-basic>
      <a-row :gutter="24">
        <a-col :span="12">
          <a-descriptions
            :column="1"
            bordered
            size="small"
            title="基础信息"
          >
            <a-descriptions-item label="供应商编码">
              {{ supplier?.supplierCode }}
            </a-descriptions-item>
            <a-descriptions-item label="供应商名称">
              {{ supplier?.supplierName }}
            </a-descriptions-item>
            <a-descriptions-item label="简称">
              {{ supplier?.shortName || '-' }}
            </a-descriptions-item>
            <a-descriptions-item label="供应商等级">
              <a-tag :color="getLevelColor(supplier?.supplierLevel)">
                {{ supplier?.supplierLevel }}级
              </a-tag>
            </a-descriptions-item>
            <a-descriptions-item label="合作状态">
              <a-tag :color="getStatusColor(supplier?.cooperationStatus)">
                {{ getStatusLabel(supplier?.cooperationStatus) }}
              </a-tag>
            </a-descriptions-item>
            <a-descriptions-item label="门户状态">
              <a-tag :color="supplier?.portalStatus === 1 ? 'purple' : 'default'">
                {{ supplier?.portalStatus === 1 ? '已激活' : supplier?.portalStatus === 2 ? '已禁用' : '未激活' }}
              </a-tag>
            </a-descriptions-item>
          </a-descriptions>
        </a-col>
        <a-col :span="12">
          <a-descriptions
            :column="1"
            bordered
            size="small"
            title="联系信息"
          >
            <a-descriptions-item label="联系人">
              {{ supplier?.contactPerson || '-' }}
            </a-descriptions-item>
            <a-descriptions-item label="联系电话">
              {{ supplier?.contactPhone || '-' }}
            </a-descriptions-item>
            <a-descriptions-item label="邮箱">
              {{ supplier?.email || '-' }}
            </a-descriptions-item>
            <a-descriptions-item label="地址">
              {{ supplier?.province }}{{ supplier?.city }} {{ supplier?.address || '-' }}
            </a-descriptions-item>
          </a-descriptions>
          <a-descriptions
            :column="1"
            bordered
            size="small"
            title="财务信息"
            style="margin-top: 16px"
          >
            <a-descriptions-item label="开户银行">
              {{ supplier?.bankName || '-' }}
            </a-descriptions-item>
            <a-descriptions-item label="银行账号">
              {{ supplier?.bankAccount || '-' }}
            </a-descriptions-item>
            <a-descriptions-item label="税号">
              {{ supplier?.taxNumber || '-' }}
            </a-descriptions-item>
          </a-descriptions>
        </a-col>
      </a-row>
      <a-row
        :gutter="24"
        style="margin-top: 16px"
      >
        <a-col :span="24">
          <a-descriptions
            :column="1"
            bordered
            size="small"
            title="评分信息"
          >
            <a-descriptions-item label="综合评分">
              <a-rate
                :value="Math.round((supplier?.comprehensiveScore || 0) / 20)"
                disabled
                allow-half
                style="font-size: 16px"
              />
              <span style="margin-left: 8px; font-weight: 600">{{ formatScore(supplier?.comprehensiveScore) }}</span>
            </a-descriptions-item>
            <a-descriptions-item label="总积分">
              {{ supplier?.totalPoints || 0 }}
            </a-descriptions-item>
            <a-descriptions-item label="创建时间">
              {{ supplier?.createTime || '-' }}
            </a-descriptions-item>
            <a-descriptions-item label="备注">
              {{ supplier?.remark || '-' }}
            </a-descriptions-item>
          </a-descriptions>
        </a-col>
      </a-row>
    </template>

    <!-- 绩效记录 Tab -->
    <template #tab-performance>
      <BillTableList
        :columns="performanceVxeColumns"
        :data-source="performances"
        :pagination="{ current: 1, pageSize: 10, total: 0 }"
        row-key="id"
        :show-toolbar="false"
        :selectable="false"
        :show-add="false"
        :show-search="false"
        :show-export="false"
        :show-batch-delete="false"
      >
        <template #comprehensiveScoreCell="{ record }">
          <a-rate
            :value="Math.round(record.comprehensiveScore / 20)"
            disabled
            allow-half
            style="font-size: 12px"
          />
        </template>
      </BillTableList>
    </template>

    <!-- 询价报价 Tab -->
    <template #tab-inquiry>
      <BillTableList
        :columns="inquiryVxeColumns"
        :data-source="inquiries"
        :pagination="{ current: 1, pageSize: 10, total: 0 }"
        row-key="id"
        :show-toolbar="false"
        :selectable="false"
        :show-add="false"
        :show-search="false"
        :show-export="false"
        :show-batch-delete="false"
      >
        <template #quotationStatusCell="{ record }">
          <a-tag :color="getQuotationStatusColor(record.quotationStatus)">
            {{ getQuotationStatusLabel(record.quotationStatus) }}
          </a-tag>
        </template>
        <template #quotationAmountCell="{ record }">
          ¥{{ record.quotationAmount?.toFixed(2) || '-' }}
        </template>
      </BillTableList>
    </template>

    <!-- 积分记录 Tab -->
    <template #tab-points>
      <BillTableList
        :columns="pointsVxeColumns"
        :data-source="pointsRecords"
        :pagination="{ current: 1, pageSize: 10, total: 0 }"
        row-key="id"
        :show-toolbar="false"
        :selectable="false"
        :show-add="false"
        :show-search="false"
        :show-export="false"
        :show-batch-delete="false"
      >
        <template #changeAmountCell="{ record }">
          <span :style="{ color: record.changeAmount > 0 ? 'var(--success-600)' : '#d93a3f', fontWeight: 600 }">
            {{ record.changeAmount > 0 ? '+' : '' }}{{ record.changeAmount }}
          </span>
        </template>
        <template #balanceCell="{ record }">
          <span style="font-weight: 600">{{ record.balance }}</span>
        </template>
      </BillTableList>
    </template>
  </DetailLayout>

  <a-modal
    v-model:open="addPointsVisible"
    title="增加积分"
    width="460px"
    :confirm-loading="addPointsSubmitting"
    @ok="handleAddPointsOk"
    @cancel="addPointsVisible = false"
  >
    <a-form
      :model="addPointsForm"
      :label-col="{ span: 6 }"
      :wrapper-col="{ span: 16 }"
    >
      <a-form-item label="当前积分">
        {{ supplier?.totalPoints ?? 0 }}
      </a-form-item>
      <a-form-item
        label="增加积分"
        required
      >
        <a-input-number
          v-model:value="addPointsForm.points"
          size="small"
          :min="1"
          style="width: 100%"
          placeholder="请输入增加积分数"
        />
      </a-form-item>
      <a-form-item
        label="原因"
        required
      >
        <a-input
          v-model:value="addPointsForm.reason"
          size="small"
          placeholder="请输入积分增加原因"
        />
      </a-form-item>
      <a-form-item label="日期">
        <a-date-picker
          v-model:value="addPointsForm.date"
          size="small"
          style="width: 100%"
        />
      </a-form-item>
    </a-form>
  </a-modal>

  <a-modal
    v-model:open="consumePointsVisible"
    title="消费积分"
    width="460px"
    :confirm-loading="consumePointsSubmitting"
    @ok="handleConsumePointsOk"
    @cancel="consumePointsVisible = false"
  >
    <a-form
      :model="consumePointsForm"
      :label-col="{ span: 6 }"
      :wrapper-col="{ span: 16 }"
    >
      <a-form-item label="当前积分">
        {{ supplier?.totalPoints ?? 0 }}
      </a-form-item>
      <a-form-item
        label="消费积分"
        required
      >
        <a-input-number
          v-model:value="consumePointsForm.points"
          size="small"
          :min="1"
          :max="supplier?.totalPoints ?? 0"
          style="width: 100%"
          placeholder="请输入消费积分数"
        />
      </a-form-item>
      <a-form-item
        label="用途"
        required
      >
        <a-input
          v-model:value="consumePointsForm.reason"
          size="small"
          placeholder="请输入积分消费用途"
        />
      </a-form-item>
      <a-form-item label="日期">
        <a-date-picker
          v-model:value="consumePointsForm.date"
          size="small"
          style="width: 100%"
        />
      </a-form-item>
    </a-form>
  </a-modal>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import { DetailLayout } from '@ai-ready/components'
import BillTableList from '@/components/BillTableList/BillTableList.vue'
import request from '@/utils/request'
import { supplierApi, type Supplier } from '@/api/supplier'

// ── 防抖工具 ────────────────────────────────────────────
const clickLocks = new Map<string, boolean>()
function debounceClick(key: string, fn: (...args: any[]) => any) {
  return (...args: any[]) => {
    if (clickLocks.get(key)) return
    clickLocks.set(key, true)
    try { fn(...args) } finally { setTimeout(() => clickLocks.delete(key), 300) }
  }
}

const router = useRouter()
const route = useRoute()

const supplier = ref<Supplier | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)
const currentIndex = ref(1)
const totalCount = ref(1)
const activeTab = ref('basic')

const addPointsVisible = ref(false)
const addPointsSubmitting = ref(false)
const addPointsForm = ref({ points: 0, reason: '', date: new Date().toISOString().slice(0, 10) })

const consumePointsVisible = ref(false)
const consumePointsSubmitting = ref(false)
const consumePointsForm = ref({ points: 0, reason: '', date: new Date().toISOString().slice(0, 10) })

const performances = ref<any[]>([])
const inquiries = ref<any[]>([])
const pointsRecords = ref<any[]>([])

const breadcrumbItems = computed(() => [
  { text: '供应商管理', path: '/supplier' },
  { text: supplier.value?.supplierName || '' }
])

const tabs = [
  { key: 'basic', label: '基本信息' },
  { key: 'performance', label: '绩效记录', count: performances.value.length },
  { key: 'inquiry', label: '询价报价', count: inquiries.value.length },
  { key: 'points', label: '积分记录', count: pointsRecords.value.length }
]

const activityLogs = computed(() => {
  const logs = []
  if (supplier.value) {
    logs.push({ id: 1, time: supplier.value.createTime || '', user: '系统', action: '创建供应商' })
    if (supplier.value.updateTime && supplier.value.updateTime !== supplier.value.createTime) {
      logs.push({ id: 2, time: supplier.value.updateTime, user: '管理员', action: '更新供应商信息' })
    }
  }
  performances.value.slice(0, 3).forEach((p, i) => {
    logs.push({ id: i + 10, time: p.evaluateTime || '', user: p.evaluator || '系统', action: `绩效评估: ${formatScore(p.comprehensiveScore)}分` })
  })
  return logs
})

const performanceVxeColumns = [
  { field: 'period', title: '评估周期', width: 120 },
  { field: 'qualityScore', title: '质量评分', width: 80 },
  { field: 'deliveryScore', title: '交付评分', width: 80 },
  { field: 'priceScore', title: '价格评分', width: 80 },
  { field: 'serviceScore', title: '服务评分', width: 80 },
  { field: 'comprehensiveScore', title: '综合评分', width: 120, slotName: 'comprehensiveScoreCell' },
  { field: 'evaluateTime', title: '评估时间', width: 140 },
  { field: 'evaluator', title: '评估人', width: 100 }
]

const inquiryVxeColumns = [
  { field: 'inquiryNo', title: '询价单号', width: 160 },
  { field: 'inquiryTitle', title: '询价标题' },
  { field: 'quotationAmount', title: '报价金额', width: 120, slotName: 'quotationAmountCell' },
  { field: 'quotationStatus', title: '报价状态', width: 100, slotName: 'quotationStatusCell' },
  { field: 'createTime', title: '创建时间', width: 150 }
]

const pointsVxeColumns = [
  { field: 'changeAmount', title: '变动金额', width: 100, slotName: 'changeAmountCell' },
  { field: 'balance', title: '余额', width: 80, slotName: 'balanceCell' },
  { field: 'description', title: '来源/用途' },
  { field: 'createTime', title: '时间', width: 150 }
]

// ── 数据加载 ──────────────────────────────────────────
const loadSupplierDetail = async () => {
  loading.value = true; error.value = null
  try {
    // 雪花 id 超出 JS 安全整数，Number() 会丢精度；保持字符串原样透传
    const id = route.params.id as string
    if (!id) { error.value = '无效的供应商ID'; return }
    supplier.value = await supplierApi.getById(id)
  } catch (err: any) {
    console.warn('[供应商] 获取详情失败', err)
    error.value = err?.message || '获取供应商详情失败'
  } finally {
    loading.value = false
  }
}

const loadPerformances = async () => {
  try {
    const id = route.params.id as string
    if (!id) return
    performances.value = (await supplierApi.getPerformanceHistory(id)) || []
  } catch (err) { console.warn('[供应商] 加载绩效记录失败', err); performances.value = [] }
}

const loadInquiries = async () => {
  try {
    const id = route.params.id as string
    if (!id) return
    inquiries.value = (await supplierApi.getInquiries(id)) || []
  } catch (err) { console.warn('[供应商] 加载询价记录失败', err); inquiries.value = [] }
}

const loadPointsRecords = async () => {
  try {
    const id = route.params.id as string
    if (!id) return
    pointsRecords.value = (await supplierApi.getPointsRecords(id)) || []
  } catch (err) { console.warn('[供应商] 加载积分记录失败', err); pointsRecords.value = [] }
}

// ── 操作 ──────────────────────────────────────────────
const handleBreadcrumbClick = (item: any) => { if (item.path) router.push(item.path) }

const handlePrev = async () => {
  const prevId = supplier.value ? supplier.value.id - 1 : 0
  if (prevId < 1) {
    message.warning('已是第一条')
    return
  }
  try {
    await supplierApi.getById(prevId)
    router.push(`/supplier/detail/${prevId}`)
  } catch (err) {
    console.warn('[供应商] 上一条记录不存在', err)
    message.warning('已是第一条')
  }
}

const handleNext = async () => {
  const nextId = supplier.value ? supplier.value.id + 1 : 1
  try {
    await supplierApi.getById(nextId)
    router.push(`/supplier/detail/${nextId}`)
  } catch (err) {
    console.warn('[供应商] 下一条记录不存在', err)
    message.warning('已是最后一条')
  }
}
const handleTabChange = (key: string) => { activeTab.value = key }
const handleEdit = () => router.push(`/supplier/edit/${route.params.id}`)
const handleEvaluate = () => router.push(`/supplier/performance/${route.params.id}/evaluate`)

const handleAddPoints = () => {
  addPointsForm.value = { points: 0, reason: '', date: new Date().toISOString().slice(0, 10) }
  addPointsVisible.value = true
}

const handleAddPointsOk = async () => {
  if (!addPointsForm.value.points || addPointsForm.value.points < 1) {
    message.warning('请输入有效的积分数')
    return
  }
  if (!addPointsForm.value.reason.trim()) {
    message.warning('请输入积分增加原因')
    return
  }
  addPointsSubmitting.value = true
  try {
    // ⚠️ 后端是 SupplierPortalController（前缀 `/api/v1/supplier-portal`）的
    //    `@PostMapping("/points/{supplierId}/add")`，入参为 `@RequestParam points/reason/ruleId`。
    //    原实现打的是 `/supplier-portal/...`（缺 `/v1`，必 404）且发 JSON body（补前缀后仍会 400）。
    //    后端不接受 date，故不再发送该字段。
    await request.post(`/v1/supplier-portal/points/${supplier.value!.id}/add`, null, {
      params: {
        points: addPointsForm.value.points,
        reason: addPointsForm.value.reason
      }
    })
    console.warn('[供应商] 操作成功: 增加积分')
    message.success(`成功增加 ${addPointsForm.value.points} 积分`)
    addPointsVisible.value = false
    loadSupplierDetail()
    loadPointsRecords()
  } catch (err: any) {
    console.warn('[供应商] 增加积分失败', err)
    message.error(err?.message || '增加积分失败')
  } finally {
    addPointsSubmitting.value = false
  }
}

const handleConsumePoints = () => {
  consumePointsForm.value = { points: 0, reason: '', date: new Date().toISOString().slice(0, 10) }
  consumePointsVisible.value = true
}

const handleConsumePointsOk = async () => {
  const available = supplier.value?.totalPoints ?? 0
  if (!consumePointsForm.value.points || consumePointsForm.value.points < 1) {
    message.warning('请输入有效的积分数')
    return
  }
  if (consumePointsForm.value.points > available) {
    message.warning(`消费积分不能超过当前积分(${available})`)
    return
  }
  if (!consumePointsForm.value.reason.trim()) {
    message.warning('请输入积分消费用途')
    return
  }
  consumePointsSubmitting.value = true
  try {
    // 同 handleAddPointsOk：必须带 `/v1` 前缀，且后端是 @RequestParam（query 传参），后端不接受 date
    await request.post(`/v1/supplier-portal/points/${supplier.value!.id}/consume`, null, {
      params: {
        points: consumePointsForm.value.points,
        reason: consumePointsForm.value.reason
      }
    })
    console.warn('[供应商] 操作成功: 消费积分')
    message.success(`成功消费 ${consumePointsForm.value.points} 积分`)
    consumePointsVisible.value = false
    loadSupplierDetail()
    loadPointsRecords()
  } catch (err: any) {
    console.warn('[供应商] 积分消费失败', err)
    message.error(err?.message || '积分消费失败')
  } finally {
    consumePointsSubmitting.value = false
  }
}

// ── 辅助 ──────────────────────────────────────────────
const formatScore = (score?: number) => score ? score.toFixed(1) : '0.0'
const getLevelColor = (level?: string) => {
  const colors: Record<string, string> = { A: 'var(--success-600)', B: 'var(--brand-500)', C: 'var(--warning-600)', D: '#d93a3f', E: 'var(--text-3)' }
  return level ? (colors[level] || 'var(--text-3)') : 'var(--text-3)'
}
const getStatusColor = (status?: number) => {
  const colors: Record<number, string> = { 1: 'green', 2: 'orange', 3: 'red', 4: 'default' }
  return status ? (colors[status] || 'default') : 'default'
}
const getStatusLabel = (status?: number) => {
  const labels: Record<number, string> = { 1: '正常合作', 2: '暂停合作', 3: '终止合作', 4: '潜在供应商' }
  return status ? (labels[status] || '未知') : '未知'
}
const getStatusType = (status?: number): 'success' | 'warning' | 'danger' | 'info' | 'default' => {
  const types: Record<number, any> = { 1: 'success', 2: 'warning', 3: 'danger', 4: 'info' }
  return status ? (types[status] || 'default') : 'default'
}
const getQuotationStatusColor = (status?: number) => {
  const colors: Record<number, string> = { 0: 'default', 1: 'blue', 2: 'green', 3: 'red' }
  return status !== undefined ? (colors[status] || 'default') : 'default'
}
const getQuotationStatusLabel = (status?: number) => {
  const labels: Record<number, string> = { 0: '待报价', 1: '已报价', 2: '已接受', 3: '已拒绝' }
  return status !== undefined ? (labels[status] || '未知') : '未知'
}

function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'F5' || (e.ctrlKey && e.key === 'r')) { e.preventDefault(); /* no-op: detail page */ }
}

onMounted(() => {
  loadSupplierDetail()
  loadPerformances()
  loadInquiries()
  loadPointsRecords()
  document.addEventListener('keydown', handleKeydown)
})

onUnmounted(() => {
  document.removeEventListener('keydown', handleKeydown)
})

defineExpose({ handleQuery: loadSupplierDetail })
</script>

<style scoped>
/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) {
  height: 28px; line-height: 28px;
}
:deep(.ant-select-single.ant-select-sm .ant-select-selector) { line-height: 26px; }
:deep(.ant-input-number-sm input) { height: 26px; }

/* ── 快捷键提示 ──────────────────────── */
.shortcut-hints {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3);
  user-select: none;
}
.shortcut-hint {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 4px;
  border-radius: 3px;
  background: var(--surface-sunken);
}
.shortcut-hint kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 3px;
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border-default);
  border-radius: 3px;
  box-shadow: 0 1px 0 #cbd5e1;
  line-height: 18px;
}

</style>
