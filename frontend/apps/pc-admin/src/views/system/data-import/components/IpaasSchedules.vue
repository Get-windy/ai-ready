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
          <!--
            cronError 非空 = 调度器**根本没注册这个作业**：写错一个字段就永远不跑，
            而且不会有任何报错冒出来。必须用错误色明说，不能只留一个「未设置」。
          -->
          <div
            v-if="record.cronError"
            class="cron-error"
          >
            cron 非法，不会注册：{{ record.cronError }}
          </div>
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
          {{ formatScheduleTime(record.lastRunAt) }}
        </template>
        <template v-else-if="column.key === 'nextRunAt'">
          <!--
            下次运行时间的三种「没有」必须分开说，否则会被当成「马上要跑」：
              · 配置停用 → 调度器压根不注册；
              · 自动同步关 → 没有任何触发器；
              · cron 非法 → 注册失败（原因在上面的 Cron 列）。
          -->
          <span
            v-if="!isConfigEnabled(record)"
            class="text-muted"
          >配置已停用，不会触发</span>
          <span
            v-else-if="record.cronError"
            class="text-muted"
          >cron 非法，不会注册</span>
          <span
            v-else-if="!isAutoOn(record)"
            class="text-muted"
          >-</span>
          <span
            v-else-if="!record.nextRunAt"
            class="text-muted"
          >待调度</span>
          <span v-else>{{ formatScheduleTime(record.nextRunAt) }}</span>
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
import { formatServerTimeLocal, syncIpaasApi } from '@/api/syncIpaas'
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

/**
 * 调度时间统一按**本地时区**展示。
 *
 * <p>后端 LocalDateTime 不带时区后缀，而调度时间是「几点触发」的语义 ——
 * 原样打印会让用户按本地时间去等一个差 8 小时的时刻，所以统一按 UTC 解析后转本地。</p>
 */
function formatScheduleTime(value?: string | number | null): string {
  return formatServerTimeLocal(value)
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

/*
  cron 非法的提示：这是一个「看起来正常、实际永远不跑」的静默故障，
  必须用错误色区分于普通弱化文案，否则会被当成备注忽略。
*/
.cron-error {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--danger-500);
}
</style>
