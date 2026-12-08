<template>
  <div class="ipaas-connectors">
    <div class="panel-toolbar">
      <div class="panel-heading">
        <h3>连接器</h3>
        <span class="panel-desc">
          平台内置的连接器（来源 / 目标），租户无需自己开发适配代码；版本与能力由后端注册表下发
        </span>
      </div>
      <a-space :size="8">
        <a-input
          v-model:value="keyword"
          size="small"
          allow-clear
          placeholder="按编码 / 名称 / 适配器搜索"
          style="width: 220px"
        >
          <template #prefix>
            <SearchOutlined />
          </template>
        </a-input>
        <a-select
          v-model:value="typeFilter"
          size="small"
          style="width: 130px"
          :options="typeOptions"
        />
        <a-button
          size="small"
          :loading="loading"
          @click="loadConnectors"
        >
          <template #icon>
            <ReloadOutlined />
          </template>
          刷新
        </a-button>
      </a-space>
    </div>

    <a-spin :spinning="loading">
      <a-row
        v-if="filteredConnectors.length > 0"
        :gutter="[12, 12]"
      >
        <a-col
          v-for="item in filteredConnectors"
          :key="item.id"
          :xs="24"
          :sm="12"
          :lg="8"
          :xxl="6"
        >
          <div class="connector-card">
            <div class="connector-head">
              <div class="connector-title">
                <span class="connector-name">{{ item.connectorName || item.connectorCode }}</span>
                <a-tag
                  :color="typeColor(item.connectorType)"
                  class="connector-type"
                >
                  {{ typeLabel(item.connectorType) }}
                </a-tag>
              </div>
              <a-tag :color="statusColor(item.status)">
                {{ statusLabel(item.status) }}
              </a-tag>
            </div>

            <div class="connector-meta">
              <span
                class="connector-code"
                :title="item.connectorCode"
              >{{ item.connectorCode }}</span>
              <span class="connector-version">适配器 {{ item.adapter || '-' }} · 版本 {{ item.version || '-' }}</span>
            </div>

            <div class="connector-caps">
              <template v-if="capabilitiesOf(item).length > 0">
                <a-tag
                  v-for="cap in capabilitiesOf(item)"
                  :key="cap"
                  color="blue"
                  class="cap-tag"
                >
                  {{ cap }}
                </a-tag>
              </template>
              <span
                v-else
                class="text-muted"
              >未声明服务能力</span>
            </div>

            <div class="connector-footer">
              <a-button
                type="link"
                size="small"
                @click="showSchema(item)"
              >
                查看 Schema
              </a-button>
            </div>
          </div>
        </a-col>
      </a-row>
      <a-empty
        v-else-if="!loading"
        :image="simpleImage"
        :description="connectors.length === 0 ? '暂无连接器（后端未注册任何适配器）' : '没有符合筛选条件的连接器'"
      />
    </a-spin>

    <!-- Schema 抽屉 -->
    <a-drawer
      :open="schemaVisible"
      :title="schemaTitle"
      width="640px"
      @close="schemaVisible = false"
    >
      <pre class="code-block">{{ schemaContent || '（该连接器尚未采集 Schema；请先执行一次同步，或到「字段映射」刷新源字段目录）' }}</pre>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Empty, message } from 'ant-design-vue'
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue'
import {
  prettyJson,
  syncIpaasApi,
  toStringArray,
  type IpaasConnector,
} from '@/api/syncIpaas'

const loading = ref(false)
const connectors = ref<IpaasConnector[]>([])
const keyword = ref('')
const typeFilter = ref<string>('')

const simpleImage = Empty.PRESENTED_IMAGE_SIMPLE

const schemaVisible = ref(false)
const schemaTitle = ref('连接器 Schema')
const schemaContent = ref('')

const typeOptions = [
  { label: '全部角色', value: '' },
  { label: '来源（SOURCE）', value: 'SOURCE' },
  { label: '目标（TARGET）', value: 'TARGET' },
]

const filteredConnectors = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const type = typeFilter.value.trim().toUpperCase()
  return connectors.value.filter((item) => {
    if (type && String(item.connectorType || '').toUpperCase() !== type) return false
    if (!kw) return true
    return [item.connectorCode, item.connectorName, item.adapter, item.version]
      .some(v => String(v ?? '').toLowerCase().includes(kw))
  })
})

/** 连接器角色：SOURCE / TARGET，其余值原样显示 */
function typeLabel(value?: string): string {
  const v = String(value ?? '').toUpperCase()
  if (v === 'SOURCE') return '来源'
  if (v === 'TARGET') return '目标'
  return value ? String(value) : '-'
}

function typeColor(value?: string): string {
  const v = String(value ?? '').toUpperCase()
  if (v === 'SOURCE') return 'geekblue'
  if (v === 'TARGET') return 'purple'
  return 'default'
}

/**
 * 连接器状态：后端可能是 1/0，也可能是 ENABLED/DISABLED/ACTIVE。
 * 只把「明确启用」的判为启用，其余（含未知）一律按停用显示 —— 未知状态不该被当成可用。
 */
function statusLabel(value?: number | string | null): string {
  if (value === undefined || value === null || value === '') return '未知'
  const v = String(value).toUpperCase()
  if (v === '1' || v === 'ENABLED' || v === 'ACTIVE' || v === 'TRUE') return '已启用'
  if (v === '0' || v === 'DISABLED' || v === 'FALSE') return '已停用'
  return String(value)
}

function statusColor(value?: number | string | null): string {
  const label = statusLabel(value)
  if (label === '已启用') return 'green'
  if (label === '已停用') return 'default'
  return 'orange'
}

/** capabilities 可能是数组或 JSON 字符串，统一成数组（解析失败时退回单标签原文） */
function capabilitiesOf(item: IpaasConnector): string[] {
  const list = toStringArray(item.capabilities)
  if (list.length > 0) return list
  const raw = item.capabilities
  if (raw && typeof raw === 'string' && !raw.trim().startsWith('[')) return [raw.trim()]
  return []
}

function schemaTextOf(item: IpaasConnector): string {
  // 空对象 {} 是「未采集」，不是有效内容：返回空串，让抽屉显示可操作的提示
  const raw = item.schemaJson
  if (raw && typeof raw === 'object' && !Array.isArray(raw) && Object.keys(raw).length === 0) {
    return ''
  }
  return prettyJson(raw)
}

function showSchema(item: IpaasConnector) {
  schemaTitle.value = `Schema · ${item.connectorName || item.connectorCode}`
  schemaContent.value = schemaTextOf(item)
  schemaVisible.value = true
}

async function loadConnectors() {
  loading.value = true
  try {
    const res = await syncIpaasApi.connectors()
    connectors.value = Array.isArray(res) ? res : []
  } catch (e) {
    connectors.value = []
    message.error('加载连接器列表失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

onMounted(loadConnectors)

defineExpose({ reload: loadConnectors })
</script>

<style scoped>
.ipaas-connectors { display: flex; flex-direction: column; gap: 12px; }

.panel-toolbar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.panel-heading h3 { margin: 0 0 4px; font-size: 16px; font-weight: 600; }
.panel-desc { font-size: 12px; color: var(--text-3); }

.connector-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  height: 100%;
  padding: 14px 16px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  transition: box-shadow var(--motion-fast) var(--ease-standard);
}
.connector-card:hover { box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06); }

.connector-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}
.connector-title { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.connector-name { font-size: 14px; font-weight: 600; color: var(--text-1); }
.connector-type { margin: 0; }

.connector-meta { display: flex; flex-direction: column; gap: 2px; font-size: 12px; }
.connector-code {
  font-family: Consolas, Menlo, monospace;
  color: var(--text-2);
  word-break: break-all;
}
.connector-version { color: var(--text-3); }

.connector-caps { display: flex; align-items: center; gap: 4px; flex-wrap: wrap; min-height: 24px; }
.cap-tag { margin: 0; }

.connector-footer {
  margin-top: auto;
  padding-top: 4px;
  border-top: 1px dashed var(--border-subtle);
}

.text-muted { color: var(--text-3); font-size: 12px; }

.code-block {
  max-height: 70vh;
  margin: 0;
  padding: 12px;
  overflow: auto;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
}
</style>
