<template>
  <div class="ipaas-errors">
    <div class="panel-toolbar">
      <div class="panel-heading">
        <h3>错误队列</h3>
        <span class="panel-desc">
          同步失败的明细会进这里：可重试整条单据，也可标记忽略不再自动重试；死信表示已达到重试上限
        </span>
      </div>
      <a-space :size="8">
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
      <a-input
        v-model:value="filters.billType"
        size="small"
        allow-clear
        style="width: 160px"
        placeholder="单据类型编码"
        @press-enter="onFilterChange"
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
      :scroll="{ x: 1400 }"
      @change="onTableChange"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'status'">
          <a-tag :color="errorStatusColor(record.status)">
            {{ errorStatusLabel(record.status) }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'configName'">
          {{ configLabel(record.configId) }}
        </template>
        <template v-else-if="column.key === 'billType'">
          {{ record.billType || '-' }}
        </template>
        <template v-else-if="column.key === 'billId'">
          <span :title="record.billId">{{ record.billId || '-' }}</span>
          <span
            v-if="record.pageNo"
            class="text-muted"
          >（第 {{ record.pageNo }} 页）</span>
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
        <template v-else-if="column.key === 'attempts'">
          {{ formatNumber(record.attempts) }}
        </template>
        <template v-else-if="column.key === 'createdAt'">
          {{ formatServerTimeLocal(record.createdAt) }}
        </template>
        <template v-else-if="column.key === 'lastAttemptAt'">
          {{ formatServerTimeLocal(record.lastAttemptAt) }}
        </template>
        <template v-else-if="column.key === 'nextRetryAt'">
          <span v-if="record.status === 'resolved' || record.status === 'ignored'">-</span>
          <span v-else-if="!record.nextRetryAt">可立即重试</span>
          <span v-else>{{ formatServerTimeLocal(record.nextRetryAt) }}</span>
        </template>
        <template v-else-if="column.key === 'action'">
          <a-space :size="4">
            <a-button
              type="link"
              size="small"
              @click="openDetail(record)"
            >
              详情
            </a-button>
            <a-popconfirm
              title="重试会把这条错误重新投递给引擎处理，确定继续？"
              ok-text="重试"
              cancel-text="取消"
              @confirm="retry(record)"
            >
              <a-button
                type="link"
                size="small"
                :disabled="!canRetry(record)"
                :loading="busyId === record.id"
              >
                重试
              </a-button>
            </a-popconfirm>
            <a-popconfirm
              title="忽略后不再自动重试；如需恢复需人工处理这条单据，确定忽略？"
              ok-text="忽略"
              cancel-text="取消"
              @confirm="ignore(record)"
            >
              <a-button
                type="link"
                size="small"
                danger
                :disabled="!canIgnore(record)"
                :loading="ignoreBusyId === record.id"
              >
                忽略
              </a-button>
            </a-popconfirm>
          </a-space>
        </template>
      </template>
    </ArVxeTable>

    <!-- 错误详情抽屉 -->
    <a-drawer
      :open="detailVisible"
      title="错误详情"
      width="720px"
      @close="detailVisible = false"
    >
      <template v-if="detailRow">
        <a-descriptions
          :column="2"
          size="small"
          bordered
        >
          <a-descriptions-item label="状态">
            <a-tag :color="errorStatusColor(detailRow.status)">
              {{ errorStatusLabel(detailRow.status) }}
            </a-tag>
          </a-descriptions-item>
          <a-descriptions-item label="错误类型">
            {{ detailRow.errorType || '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="同步配置">
            {{ configLabel(detailRow.configId) }}
          </a-descriptions-item>
          <a-descriptions-item label="作业号">
            {{ detailRow.jobId || '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="单据类型">
            {{ detailRow.billType || '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="单据号">
            {{ detailRow.billId || '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="页码">
            {{ detailRow.pageNo ?? '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="已重试次数">
            {{ formatNumber(detailRow.attempts) }}
          </a-descriptions-item>
          <a-descriptions-item label="首次失败">
            {{ formatServerTimeLocal(detailRow.createdAt) }}
          </a-descriptions-item>
          <a-descriptions-item label="最后尝试">
            {{ formatServerTimeLocal(detailRow.lastAttemptAt) }}
          </a-descriptions-item>
          <a-descriptions-item label="下次重试">
            {{ formatServerTimeLocal(detailRow.nextRetryAt) }}
          </a-descriptions-item>
          <a-descriptions-item label="已恢复时间">
            {{ formatServerTimeLocal(detailRow.resolvedAt) }}
          </a-descriptions-item>
        </a-descriptions>

        <div class="detail-block">
          <div class="detail-block-title">
            错误摘要
          </div>
          <pre class="code-block">{{ detailRow.errorMessage || '（无错误摘要）' }}</pre>
        </div>

        <div class="detail-block">
          <div class="detail-block-title">
            错误明细
          </div>
          <pre class="code-block">{{ detailRow.errorDetail || '（后端未提供明细）' }}</pre>
        </div>

        <div class="detail-block">
          <div class="detail-block-title">
            原始报文（payload）
          </div>
          <pre class="code-block code-block--tall">{{ payloadText || '（无原始报文）' }}</pre>
        </div>

        <div class="drawer-actions">
          <a-space>
            <a-button
              :disabled="!canRetry(detailRow)"
              :loading="busyId === detailRow.id"
              @click="retry(detailRow)"
            >
              重试
            </a-button>
            <a-popconfirm
              title="忽略后不再自动重试，确定忽略？"
              ok-text="忽略"
              cancel-text="取消"
              @confirm="ignore(detailRow)"
            >
              <a-button
                danger
                :disabled="!canIgnore(detailRow)"
                :loading="ignoreBusyId === detailRow.id"
              >
                忽略
              </a-button>
            </a-popconfirm>
          </a-space>
        </div>
      </template>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import {
  errorStatusColor,
  errorStatusLabel,
  formatNumber,
  formatServerTimeLocal,
  prettyJson,
  syncIpaasApi,
} from '@/api/syncIpaas'
import type { IpaasErrorItem } from '@/api/syncIpaas'

/** 同步配置下拉项（父页面注入） */
interface ConfigOption {
  id: number | string
  label: string
}

const props = withDefaults(defineProps<{
  configs?: ConfigOption[]
}>(), {
  configs: () => [],
})

const filters = reactive<{
  status: string
  configId: number | string | undefined
  billType: string
}>({
  status: '',
  configId: undefined,
  billType: '',
})

const statusOptions = [
  { label: '全部状态', value: '' },
  { label: '待处理', value: 'pending' },
  { label: '重试中', value: 'retrying' },
  { label: '死信', value: 'dead' },
  { label: '已恢复', value: 'resolved' },
  { label: '已忽略', value: 'ignored' },
]

const configOptions = computed(() => [
  { label: '全部同步配置', value: '' },
  ...props.configs.map(c => ({ label: c.label, value: c.id })),
])

function configLabel(configId?: number | string | null): string {
  if (configId === undefined || configId === null || configId === '') return '-'
  const hit = props.configs.find(c => String(c.id) === String(configId))
  return hit ? hit.label : `#${configId}`
}

// ── 列表 ──
const rows = ref<IpaasErrorItem[]>([])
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
  { title: '单据类型', key: 'billType', width: 120 },
  { title: '单据号', key: 'billId', width: 180, ellipsis: true },
  { title: '错误摘要', key: 'errorMessage', ellipsis: true },
  { title: '重试次数', key: 'attempts', width: 90, align: 'center' as const },
  { title: '首次失败', key: 'createdAt', width: 170 },
  { title: '最后尝试', key: 'lastAttemptAt', width: 170 },
  { title: '下次重试', key: 'nextRetryAt', width: 170 },
  { title: '操作', key: 'action', width: 170, align: 'center' as const, fixed: 'right' as const },
]

/** 只有「还能再试」的状态才允许重试：已恢复/已忽略的不再重复投递 */
function canRetry(record: IpaasErrorItem): boolean {
  const status = String(record?.status || '')
  return status !== 'resolved' && status !== 'ignored' && status !== 'retrying'
}

function canIgnore(record: IpaasErrorItem): boolean {
  const status = String(record?.status || '')
  // 重试进行中不允许忽略：否则前后端状态会打架
  return status !== 'resolved' && status !== 'ignored' && status !== 'retrying'
}

async function loadErrors() {
  loading.value = true
  try {
    const res = await syncIpaasApi.errors({
      status: filters.status || undefined,
      configId: filters.configId,
      billType: filters.billType.trim() || undefined,
      pageNum: page.pageNum,
      pageSize: page.pageSize,
    })
    rows.value = Array.isArray(res?.records) ? res.records : []
    page.total = Number(res?.total) || 0
    if (res?.current) page.pageNum = Number(res.current)
    if (res?.size) page.pageSize = Number(res.size)
  } catch (e) {
    rows.value = []
    page.total = 0
    message.error('加载错误队列失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

function onFilterChange() {
  page.pageNum = 1
  void loadErrors()
}

function resetFilters() {
  filters.status = ''
  filters.configId = undefined
  filters.billType = ''
  onFilterChange()
}

// 同步配置被删除后，旧的 configId 会让列表恒为空且下拉里找不到它。
// 配置清单变化时校验一次，失效就重置并重载。
watch(() => props.configs, (list) => {
  if (filters.configId === undefined || filters.configId === '') return
  const exists = (list || []).some(c => String(c.id) === String(filters.configId))
  if (!exists) {
    filters.configId = undefined
    onFilterChange()
  }
})

function onTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || page.pageSize
  if (current === page.pageNum && size === page.pageSize) return
  page.pageNum = current
  page.pageSize = size
  void loadErrors()
}

function reload() {
  void loadErrors()
}

// ── 详情 ──
const detailVisible = ref(false)
const detailRow = ref<IpaasErrorItem | null>(null)
const payloadText = computed(() => prettyJson(detailRow.value?.payload))

function openDetail(record: IpaasErrorItem) {
  detailRow.value = record
  detailVisible.value = true
}

// ── 操作 ──
const busyId = ref<number | string | null>(null)
const ignoreBusyId = ref<number | string | null>(null)

async function retry(record: IpaasErrorItem) {
  busyId.value = record.id
  try {
    await syncIpaasApi.retryError(record.id)
    message.success('已请求重试，稍后刷新查看结果')
    detailVisible.value = false
    await loadErrors()
  } catch (error: unknown) {
    message.error(errorMessage(error, '重试失败'))
  } finally {
    busyId.value = null
  }
}

async function ignore(record: IpaasErrorItem) {
  ignoreBusyId.value = record.id
  try {
    await syncIpaasApi.ignoreError(record.id)
    message.success('已忽略该错误')
    detailVisible.value = false
    await loadErrors()
  } catch (error: unknown) {
    message.error(errorMessage(error, '忽略失败'))
  } finally {
    ignoreBusyId.value = null
  }
}

/** 取异常里的可读文案（request 层已把后端 message 放进 Error.message） */
function errorMessage(error: unknown, fallback: string): string {
  if (error instanceof Error && error.message) return error.message
  return fallback
}

onMounted(loadErrors)

defineExpose({ reload })
</script>

<style scoped>
.ipaas-errors { display: flex; flex-direction: column; gap: 12px; }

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

.text-danger { color: var(--danger-500, #d93a3f); font-size: 12px; }
.text-muted { color: var(--text-3); font-size: 12px; }
.ellipsis {
  display: inline-block;
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}

.detail-block { margin-top: 16px; }
.detail-block-title {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1);
}

.code-block {
  max-height: 200px;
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
.code-block--tall { max-height: 320px; }

.drawer-actions {
  margin-top: 20px;
  padding-top: 12px;
  border-top: 1px solid var(--border-subtle);
}
</style>
