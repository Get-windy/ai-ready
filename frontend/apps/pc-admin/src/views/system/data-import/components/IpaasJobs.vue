<template>
  <div class="ipaas-jobs">
    <div class="panel-toolbar">
      <div class="panel-heading">
        <h3>任务运行</h3>
        <span class="panel-desc">
          iPaaS 每次同步都会生成一条作业，按步骤（单据类型）执行；这里看进度、结果与失败原因
        </span>
      </div>
      <a-space :size="8">
        <a-button
          type="primary"
          size="small"
          @click="openTrigger"
        >
          <template #icon>
            <ThunderboltOutlined />
          </template>
          手动触发
        </a-button>
        <a-button
          size="small"
          :loading="loading"
          @click="reload"
        >
          <template #icon>
            <ReloadOutlined />
          </template>
          刷新
        </a-button>
      </a-space>
    </div>

    <!-- 筛选 -->
    <div class="filter-bar">
      <a-select
        v-model:value="filters.status"
        size="small"
        style="width: 140px"
        :options="statusOptions"
        @change="onFilterChange"
      />
      <a-select
        v-model:value="filters.configId"
        size="small"
        style="width: 200px"
        :options="configOptions"
        allow-clear
        show-search
        option-filter-prop="label"
        placeholder="全部同步配置"
        @change="onFilterChange"
      />
      <a-range-picker
        v-model:value="filters.range"
        size="small"
        value-format="YYYY-MM-DD"
        :placeholder="['开始日期', '结束日期']"
        style="width: 240px"
        @change="onFilterChange"
      />
      <a-button
        size="small"
        @click="resetFilters"
      >
        重置
      </a-button>
    </div>

    <ArVxeTable
      :columns="columns"
      :data-source="rows"
      :pagination="pagination"
      :loading="loading"
      size="small"
      row-key="id"
      :scroll="{ x: 1320 }"
      @change="onTableChange"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'status'">
          <a-tag :color="jobStatusColor(record.status)">
            {{ jobStatusLabel(record.status) }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'configName'">
          {{ configLabel(record.configId) }}
        </template>
        <template v-else-if="column.key === 'triggerType'">
          {{ triggerLabel(record.triggerType) }}
        </template>
        <template v-else-if="column.key === 'syncType'">
          <a-tag :color="record.syncType === 'full' ? 'blue' : 'cyan'">
            {{ record.syncType === 'full' ? '全量' : '增量' }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'progress'">
          <div class="progress-cell">
            <a-progress
              :percent="jobPercent(record)"
              :size="[80, 6]"
              :show-info="false"
              :status="record.status === 'failed' ? 'exception' : 'normal'"
            />
            <span class="progress-text">
              {{ formatNumber(record.finishedSteps) }}/{{ formatNumber(record.totalSteps) }} 步
            </span>
          </div>
        </template>
        <template v-else-if="column.key === 'records'">
          <a-tooltip :title="recordsTip(record)">
            <span>
              同步 {{ formatNumber(record.recordsSynced) }}
              <span
                v-if="(record.recordsFailed || 0) > 0"
                class="text-danger"
              >/ 失败 {{ formatNumber(record.recordsFailed) }}</span>
            </span>
          </a-tooltip>
        </template>
        <template v-else-if="column.key === 'startedAt'">
          {{ formatServerTimeLocal(record.startedAt) }}
        </template>
        <template v-else-if="column.key === 'durationMs'">
          {{ formatDuration(record.durationMs) }}
        </template>
        <template v-else-if="column.key === 'errorMessage'">
          <span
            v-if="record.errorMessage"
            class="text-danger ellipsis"
            :title="record.errorMessage"
          >{{ record.errorMessage }}</span>
          <span
            v-else
            class="text-muted"
          >-</span>
        </template>
        <template v-else-if="column.key === 'action'">
          <a-button
            type="link"
            size="small"
            @click="openDetail(record)"
          >
            详情
          </a-button>
        </template>
      </template>
    </ArVxeTable>

    <!-- 任务详情抽屉 -->
    <a-drawer
      :open="detailVisible"
      title="任务详情"
      width="820px"
      @close="detailVisible = false"
    >
      <a-spin :spinning="detailLoading">
        <template v-if="detailJob">
          <a-descriptions
            :column="2"
            size="small"
            bordered
          >
            <a-descriptions-item label="状态">
              <a-tag :color="jobStatusColor(detailJob.status)">
                {{ jobStatusLabel(detailJob.status) }}
              </a-tag>
            </a-descriptions-item>
            <a-descriptions-item label="作业号">
              {{ detailJob.jobId || '-' }}
            </a-descriptions-item>
            <a-descriptions-item label="同步配置">
              {{ configLabel(detailJob.configId) }}
            </a-descriptions-item>
            <a-descriptions-item label="触发方式">
              {{ triggerLabel(detailJob.triggerType) }}
            </a-descriptions-item>
            <a-descriptions-item label="同步类型">
              {{ detailJob.syncType === 'full' ? '全量' : '增量' }}
            </a-descriptions-item>
            <a-descriptions-item label="开始时间">
              {{ formatServerTimeLocal(detailJob.startedAt) }}
            </a-descriptions-item>
            <a-descriptions-item label="结束时间">
              {{ formatServerTimeLocal(detailJob.finishedAt) }}
            </a-descriptions-item>
            <a-descriptions-item label="耗时">
              {{ formatDuration(detailJob.durationMs) }}
            </a-descriptions-item>
            <a-descriptions-item label="步骤">
              {{ formatNumber(detailJob.finishedSteps) }} / {{ formatNumber(detailJob.totalSteps) }}
            </a-descriptions-item>
            <a-descriptions-item label="数据行（总/成功/失败）">
              {{ formatNumber(detailJob.recordsTotal) }} / {{ formatNumber(detailJob.recordsSynced) }}
              / {{ formatNumber(detailJob.recordsFailed) }}
            </a-descriptions-item>
            <a-descriptions-item
              label="新增 / 更新 / 跳过"
              :span="2"
            >
              {{ formatNumber(detailJob.recordsCreated) }} / {{ formatNumber(detailJob.recordsUpdated) }}
              / {{ formatNumber(detailJob.recordsSkipped) }}
            </a-descriptions-item>
            <a-descriptions-item
              label="单据类型"
              :span="2"
            >
              <a-tag
                v-for="bt in toStringArray(detailJob.billTypes)"
                :key="bt"
                size="small"
              >
                {{ bt }}
              </a-tag>
              <span v-if="toStringArray(detailJob.billTypes).length === 0">-</span>
            </a-descriptions-item>
          </a-descriptions>

          <div
            v-if="detailJob.errorMessage"
            class="detail-block"
          >
            <div class="detail-block-title">
              错误信息
            </div>
            <pre class="code-block">{{ detailJob.errorMessage }}</pre>
          </div>

          <div class="detail-block">
            <div class="detail-block-title">
              执行步骤
            </div>
            <ArVxeTable
              :columns="stepColumns"
              :data-source="detailSteps"
              :pagination="false"
              size="small"
              row-key="stepKey"
            >
              <template #bodyCell="{ column, record }">
                <template v-if="column.key === 'stepName'">
                  {{ stepLabel(record) }}
                </template>
                <template v-else-if="column.key === 'status'">
                  <a-tag :color="jobStatusColor(record.status)">
                    {{ jobStatusLabel(record.status) }}
                  </a-tag>
                </template>
                <template v-else-if="column.key === 'records'">
                  {{ formatNumber(record.recordsSynced) }}
                  <span
                    v-if="(record.recordsFailed || 0) > 0"
                    class="text-danger"
                  >/ {{ formatNumber(record.recordsFailed) }}</span>
                </template>
                <template v-else-if="column.key === 'durationMs'">
                  {{ formatDuration(record.durationMs) }}
                </template>
                <template v-else-if="column.key === 'errorMessage'">
                  <span
                    v-if="record.errorMessage"
                    class="text-danger ellipsis"
                    :title="record.errorMessage"
                  >{{ record.errorMessage }}</span>
                  <span
                    v-else
                    class="text-muted"
                  >-</span>
                </template>
              </template>
            </ArVxeTable>
          </div>
        </template>
        <a-empty
          v-else-if="!detailLoading"
          :image="simpleImage"
          description="没有取到任务详情"
        />
      </a-spin>
    </a-drawer>

    <!-- 手动触发抽屉 -->
    <a-drawer
      :open="triggerVisible"
      title="手动触发同步"
      width="480px"
      @close="triggerVisible = false"
    >
      <a-form
        layout="vertical"
      >
        <a-form-item
          label="同步配置"
          required
        >
          <a-select
            v-model:value="triggerForm.configId"
            placeholder="选择要触发的同步配置"
            :options="configOptionsWithoutAll"
            show-search
            option-filter-prop="label"
          />
        </a-form-item>
        <a-form-item
          label="同步类型"
          required
        >
          <a-radio-group v-model:value="triggerForm.syncType">
            <a-radio value="incremental">
              增量
            </a-radio>
            <a-radio value="full">
              全量
            </a-radio>
          </a-radio-group>
          <div class="form-tip">
            增量只拉取上次成功之后的新数据；全量会把历史重新拉一遍（耗时更长）
          </div>
        </a-form-item>
        <a-form-item label="单据类型（可选）">
          <a-select
            v-model:value="triggerForm.billTypes"
            mode="multiple"
            allow-clear
            placeholder="不选 = 按配置里的全部单据类型"
            :options="billTypeOptions"
            show-search
            option-filter-prop="label"
          />
          <div class="form-tip">
            仅在明确只想跑某几类单据时选择，避免整批同步耗时过长
          </div>
        </a-form-item>
        <a-form-item label="强制重跑">
          <a-switch
            v-model:checked="triggerForm.force"
            checked-children="开"
            un-checked-children="关"
          />
          <div class="form-tip">
            开启后跳过「上次已同步」判断，即使该类上次已完整同步也重新拉取
          </div>
        </a-form-item>
        <a-alert
          type="info"
          show-icon
          message="触发后引擎异步执行，接口只代表任务已受理；执行结果请在本页刷新查看"
        />
      </a-form>
      <template #footer>
        <a-space>
          <a-button @click="triggerVisible = false">
            取消
          </a-button>
          <a-button
            type="primary"
            :loading="triggerBusy"
            @click="submitTrigger"
          >
            确认触发
          </a-button>
        </a-space>
      </template>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { Empty, message } from 'ant-design-vue'
import { ReloadOutlined, ThunderboltOutlined } from '@ant-design/icons-vue'
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import {
  formatDuration,
  formatNumber,
  formatServerTimeLocal,
  jobStatusColor,
  jobStatusLabel,
  syncIpaasApi,
  toStringArray,
  type IpaasJob,
  type IpaasJobDetail,
  type IpaasJobStep,
} from '@/api/syncIpaas'

/** 同步配置下拉项（由父页面注入，避免本组件重复请求配置接口） */
interface ConfigOption {
  id: number | string
  label: string
  sourceType?: string
  /** 配置启用状态（1=启用）；用于触发前拦截停用配置 */
  status?: number | string
  /** 凭据是否可用；false 时后端已带 credentialError 说明 */
  credentialValid?: boolean
  credentialError?: string
  /** 该配置可同步的单据类型（用于触发抽屉的单据类型多选） */
  billTypes?: Array<{ code: string; name?: string }>
}

const props = withDefaults(defineProps<{
  configs?: ConfigOption[]
}>(), {
  configs: () => [],
})

const emit = defineEmits<{
  /** 需要父级切到「同步配置」Tab（例如还没配置就去触发） */
  navigate: [key: string]
}>()

const simpleImage = Empty.PRESENTED_IMAGE_SIMPLE

// ── 筛选 ──
const filters = reactive<{
  status: string
  configId: number | string | undefined
  range: [string, string] | null
}>({
  status: '',
  configId: undefined,
  range: null,
})

const statusOptions = [
  { label: '全部状态', value: '' },
  { label: '排队中', value: 'pending' },
  { label: '运行中', value: 'running' },
  { label: '成功', value: 'success' },
  { label: '部分成功', value: 'partial' },
  { label: '失败', value: 'failed' },
  { label: '已跳过', value: 'skipped' },
]

const configOptions = computed(() => [
  { label: '全部同步配置', value: '' },
  ...props.configs.map(c => ({ label: c.label, value: c.id })),
])

const configOptionsWithoutAll = computed(() =>
  props.configs.map(c => ({ label: c.label, value: c.id })),
)

/** 触发抽屉里可选的单据类型：跟随所选配置的注册表 */
const billTypeOptions = computed(() => {
  const cfg = props.configs.find(c => String(c.id) === String(triggerForm.configId))
  return (cfg?.billTypes || []).map(b => ({ label: b.name ? `${b.name}（${b.code}）` : b.code, value: b.code }))
})

function configLabel(configId?: number | string | null): string {
  if (configId === undefined || configId === null || configId === '') return '-'
  const hit = props.configs.find(c => String(c.id) === String(configId))
  return hit ? hit.label : `#${configId}`
}

function triggerLabel(value?: string): string {
  if (!value) return '-'
  const map: Record<string, string> = {
    cron: '定时',
    schedule: '定时',
    manual: '手动',
    retry: '重试',
    auto: '自动',
  }
  return map[value] || value
}

// ── 列表 ──
const rows = ref<IpaasJob[]>([])
const loading = ref(false)
const page = reactive({ pageNum: 1, pageSize: 20, total: 0 })

const pagination = computed(() => ({
  current: page.pageNum,
  pageSize: page.pageSize,
  total: page.total,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}))

const columns = [
  { title: '状态', key: 'status', width: 100, fixed: 'left' as const },
  { title: '同步配置', key: 'configName', width: 160, ellipsis: true },
  { title: '触发方式', key: 'triggerType', width: 90 },
  { title: '同步类型', key: 'syncType', width: 90 },
  { title: '进度', key: 'progress', width: 180 },
  { title: '数据行', key: 'records', width: 170 },
  { title: '开始时间', key: 'startedAt', width: 170 },
  { title: '耗时', key: 'durationMs', width: 90, align: 'center' as const },
  { title: '错误摘要', key: 'errorMessage', ellipsis: true },
  { title: '操作', key: 'action', width: 80, align: 'center' as const, fixed: 'right' as const },
]

const stepColumns = [
  { title: '#', dataIndex: 'stepNo', key: 'stepNo', width: 60, align: 'center' as const },
  { title: '步骤 / 单据类型', key: 'stepName', width: 200, ellipsis: true },
  { title: '状态', key: 'status', width: 100 },
  { title: '行数（成功/失败）', key: 'records', width: 150 },
  { title: '耗时', key: 'durationMs', width: 90, align: 'center' as const },
  { title: '错误', key: 'errorMessage', ellipsis: true },
]

/** 步骤行必须有唯一 key：后端不一定给 id，这里用「序号 + 单据类型」兜底 */
const detailSteps = computed(() =>
  (detail.value?.steps || []).map((s: IpaasJobStep, index: number) => ({
    ...s,
    stepKey: `${s.id ?? index}-${s.billType ?? s.stepName ?? index}`,
  })),
)

/**
 * 步骤名：后端不一定给 `stepName`（契约里只列了 job 字段，steps 未逐一约定），
 * 所以按「步骤名 → 单据类型 → 序号」依次兜底，保证每一行都读得出「这一步是什么」。
 */
function stepLabel(record: { stepName?: string; billType?: string; stepNo?: number }): string {
  return record.stepName || record.billType || (record.stepNo ? `第 ${record.stepNo} 步` : '-')
}

function jobPercent(record: IpaasJob): number {
  const total = Number(record.totalSteps) || 0
  const finished = Number(record.finishedSteps) || 0
  if (total <= 0) return record.status === 'success' ? 100 : 0
  return Math.min(100, Math.round((finished / total) * 100))
}

function recordsTip(record: IpaasJob): string {
  return `总计 ${formatNumber(record.recordsTotal)} · 同步 ${formatNumber(record.recordsSynced)}`
    + ` · 新增 ${formatNumber(record.recordsCreated)} · 更新 ${formatNumber(record.recordsUpdated)}`
    + ` · 跳过 ${formatNumber(record.recordsSkipped)} · 失败 ${formatNumber(record.recordsFailed)}`
}

async function loadJobs() {
  loading.value = true
  try {
    const res = await syncIpaasApi.jobs({
      status: filters.status || undefined,
      configId: filters.configId,
      from: filters.range?.[0],
      to: filters.range?.[1],
      pageNum: page.pageNum,
      pageSize: page.pageSize,
    })
    rows.value = Array.isArray(res?.records) ? res.records : []
    page.total = Number(res?.total) || 0
    // 后端可能纠正页码（例如请求页超出范围），以它返回的为准
    if (res?.current) page.pageNum = Number(res.current)
    if (res?.size) page.pageSize = Number(res.size)
  } catch (e) {
    rows.value = []
    page.total = 0
    message.error('加载任务列表失败，请稍后重试')
  } finally {
    loading.value = false
  }
  // 每次加载后都对一次轮询状态：刷新/翻页拿到新的 running 任务时，
  // 不能等用户再点一次刷新才动起来。
  ensurePoll()
}

function onFilterChange() {
  page.pageNum = 1
  void loadJobs()
}

function resetFilters() {
  filters.status = ''
  filters.configId = undefined
  filters.range = null
  onFilterChange()
}

/** ArVxeTable 的分页变化统一从 change 事件里取（pagination 对象） */
function onTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || page.pageSize
  if (current === page.pageNum && size === page.pageSize) return
  page.pageNum = current
  page.pageSize = size
  void loadJobs()
}

function reload() {
  void loadJobs()
}

// ── 详情 ──
const detailVisible = ref(false)
const detailLoading = ref(false)
const detail = ref<IpaasJobDetail | null>(null)
const detailJob = computed(() => detail.value?.job || null)

async function openDetail(record: IpaasJob) {
  const jobId = record.jobId || String(record.id ?? '')
  detailVisible.value = true
  detail.value = { job: record, steps: [] }
  if (!jobId) {
    message.warning('该任务没有作业号，无法查看步骤明细')
    return
  }
  detailLoading.value = true
  try {
    const res = await syncIpaasApi.jobDetail(jobId)
    detail.value = {
      job: res?.job || record,
      steps: Array.isArray(res?.steps) ? res.steps : [],
    }
  } catch (e) {
    message.error('加载任务详情失败，请稍后重试')
    detail.value = { job: record, steps: [] }
  } finally {
    detailLoading.value = false
  }
}

// ── 手动触发 ──
const triggerVisible = ref(false)
const triggerBusy = ref(false)
const triggerForm = reactive<{
  configId: number | string | undefined
  syncType: string
  billTypes: string[]
  force: boolean
}>({
  configId: undefined,
  syncType: 'incremental',
  billTypes: [],
  force: false,
})

function openTrigger() {
  if (props.configs.length === 0) {
    message.warning('还没有同步配置，请先在「同步配置」里新增一条')
    emit('navigate', 'config')
    return
  }
  // 默认选一条**可用**的配置（已启用且有可用凭据）；没有就退回第一条，
  // 由 submitTrigger 再拦一道 —— 不能让用户点了确认才发现配置是停用的。
  const usable = props.configs.find(
    c => (c.status === 1 || c.status === '1') && c.credentialValid !== false,
  )
  triggerForm.configId = (usable || props.configs[0])?.id
  triggerForm.syncType = 'incremental'
  triggerForm.billTypes = []
  triggerForm.force = false
  triggerVisible.value = true
}

async function submitTrigger() {
  if (!triggerForm.configId) {
    message.warning('请选择同步配置')
    return
  }
  // 与「同步配置」页的「立即同步」同一口径：停用的配置、凭据不可用的配置
  // 都不该在这里被触发 —— 否则用户会以为“这里能跑说明配置没问题”。
  const cfg = props.configs.find(c => String(c.id) === String(triggerForm.configId))
  if (cfg) {
    if (cfg.status !== 1 && cfg.status !== '1') {
      message.warning('该同步配置已停用，请先在「同步配置」中启用')
      return
    }
    if (cfg.credentialValid === false) {
      message.error(cfg.credentialError || '该配置的同步账号/口令不可用，请先重新填写')
      return
    }
  }
  triggerBusy.value = true
  try {
    const res = await syncIpaasApi.triggerJob({
      configId: triggerForm.configId,
      syncType: triggerForm.syncType,
      billTypes: triggerForm.billTypes.length > 0 ? triggerForm.billTypes : undefined,
      force: triggerForm.force || undefined,
    })
    if (res?.success === false) {
      message.error(res?.message || '触发失败')
      return
    }
    message.success(res?.message || `任务已受理${res?.jobId ? `（作业号 ${res.jobId}）` : ''}，稍后刷新查看结果`)
    triggerVisible.value = false
    page.pageNum = 1
    await loadJobs()
  } catch (error: unknown) {
    message.error(errorMessage(error, '触发失败'))
  } finally {
    triggerBusy.value = false
  }
}

/** 取异常里的可读文案（request 层已把后端 message 放进 Error.message） */
function errorMessage(error: unknown, fallback: string): string {
  if (error instanceof Error && error.message) return error.message
  return fallback
}

/**
 * 运行中任务自动刷新：有作业在跑时每 5 秒回读一次列表，让进度不是死的。
 * 没有运行中任务就不轮询，避免空转。
 */
let pollTimer: ReturnType<typeof setInterval> | null = null

function stopPoll() {
  if (pollTimer !== null) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function ensurePoll() {
  const hasRunning = rows.value.some(r => r.status === 'running' || r.status === 'pending')
  if (hasRunning && pollTimer === null) {
    pollTimer = setInterval(() => {
      if (rows.value.some(r => r.status === 'running' || r.status === 'pending')) {
        void loadJobs()
      } else {
        stopPoll()
      }
    }, 5000)
  } else if (!hasRunning) {
    stopPoll()
  }
}

onMounted(async () => {
  await loadJobs()
  ensurePoll()
})

onUnmounted(stopPoll)

defineExpose({ reload })
</script>

<style scoped>
.ipaas-jobs { display: flex; flex-direction: column; gap: 12px; }

.panel-toolbar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.panel-heading h3 { margin: 0 0 4px; font-size: 16px; font-weight: 600; }
.panel-desc { font-size: 12px; color: var(--text-3); }

.filter-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 8px 12px;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}

.progress-cell { display: flex; align-items: center; gap: 8px; }
.progress-cell :deep(.ant-progress) { margin: 0; }
.progress-text { font-size: 12px; color: var(--text-3); white-space: nowrap; }

.text-danger { color: var(--danger-500, #d93a3f); font-size: 12px; }
.text-muted { color: var(--text-3); }
.ellipsis {
  display: inline-block;
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}

.form-tip { margin-top: 4px; font-size: 12px; color: var(--text-3); }

.detail-block { margin-top: 16px; }
.detail-block-title {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1);
}

.code-block {
  max-height: 240px;
  margin: 0;
  padding: 8px 12px;
  overflow: auto;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
  color: var(--text-2);
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
}
</style>
