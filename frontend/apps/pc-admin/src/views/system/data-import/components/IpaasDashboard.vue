<template>
  <div class="ipaas-dashboard">
    <!-- 顶部：健康度 + 刷新 -->
    <div class="panel-toolbar">
      <div class="panel-heading">
        <h3>同步总览</h3>
        <span class="panel-desc">iPaaS 控制台的实时概览：今天的同步量、成功率与待处理错误</span>
      </div>
      <a-space :size="8">
        <a-tag
          v-if="health"
          :color="healthColor"
        >
          {{ healthText }}
        </a-tag>
        <a-tag
          v-if="health?.running && health.rps"
          color="blue"
        >
          当前速率 {{ health.rps }} 请求/秒
        </a-tag>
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

    <!-- 总览接口失败时整块降级：不能渲染一排 0 让人误以为“今天什么都没跑” -->
    <a-alert
      v-if="dashFailed && !loading"
      type="error"
      show-icon
      message="同步总览加载失败，指标与趋势暂不可用"
    >
      <template #action>
        <a-button
          size="small"
          @click="reload"
        >
          重试
        </a-button>
      </template>
    </a-alert>

    <!-- 指标卡 -->
    <a-spin
      v-else
      :spinning="loading"
    >
      <a-row
        :gutter="[12, 12]"
        class="metric-row"
      >
        <a-col
          v-for="card in metricCards"
          :key="card.key"
          :xs="24"
          :sm="12"
          :md="8"
          :lg="4"
          :xl="4"
          :xxl="4"
        >
          <div
            class="metric-card"
            :class="[`metric-card--${card.tone}`]"
          >
            <div class="metric-label">
              {{ card.label }}
            </div>
            <div class="metric-value">
              {{ card.value }}
              <span
                v-if="card.unit"
                class="metric-unit"
              >{{ card.unit }}</span>
            </div>
            <div
              v-if="card.hint"
              class="metric-hint"
            >
              {{ card.hint }}
            </div>
          </div>
        </a-col>
      </a-row>

      <!-- 趋势：不引入图表库，用一屏内的表格 + 进度条表达「每天跑了多少、成功多少」 -->
      <div class="panel-block">
        <div class="block-header">
          <span class="block-title">近 {{ TREND_DAYS }} 天趋势</span>
          <span class="block-hint">条形长度按当天任务数归一，颜色区分成功/失败/错误</span>
        </div>
        <a-table
          v-if="metrics.length > 0"
          :columns="trendColumns"
          :data-source="trendData"
          :pagination="false"
          size="small"
          row-key="date"
          :scroll="{ x: 760, y: 280 }"
        >
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'date'">
              {{ record.date }}
            </template>
            <template v-else-if="column.key === 'bars'">
              <div class="trend-bars">
                <a-tooltip :title="`任务 ${record.jobs ?? 0} · 成功 ${record.success ?? 0} · 失败 ${record.failed ?? 0}`">
                  <a-progress
                    :percent="trendPercent(record.jobs)"
                    :show-info="false"
                    size="small"
                    stroke-color="var(--brand-500)"
                  />
                </a-tooltip>
                <a-tooltip :title="`失败 ${record.failed ?? 0}`">
                  <a-progress
                    :percent="trendPercent(record.failed)"
                    :show-info="false"
                    size="small"
                    :stroke-color="(record.failed || 0) > 0 ? 'var(--danger-500)' : 'var(--border-strong)'"
                  />
                </a-tooltip>
                <a-tooltip :title="`错误 ${record.errors ?? 0}`">
                  <a-progress
                    :percent="trendPercent(record.errors)"
                    :show-info="false"
                    size="small"
                    :stroke-color="(record.errors || 0) > 0 ? 'var(--warning-500)' : 'var(--border-strong)'"
                  />
                </a-tooltip>
              </div>
            </template>
          </template>
        </a-table>
        <a-empty
          v-else
          :image="simpleImage"
          description="暂无指标数据"
        />
      </div>

      <a-row
        :gutter="[12, 12]"
        class="panel-block"
      >
        <!-- 最近运行 -->
        <a-col
          :xs="24"
          :xl="14"
        >
          <div class="panel-block panel-block--fill">
            <div class="block-header">
              <span class="block-title">最近运行</span>
              <a-button
                type="link"
                size="small"
                @click="emit('navigate', 'jobs')"
              >
                查看全部任务
              </a-button>
            </div>
            <a-table
              v-if="recentJobs.length > 0"
              :columns="jobColumns"
              :data-source="recentJobsData"
              :pagination="false"
              size="small"
              row-key="id"
              :scroll="{ x: 720, y: 320 }"
            >
              <template #bodyCell="{ column, record }">
                <template v-if="column.key === 'status'">
                  <a-tag :color="jobStatusColor(record.status)">
                    {{ jobStatusLabel(record.status) }}
                  </a-tag>
                </template>
                <template v-else-if="column.key === 'triggerType'">
                  {{ triggerLabel(record.triggerType) }}
                </template>
                <template v-else-if="column.key === 'startedAt'">
                  {{ formatServerTimeLocal(record.startedAt) }}
                </template>
                <template v-else-if="column.key === 'durationMs'">
                  {{ formatDuration(record.durationMs) }}
                </template>
                <template v-else-if="column.key === 'records'">
                  <span>{{ formatNumber(record.recordsSynced) }}</span>
                  <span
                    v-if="(record.recordsFailed || 0) > 0"
                    class="text-danger"
                  >
                    / 失败 {{ formatNumber(record.recordsFailed) }}
                  </span>
                </template>
                <template v-else-if="column.key === 'errorMessage'">
                  <a-tooltip
                    v-if="record.errorMessage"
                    :title="record.errorMessage"
                  >
                    <span class="text-danger ellipsis">{{ record.errorMessage }}</span>
                  </a-tooltip>
                  <span
                    v-else
                    class="text-muted"
                  >-</span>
                </template>
              </template>
            </a-table>
            <a-empty
              v-else
              :image="simpleImage"
              description="还没有任务记录"
            />
          </div>
        </a-col>

        <!-- 最近错误 -->
        <a-col
          :xs="24"
          :xl="10"
        >
          <div class="panel-block panel-block--fill">
            <div class="block-header">
              <span class="block-title">最近错误</span>
              <a-button
                type="link"
                size="small"
                @click="emit('navigate', 'errors')"
              >
                进入错误队列
              </a-button>
            </div>
            <a-list
              v-if="recentErrors.length > 0"
              :data-source="recentErrors"
              size="small"
              class="error-list"
            >
              <template #renderItem="{ item }">
                <a-list-item>
                  <div class="error-item">
                    <div class="error-item-head">
                      <a-tag :color="errorStatusColor(item.status)">
                        {{ errorStatusLabel(item.status) }}
                      </a-tag>
                      <span class="error-item-type">{{ item.errorType || '未知错误类型' }}</span>
                      <span class="text-muted">{{ formatServerTimeLocal(item.createdAt) }}</span>
                    </div>
                    <div class="error-item-msg">
                      {{ item.errorMessage || '（无错误摘要）' }}
                    </div>
                    <div class="error-item-meta">
                      <span>单据 {{ item.billId || '-' }}</span>
                      <span v-if="item.billType"> · 类型 {{ item.billType }}</span>
                      <span v-if="item.attempts"> · 已重试 {{ item.attempts }} 次</span>
                    </div>
                  </div>
                </a-list-item>
              </template>
            </a-list>
            <a-empty
              v-else
              :image="simpleImage"
              description="没有待处理的错误"
            />
          </div>
        </a-col>
      </a-row>
    </a-spin>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Empty } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import {
  syncIpaasApi,
  errorStatusColor,
  errorStatusLabel,
  formatDuration,
  formatNumber,
  formatServerTimeLocal,
  jobStatusColor,
  jobStatusLabel,
  toPercent,
  type IpaasDashboard,
  type IpaasHealth,
  type IpaasMetricPoint,
} from '@/api/syncIpaas'

const emit = defineEmits<{
  /** 跳到数据导入页的某个 Tab（本组件在 Tab 内，跳转需由父级切换） */
  navigate: [key: string]
}>()

/** 趋势取近 7 天：与后端 `/metrics?days=7` 的默认值一致 */
const TREND_DAYS = 7

const loading = ref(false)
const dashboard = ref<IpaasDashboard | null>(null)
const metrics = ref<IpaasMetricPoint[]>([])
const health = ref<IpaasHealth | null>(null)

const simpleImage = Empty.PRESENTED_IMAGE_SIMPLE

const recentJobs = computed(() => dashboard.value?.recentJobs || [])
const recentErrors = computed(() => dashboard.value?.recentErrors || [])

/** 趋势表按日期倒序：最新一天在最上面（后端返回顺序不做假设） */
const trendData = computed(() =>
  [...metrics.value].sort((a, b) => String(b.date || '').localeCompare(String(a.date || ''))))

/** 最近运行按开始时间倒序，时间相同再按 id 倒序 */
const recentJobsData = computed(() =>
  [...recentJobs.value].sort((a, b) => {
    const ta = String(a.startedAt || '')
    const tb = String(b.startedAt || '')
    return tb.localeCompare(ta) || (Number(b.id || 0) - Number(a.id || 0))
  }))

const healthText = computed(() => {
  const h = health.value
  if (!h) return '未知'
  if (h.paused) return '同步已暂停'
  return h.running ? '引擎运行中' : '引擎未运行'
})

const healthColor = computed(() => {
  const h = health.value
  if (!h) return 'default'
  if (h.paused) return 'orange'
  return h.running ? 'green' : 'default'
})

/** 指标卡：一次性描述「有多少配置 / 正在跑什么 / 今天跑了多少 / 有多少错误要处理」 */
const metricCards = computed(() => {
  const d = dashboard.value
  const rate = toPercent(d?.successRate)
  return [
    {
      key: 'configCount',
      label: '同步配置数',
      value: formatNumber(d?.configCount),
      hint: '已接入的外部平台配置',
      tone: 'default',
      unit: '',
    },
    {
      key: 'runningJobs',
      label: '运行中任务',
      value: formatNumber(d?.runningJobs),
      hint: (d?.runningJobs || 0) > 0 ? '正在搬运数据' : '当前空闲',
      tone: (d?.runningJobs || 0) > 0 ? 'running' : 'default',
      unit: '',
    },
    {
      key: 'todayJobs',
      label: '今日运行',
      value: formatNumber(d?.todayJobs),
      hint: `成功 ${formatNumber(d?.todaySuccess)} · 失败 ${formatNumber(d?.todayFailed)}`,
      tone: (d?.todayFailed || 0) > 0 ? 'warn' : 'default',
      unit: '',
    },
    {
      key: 'successRate',
      label: '今日成功率',
      value: rate.toFixed(1),
      hint: rate >= 95 ? '链路健康' : rate > 0 ? '存在失败任务，请查看任务运行' : '今天还没有成功任务',
      tone: rate >= 95 ? 'ok' : rate > 0 ? 'warn' : 'default',
      unit: '%',
    },
    {
      key: 'todayRecords',
      label: '今日同步行数',
      value: formatNumber(d?.todayRecords),
      hint: '写入本系统的数据行数',
      tone: 'default',
      unit: '',
    },
    {
      key: 'errorOpen',
      label: '待处理错误 / 死信',
      value: `${formatNumber(d?.errorOpen)} / ${formatNumber(d?.errorDead)}`,
      hint: (d?.errorDead || 0) > 0 ? '存在死信，需人工介入' : '没有放弃重试的错误',
      tone: (d?.errorDead || 0) > 0 ? 'danger' : (d?.errorOpen || 0) > 0 ? 'warn' : 'default',
      unit: '',
    },
  ]
})

/** 趋势条的百分比：以当前区间内最大任务数为 100，避免小量级时条全空 */
const trendMax = computed(() => {
  const values = metrics.value.flatMap(m => [Number(m.jobs) || 0, Number(m.failed) || 0, Number(m.errors) || 0])
  return Math.max(1, ...values)
})

function trendPercent(value?: number | string | null): number {
  const n = Number(value) || 0
  if (n <= 0) return 0
  return Math.max(2, Math.round((n / trendMax.value) * 100))
}

const trendColumns = [
  { title: '日期', key: 'date', width: 120 },
  { title: '任务 / 失败 / 错误', key: 'bars' },
  { title: '任务数', dataIndex: 'jobs', key: 'jobs', width: 90, align: 'right' as const },
  { title: '成功', dataIndex: 'success', key: 'success', width: 90, align: 'right' as const },
  { title: '失败', dataIndex: 'failed', key: 'failed', width: 90, align: 'right' as const },
  { title: '同步行数', dataIndex: 'records', key: 'records', width: 110, align: 'right' as const },
  { title: '错误数', dataIndex: 'errors', key: 'errors', width: 90, align: 'right' as const },
]

const jobColumns = [
  { title: '状态', key: 'status', width: 100 },
  { title: '触发方式', key: 'triggerType', width: 90 },
  { title: '开始时间', key: 'startedAt', width: 170 },
  { title: '耗时', key: 'durationMs', width: 90, align: 'center' as const },
  { title: '行数', key: 'records', width: 140 },
  { title: '错误摘要', key: 'errorMessage', ellipsis: true },
]

/** 触发方式中文名：cron = 定时，manual = 手动，retry = 重试 */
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

/**
 * 加载总览数据。
 *
 * 三个接口互不依赖，用 allSettled 并发 —— 任意一个失败都不该让整页空白：
 * metrics / health 是辅助信息，失败时静默降级；dashboard 失败要明确提示（它是主体数据）。
 */
const dashFailed = ref(false)

async function loadAll() {
  loading.value = true
  const [dashRes, metricRes, healthRes] = await Promise.allSettled([
    syncIpaasApi.dashboard(),
    syncIpaasApi.metrics(TREND_DAYS),
    syncIpaasApi.health(),
  ])

  if (dashRes.status === 'fulfilled') {
    dashboard.value = dashRes.value || null
    dashFailed.value = false
  } else {
    dashboard.value = null
    dashFailed.value = true
    // request 层已经弹过一次错误，这里不再重复 message.error
  }

  metrics.value = metricRes.status === 'fulfilled' && Array.isArray(metricRes.value)
    ? metricRes.value
    : []

  health.value = healthRes.status === 'fulfilled' ? (healthRes.value || null) : null

  loading.value = false
}

function reload() {
  void loadAll()
}

onMounted(loadAll)

defineExpose({ reload })
</script>

<style scoped>
.ipaas-dashboard { display: flex; flex-direction: column; gap: 12px; }

.panel-toolbar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.panel-heading h3 { margin: 0 0 4px; font-size: 16px; font-weight: 600; }
.panel-desc { font-size: 12px; color: var(--text-3); }

.metric-row { margin-bottom: 4px; }

.metric-card {
  height: 100%;
  padding: 12px 14px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  border-left: 3px solid var(--border-strong, var(--border-subtle));
}
.metric-card--running { border-left-color: var(--brand-500); }
.metric-card--ok { border-left-color: var(--success-600, #52c41a); }
.metric-card--warn { border-left-color: var(--warning-500); }
.metric-card--danger { border-left-color: var(--danger-500, #d93a3f); }

.metric-label { font-size: 12px; color: var(--text-3); }
.metric-value {
  margin-top: 4px;
  font-size: 20px;
  font-weight: 600;
  line-height: 1.2;
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
}
.metric-unit { margin-left: 2px; font-size: 13px; font-weight: 500; color: var(--text-2); }
.metric-hint {
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-3);
  min-height: 18px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.panel-block {
  padding: 12px 16px 4px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}
.panel-block--fill { height: 100%; }

.block-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}
.block-title { font-size: 14px; font-weight: 600; color: var(--text-1); }
.block-hint { font-size: 12px; color: var(--text-3); }

.trend-bars { display: flex; flex-direction: column; gap: 2px; }
.trend-bars :deep(.ant-progress-line) { margin: 0; }
.trend-bars :deep(.ant-progress-inner) { border-radius: 2px; }
.trend-bars :deep(.ant-progress-bg) { height: 6px !important; border-radius: 2px; }

.error-list { max-height: 320px; overflow-y: auto; }
.error-list :deep(.ant-list-item) { padding: 8px 0; align-items: flex-start; }
.error-item { display: flex; flex-direction: column; gap: 4px; width: 100%; }
.error-item-head { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; font-size: 12px; }
.error-item-type { font-weight: 500; color: var(--text-1); }
.error-item-msg {
  font-size: 12px;
  color: var(--text-2);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.error-item-meta { font-size: 12px; color: var(--text-3); }

.text-danger { color: var(--danger-500, #d93a3f); }
.text-muted { color: var(--text-3); }
.ellipsis {
  display: inline-block;
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}
</style>
