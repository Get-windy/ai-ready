<template>
  <div class="ipaas-schedules">
    <div class="panel-toolbar">
      <div class="panel-heading">
        <h3>调度</h3>
        <span class="panel-desc">
          按同步配置列出的定时任务：Cron、自动同步开关、上次 / 下次运行时间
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

    <a-alert
      type="info"
      show-icon
      class="hint"
    >
      <template #message>
        调度由「同步配置」里的自动同步开关与 Cron 决定，这里只做只读展示。
        <a
          href="javascript:void(0)"
          @click="emit('navigate', 'config')"
        >去同步配置修改</a>
      </template>
    </a-alert>

    <ArVxeTable
      v-if="rows.length > 0 || loading"
      :columns="columns"
      :data-source="rows"
      :pagination="false"
      :loading="loading"
      size="small"
      row-key="configId"
      :scroll="{ x: 1080, y: 480 }"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'configName'">
          {{ record.configName || `#${record.configId}` }}
        </template>
        <template v-else-if="column.key === 'sourceType'">
          {{ record.sourceType || '-' }}
        </template>
        <template v-else-if="column.key === 'syncCron'">
          <span
            v-if="record.syncCron"
            class="mono"
          >{{ record.syncCron }}</span>
          <span
            v-else
            class="text-muted"
          >未设置</span>
        </template>
        <template v-else-if="column.key === 'autoSyncEnabled'">
          <a-tag :color="isAutoOn(record) ? 'green' : 'default'">
            {{ isAutoOn(record) ? '已开启' : '已关闭' }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'status'">
          <a-tag :color="record.status === 1 || record.status === '1' ? 'green' : 'default'">
            {{ record.status === 1 || record.status === '1' ? '启用' : '停用' }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'lastRunAt'">
          {{ formatTime(record.lastRunAt) }}
        </template>
        <template v-else-if="column.key === 'nextRunAt'">
          <!-- 配置停用时调度器根本不会注册作业，此时显示“下次运行”是误导 -->
          <span
            v-if="!isConfigEnabled(record)"
            class="text-muted"
          >配置已停用，不会触发</span>
          <span v-else-if="!isAutoOn(record)">-</span>
          <span v-else-if="!record.nextRunAt">待调度</span>
          <span v-else>{{ formatTime(record.nextRunAt) }}</span>
        </template>
      </template>
    </ArVxeTable>

    <a-empty
      v-if="!loading && rows.length === 0"
      :image="simpleImage"
      description="还没有同步配置，先在「同步配置」里新增并开启自动同步"
    />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Empty, message } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { formatTime, syncIpaasApi } from '@/api/syncIpaas'
import type { IpaasSchedule } from '@/api/syncIpaas'

const emit = defineEmits<{
  /** 跳到「同步配置」Tab（调度参数只能在那里改） */
  navigate: [key: string]
}>()

const simpleImage = Empty.PRESENTED_IMAGE_SIMPLE
const loading = ref(false)
const rows = ref<IpaasSchedule[]>([])

const columns = [
  { title: '同步配置', key: 'configName', width: 200, ellipsis: true },
  { title: '来源平台', key: 'sourceType', width: 140 },
  { title: 'Cron', key: 'syncCron', width: 160 },
  { title: '自动同步', key: 'autoSyncEnabled', width: 110, align: 'center' as const },
  { title: '配置状态', key: 'status', width: 110, align: 'center' as const },
  { title: '上次运行', key: 'lastRunAt', width: 180 },
  { title: '下次运行', key: 'nextRunAt', width: 180 },
]

function isConfigEnabled(record: IpaasSchedule): boolean {
  return record?.status === 1 || record?.status === '1'
}

/** autoSyncEnabled 后端可能是 1/0，也可能是 true/false 或 '1'/'true' */
function isAutoOn(record: IpaasSchedule): boolean {
  const v: unknown = record?.autoSyncEnabled
  if (typeof v === 'boolean') return v
  if (v === undefined || v === null) return false
  const s = String(v).toLowerCase()
  return s === '1' || s === 'true'
}

async function loadSchedules() {
  loading.value = true
  try {
    const res = await syncIpaasApi.schedules()
    rows.value = Array.isArray(res) ? res : []
  } catch (e) {
    rows.value = []
    message.error('加载调度列表失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

function reload() {
  void loadSchedules()
}

onMounted(loadSchedules)

defineExpose({ reload })
</script>

<style scoped>
.ipaas-schedules { display: flex; flex-direction: column; gap: 12px; }

.panel-toolbar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.panel-heading h3 { margin: 0 0 4px; font-size: 16px; font-weight: 600; }
.panel-desc { font-size: 12px; color: var(--text-3); }

.hint { margin-bottom: 4px; }

.mono { font-family: Consolas, Menlo, monospace; font-size: 12px; }
.text-muted { color: var(--text-3); }
</style>
