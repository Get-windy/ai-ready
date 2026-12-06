<template>
  <div class="sync-ops">
    <!-- ══════════════════ ① 引擎就绪 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>引擎就绪</h4>
          <span class="section-desc">
            排查「同步为什么不动」的第一站：数据库通不通、死信堆了多少、有没有任务卡了很久
          </span>
        </div>
        <a-button
          size="small"
          :loading="readinessLoading"
          @click="loadReadiness"
        >
          <template #icon>
            <ReloadOutlined />
          </template>
          刷新
        </a-button>
      </div>

      <a-spin :spinning="readinessLoading">
        <a-empty
          v-if="!readiness && !readinessLoading"
          :image="simpleImage"
          description="没有取到引擎就绪信息（引擎可能未启动）"
        />
        <a-row
          v-else-if="readiness"
          :gutter="12"
        >
          <a-col :span="8">
            <div class="metric-card">
              <div class="metric-label">
                数据库
              </div>
              <div class="metric-value">
                <a-tag :color="dbOk === true ? 'green' : dbOk === false ? 'red' : 'default'">
                  {{ dbOk === true ? '可用' : dbOk === false ? '不可用' : '未知' }}
                </a-tag>
              </div>
            </div>
          </a-col>
          <a-col :span="8">
            <div class="metric-card">
              <div class="metric-label">
                待处理死信
              </div>
              <div class="metric-value">
                <a-tag :color="pendingDeadLetters > 0 ? 'orange' : 'green'">
                  {{ formatNumber(pendingDeadLetters) }} 条
                </a-tag>
              </div>
            </div>
          </a-col>
          <a-col :span="8">
            <div class="metric-card">
              <div class="metric-label">
                最老 running 任务
              </div>
              <div class="metric-value">
                <a-tag :color="oldestRunningMinutes >= STALL_MINUTES ? 'red' : oldestRunningMinutes > 0 ? 'blue' : 'default'">
                  {{ oldestRunningMinutes > 0 ? `${formatNumber(oldestRunningMinutes)} 分钟` : '无运行中任务' }}
                </a-tag>
              </div>
            </div>
          </a-col>
        </a-row>
        <div
          v-if="readiness?.message"
          class="readiness-message"
        >
          {{ readiness.message }}
        </div>
      </a-spin>
    </section>

    <!-- ══════════════════ ② Schema 漂移 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>Schema 漂移</h4>
          <span class="section-desc">
            源平台改了字段名或改了类型时记在这里。漂移不会自动改映射 —— 需要人工确认后去「字段映射」调整
          </span>
        </div>
        <a-space :size="8">
          <a-select
            v-model:value="driftFilters.sourceType"
            size="small"
            style="width: 160px"
            :options="sourceFilterOptions"
            @change="onDriftFilterChange"
          />
          <a-select
            v-model:value="driftFilters.resolved"
            size="small"
            style="width: 130px"
            :options="RESOLVED_OPTIONS"
            @change="onDriftFilterChange"
          />
          <a-button
            size="small"
            :loading="driftLoading"
            @click="loadDrift"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
        </a-space>
      </div>

      <ArVxeTable
        :columns="driftColumns"
        :data-source="driftRows"
        :pagination="driftPagination"
        :loading="driftLoading"
        size="small"
        row-key="__rowKey"
        :scroll="{ x: 900 }"
        @change="onDriftTableChange"
      >
        <template #emptyText>
          <a-empty
            :image="simpleImage"
            description="没有检测到字段漂移"
          />
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'sourceType'">
            {{ sourceLabel(record.sourceType) || '-' }}
          </template>
          <template v-else-if="column.key === 'billType'">
            {{ record.billType || '-' }}
          </template>
          <template v-else-if="column.key === 'field'">
            <span class="mono">{{ driftField(record) }}</span>
          </template>
          <template v-else-if="column.key === 'typeChange'">
            <span class="mono">{{ driftTypeText(record) }}</span>
          </template>
          <template v-else-if="column.key === 'firstSeen'">
            {{ formatServerTime(driftTime(record, 'first')) }}
          </template>
          <template v-else-if="column.key === 'lastSeen'">
            {{ formatServerTime(driftTime(record, 'last')) }}
          </template>
          <template v-else-if="column.key === 'resolved'">
            <a-tag :color="isResolved(record) ? 'green' : 'orange'">
              {{ isResolved(record) ? '已处理' : '待处理' }}
            </a-tag>
          </template>
        </template>
      </ArVxeTable>
    </section>

    <!-- ══════════════════ ③ 映射审计 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>映射审计</h4>
          <span class="section-desc">
            映射方案的发布 / 回滚 / 保存记录：谁、在什么时候、动了哪个版本、影响多少行
          </span>
        </div>
        <a-space :size="8">
          <a-select
            v-model:value="auditProfileId"
            size="small"
            style="width: 260px"
            show-search
            option-filter-prop="label"
            placeholder="选择映射方案"
            :options="profileOptions"
            :loading="profileLoading"
            @change="onProfileChange"
          />
          <a-button
            size="small"
            :loading="mappingAuditLoading"
            :disabled="!auditProfileId"
            @click="loadMappingAudit"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
        </a-space>
      </div>

      <a-empty
        v-if="!auditProfileId"
        :image="simpleImage"
        description="请先选择一个映射方案"
      />
      <ArVxeTable
        v-else
        :columns="mappingAuditColumns"
        :data-source="mappingAuditRows"
        :pagination="mappingAuditPagination"
        :loading="mappingAuditLoading"
        size="small"
        row-key="__rowKey"
        :scroll="{ x: 820 }"
        @change="onMappingAuditTableChange"
      >
        <template #emptyText>
          <a-empty
            :image="simpleImage"
            description="该方案还没有变更记录"
          />
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'version'">
            v{{ record.version ?? '-' }}
          </template>
          <template v-else-if="column.key === 'action'">
            <a-tag :color="auditActionColor(record.action)">
              {{ auditActionLabel(record.action) }}
            </a-tag>
          </template>
          <template v-else-if="column.key === 'operator'">
            {{ operatorOf(record) }}
          </template>
          <template v-else-if="column.key === 'rowCount'">
            {{ formatNumber(pickField(record, ['rowCount', 'affectedRows', 'rows'])) }}
          </template>
          <template v-else-if="column.key === 'createdAt'">
            {{ formatServerTime(recordTime(record)) }}
          </template>
        </template>
      </ArVxeTable>
    </section>

    <!-- ══════════════════ ④ 删除对账 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>删除对账</h4>
          <span class="section-desc">
            比对源平台与本地：把源端已经查不到、本地还留着的单据列出来
          </span>
        </div>
      </div>

      <a-alert
        type="warning"
        show-icon
        class="section-alert"
        message="只告警，不删数据"
        description="对账结果仅用于人工判断。系统不会因为这份结果自动删除任何本地单据；确需清理请走业务侧的作废 / 删除流程。"
      />

      <div class="filter-bar">
        <span class="filter-label">同步配置</span>
        <a-select
          v-model:value="reconcileForm.configId"
          size="small"
          style="width: 200px"
          show-search
          option-filter-prop="label"
          placeholder="选择要核对的配置"
          :options="configOptions"
        />
        <span class="filter-label">单据类型</span>
        <a-select
          v-model:value="reconcileForm.billType"
          size="small"
          style="width: 180px"
          allow-clear
          placeholder="全部（按配置）"
          :options="reconcileBillTypeOptions"
        />
        <span class="filter-label">最多翻页</span>
        <a-input-number
          v-model:value="reconcileForm.maxPages"
          size="small"
          :min="1"
          :max="200"
          style="width: 90px"
        />
        <a-button
          type="primary"
          size="small"
          :loading="reconcileLoading"
          :disabled="!reconcileForm.configId"
          @click="runReconcile"
        >
          运行对账（dry-run）
        </a-button>
      </div>

      <a-spin :spinning="reconcileLoading">
        <div
          v-if="reconcileResult"
          class="result-card"
        >
          <a-row :gutter="12">
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  源端条数
                </div>
                <div class="metric-value">
                  {{ formatNumber(reconcileNumbers.source) }}
                </div>
              </div>
            </a-col>
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  本地条数
                </div>
                <div class="metric-value">
                  {{ formatNumber(reconcileNumbers.local) }}
                </div>
              </div>
            </a-col>
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  缺失（源端没有）
                </div>
                <div class="metric-value">
                  <a-tag :color="reconcileNumbers.missing > 0 ? 'orange' : 'green'">
                    {{ formatNumber(reconcileNumbers.missing) }}
                  </a-tag>
                </div>
              </div>
            </a-col>
          </a-row>

          <div class="result-block">
            <div class="result-title">
              缺失样例（仅展示前 {{ RECONCILE_SAMPLE_LIMIT }} 条）
            </div>
            <a-empty
              v-if="reconcileSamples.length === 0"
              :image="simpleImage"
              description="没有缺失单据"
            />
            <ul
              v-else
              class="sample-list"
            >
              <li
                v-for="(s, i) in reconcileSamples"
                :key="i"
              >
                {{ sampleText(s) }}
              </li>
            </ul>
          </div>
          <div
            v-if="reconcileResult.message"
            class="result-message"
          >
            {{ reconcileResult.message }}
          </div>
        </div>
        <a-empty
          v-else-if="!reconcileLoading"
          :image="simpleImage"
          description="还没有运行过对账"
        />
      </a-spin>
    </section>

    <!-- ══════════════════ ⑤ 本地回填 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>本地回填</h4>
          <span class="section-desc">
            用已下载的原始数据重放映射，补齐本地表缺的列（默认只补 status）。建议先 dry-run 看数字
          </span>
        </div>
      </div>

      <div class="filter-bar">
        <span class="filter-label">同步配置</span>
        <a-select
          v-model:value="repairForm.configId"
          size="small"
          style="width: 200px"
          show-search
          option-filter-prop="label"
          placeholder="选择要回填的配置"
          :options="configOptions"
          @change="onRepairConfigChange"
        />
        <span class="filter-label">单据类型</span>
        <a-select
          v-model:value="repairForm.billType"
          size="small"
          style="width: 180px"
          allow-clear
          placeholder="全部（按配置）"
          :options="repairBillTypeOptions"
        />
        <span class="filter-label">列白名单</span>
        <a-select
          v-model:value="repairForm.columns"
          size="small"
          mode="multiple"
          style="min-width: 200px; max-width: 320px"
          placeholder="status（默认）"
          :options="COLUMN_OPTIONS"
          :max-tag-count="2"
        />
        <span class="filter-label">dry-run</span>
        <a-switch
          v-model:checked="repairForm.dryRun"
          size="small"
          checked-children="是"
          un-checked-children="否"
        />
        <a-button
          type="primary"
          size="small"
          :loading="repairLoading"
          :disabled="!repairForm.configId"
          @click="runRepair"
        >
          运行回填
        </a-button>
      </div>
      <div class="form-tip">
        dry-run = 只统计不写库；关闭后会真正修改本地业务表，请先用 dry-run 确认行数。
        列白名单为空时按 status 处理；未核实过的列会被后端忽略并在结果里列出。
      </div>

      <a-spin :spinning="repairLoading">
        <div
          v-if="repairResult"
          class="result-card"
        >
          <a-row :gutter="12">
            <a-col :span="6">
              <div class="metric-card">
                <div class="metric-label">
                  扫描行数
                </div>
                <div class="metric-value">
                  {{ formatNumber(repairResult.scanned) }}
                </div>
              </div>
            </a-col>
            <a-col :span="6">
              <div class="metric-card">
                <div class="metric-label">
                  {{ repairResult.dryRun ? '将更新' : '已更新' }}
                </div>
                <div class="metric-value">
                  {{ formatNumber(repairResult.updated) }}
                </div>
              </div>
            </a-col>
            <a-col :span="6">
              <div class="metric-card">
                <div class="metric-label">
                  跳过
                </div>
                <div class="metric-value">
                  {{ formatNumber(repairResult.skipped) }}
                </div>
              </div>
            </a-col>
            <a-col :span="6">
              <div class="metric-card">
                <div class="metric-label">
                  被忽略的列
                </div>
                <div class="metric-value">
                  <a-tag
                    v-for="c in ignoredColumns"
                    :key="c"
                    color="orange"
                    size="small"
                  >
                    {{ c }}
                  </a-tag>
                  <span v-if="ignoredColumns.length === 0">无</span>
                </div>
              </div>
            </a-col>
          </a-row>
          <div
            v-if="appliedColumns.length"
            class="result-block"
          >
            <div class="result-title">
              实际生效的列
            </div>
            <a-space wrap>
              <a-tag
                v-for="c in appliedColumns"
                :key="c"
                color="green"
                size="small"
              >
                {{ c }}
              </a-tag>
            </a-space>
          </div>
          <div
            v-if="repairResult.message"
            class="result-message"
          >
            {{ repairResult.message }}
          </div>
        </div>
        <a-empty
          v-else-if="!repairLoading"
          :image="simpleImage"
          description="还没有运行过回填"
        />
      </a-spin>
    </section>

    <!-- ══════════════════ ⑥ 配置变更审计 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>配置变更审计</h4>
          <span class="section-desc">
            同步配置被谁、在什么时候改了什么（账号口令一类的敏感值只显示是否变更）
          </span>
        </div>
        <a-space :size="8">
          <a-select
            v-model:value="configAuditConfigId"
            size="small"
            style="width: 200px"
            show-search
            option-filter-prop="label"
            placeholder="选择同步配置"
            :options="configOptions"
            @change="onConfigAuditConfigChange"
          />
          <a-button
            size="small"
            :loading="configAuditLoading"
            @click="loadConfigAudit"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
        </a-space>
      </div>

      <ArVxeTable
        :columns="configAuditColumns"
        :data-source="configAuditRows"
        :pagination="configAuditPagination"
        :loading="configAuditLoading"
        size="small"
        row-key="__rowKey"
        :scroll="{ x: 860 }"
        @change="onConfigAuditTableChange"
      >
        <template #emptyText>
          <a-empty
            :image="simpleImage"
            :description="configAuditConfigId ? '该配置还没有变更记录' : '请选择配置，或直接查看全部配置的变更'"
          />
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'configName'">
            {{ configLabel(record.configId) }}
          </template>
          <template v-else-if="column.key === 'field'">
            <span class="mono">{{ auditFieldLabel(record) }}</span>
          </template>
          <template v-else-if="column.key === 'oldValue'">
            {{ auditValueText(record, 'oldValue') }}
          </template>
          <template v-else-if="column.key === 'newValue'">
            {{ auditValueText(record, 'newValue') }}
          </template>
          <template v-else-if="column.key === 'operator'">
            {{ operatorOf(record) }}
          </template>
          <template v-else-if="column.key === 'createdAt'">
            {{ formatServerTime(recordTime(record)) }}
          </template>
        </template>
      </ArVxeTable>
    </section>
  </div>
</template>

<script setup lang="ts">
/**
 * 运维诊断面板
 *
 * 只做「看」和「跑诊断」两件事：这里的每个动作要么纯读（漂移/审计/就绪度），
 * 要么是**不会删数据**的对账，要么默认 dry-run（回填）。
 * 目的（用户口径）：同步跑不动 / 数据对不上时，不必登服务器看日志，
 * 在这个页面上就能定位到「引擎是否就绪、哪一列没落地、源端是不是把单删了」。
 *
 * ⚠️ 所有接口都只由父页面在**首次切到本 tab 时**挂载（见 index.vue 的 opsTabLoaded），
 *    避免一进外链同步页就把六个诊断接口全打一遍。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { Empty, Modal, message } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import {
  pickField,
  syncOpsApi,
  type ConfigAuditItem,
  type EngineReadiness,
  type MappingAuditItem,
  type ReconcileResult,
  type RepairResult,
  type SchemaDriftItem,
} from '@/api/syncOps'
import { syncMappingProfileApi, type MappingProfile } from '@/api/syncMapping'
import { formatNumber } from '@/api/syncIpaas'

/** 同步配置下拉项（由父页面注入，避免本组件重复请求配置接口） */
interface ConfigOption {
  id: number | string
  label: string
  sourceType?: string
  billTypes?: Array<{ code: string; name?: string }>
}

/** 可同步平台（父页面从引擎注册表拿到） */
interface SourceOption {
  systemCode: string
  systemName?: string
}

const props = withDefaults(defineProps<{
  configs?: ConfigOption[]
  sources?: SourceOption[]
}>(), {
  configs: () => [],
  sources: () => [],
})

const simpleImage = Empty.PRESENTED_IMAGE_SIMPLE

/** 与父页面 SYNC_STALL_MINUTES 对齐：超过这个分钟数就标红（引擎翻页间隔是秒级，10 分钟留足余量） */
const STALL_MINUTES = 10
/** 对账缺失样例最多展示这么多条（后端可能给很多，界面上不需要全铺） */
const RECONCILE_SAMPLE_LIMIT = 20

// ── 通用：时间 / 操作人 / 配置名 ──

/**
 * 解析后端 LocalDateTime。
 *
 * 服务器按 UTC 存储但 JSON 没有时区后缀，浏览器会当本地时间 → UTC+8 下凭空多 8 小时。
 * 无 Z/偏移的一律按 UTC 解析（与父页面 parseServerTime 同一口径）。
 */
function parseServerTime(raw: any): number {
  if (!raw) return 0
  let text = String(raw).trim().replace(' ', 'T')
  if (!/^\d+$/.test(text) && !/[zZ]|[+-]\d{2}:?\d{2}$/.test(text)) text += 'Z'
  const t = typeof raw === 'number' ? raw : Date.parse(text)
  return Number.isNaN(t) ? 0 : t
}

/** 时间列统一用本地时区展示；数字时间戳与非时间文案原样透出 */
function formatServerTime(raw: any): string {
  if (raw === undefined || raw === null || raw === '') return '-'
  const t = parseServerTime(raw)
  if (!t) return String(raw)
  return new Date(t).toLocaleString('zh-CN', { hour12: false })
}

function operatorOf(row: any): string {
  return String(pickField(row, ['operatorName', 'operator', 'operatedBy', 'createdBy', 'userName']) ?? '-')
}

function recordTime(row: any): any {
  return pickField(row, ['createdAt', 'operatedAt', 'updateTime', 'createTime', 'time'])
}

function configLabel(configId?: number | string | null): string {
  if (configId === undefined || configId === null || configId === '') return '-'
  const hit = props.configs.find(c => String(c.id) === String(configId))
  return hit ? hit.label : `#${configId}`
}

function sourceLabel(sourceType?: string): string {
  if (!sourceType) return ''
  const hit = props.sources.find(s => s.systemCode === sourceType)
  return hit?.systemName || sourceType
}

const configOptions = computed(() =>
  props.configs.map(c => ({ label: c.label, value: c.id })),
)

function billTypesOf(configId?: number | string | null): Array<{ code: string; name?: string }> {
  const hit = props.configs.find(c => String(c.id) === String(configId))
  return hit?.billTypes || []
}

// ── ① 引擎就绪 ──

const readiness = ref<EngineReadiness | null>(null)
const readinessLoading = ref(false)

/** DB 是否可用：后端可能给 dbOk / db / database / dbStatus 中任意一个 */
const dbOk = computed<boolean | null>(() => {
  const r = readiness.value
  if (!r) return null
  const raw = pickField(r, ['dbOk', 'db', 'database', 'dbAvailable', 'databaseOk'])
  if (raw === undefined) {
    const status = String(pickField(r, ['dbStatus', 'databaseStatus']) ?? '').toUpperCase()
    if (!status) return null
    return ['UP', 'OK', 'CONNECTED', 'READY', 'TRUE'].includes(status)
  }
  if (typeof raw === 'boolean') return raw
  const text = String(raw).toUpperCase()
  if (['TRUE', 'UP', 'OK', 'CONNECTED', 'READY'].includes(text)) return true
  if (['FALSE', 'DOWN', 'FAIL', 'ERROR'].includes(text)) return false
  return null
})

const pendingDeadLetters = computed(() =>
  Number(pickField(readiness.value, ['pendingDeadLetters', 'deadLetterPending', 'deadLetters', 'deadLetterCount']) ?? 0) || 0,
)

const oldestRunningMinutes = computed(() =>
  Number(pickField(readiness.value, ['oldestRunningMinutes', 'runningMinutes', 'oldestRunningMin']) ?? 0) || 0,
)

async function loadReadiness() {
  if (readinessLoading.value) return
  readinessLoading.value = true
  try {
    readiness.value = await syncOpsApi.engineReadiness()
  } catch {
    // 5xx 的原始文案由 request 层节流成一句「服务暂时不可用」，这里只补一句业务含义
    readiness.value = null
    message.error('读取引擎就绪信息失败，请确认同步引擎已启动')
  } finally {
    readinessLoading.value = false
  }
}

// ── ② Schema 漂移 ──

const driftRows = ref<SchemaDriftItem[]>([])
const driftLoading = ref(false)
const driftPage = reactive({ pageNum: 1, pageSize: 20, total: 0 })
const driftFilters = reactive<{ sourceType?: string; resolved?: string }>({
  sourceType: undefined,
  resolved: '',
})

const RESOLVED_OPTIONS = [
  { label: '全部状态', value: '' },
  { label: '待处理', value: 'false' },
  { label: '已处理', value: 'true' },
]

const sourceFilterOptions = computed(() => [
  { label: '全部来源类型', value: '' },
  ...props.sources.map(s => ({ label: s.systemName || s.systemCode, value: s.systemCode })),
])

const driftColumns = [
  { title: '来源类型', key: 'sourceType', width: 140 },
  { title: '单据类型', key: 'billType', width: 130 },
  { title: '字段', key: 'field', width: 180, ellipsis: true },
  { title: '类型变化', key: 'typeChange', width: 200, ellipsis: true },
  { title: '首次发现', key: 'firstSeen', width: 170 },
  { title: '最近发现', key: 'lastSeen', width: 170 },
  { title: '处理状态', key: 'resolved', width: 110, align: 'center' as const },
]

const driftPagination = computed(() => ({
  current: driftPage.pageNum,
  pageSize: driftPage.pageSize,
  total: driftPage.total,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}))

function driftField(row: SchemaDriftItem): string {
  return String(pickField(row, ['field', 'fieldName', 'sourceField', 'columnName', 'column']) ?? '-')
}

/** 类型变化文案：优先用后端给的可读文案，没有才拼「旧 → 新」 */
function driftTypeText(row: SchemaDriftItem): string {
  const direct = pickField(row, ['driftDescription', 'description', 'changeType', 'driftType'])
  const from = pickField(row, ['localType', 'oldType', 'expectedType', 'localDataType'])
  const to = pickField(row, ['remoteType', 'newType', 'actualType', 'dataType'])
  if (from || to) return `${from ?? '?'} → ${to ?? '?'}`
  return direct ? String(direct) : '-'
}

function driftTime(row: SchemaDriftItem, which: 'first' | 'last'): any {
  return which === 'first'
    ? pickField(row, ['firstSeenAt', 'firstSeen', 'firstDetectedAt', 'createdAt'])
    : pickField(row, ['lastSeenAt', 'lastSeen', 'lastDetectedAt', 'updatedAt'])
}

function isResolved(row: SchemaDriftItem): boolean {
  // 后端可能是 boolean / 0/1 / "0"/"1" / "true"，统一按 unknown 比较
  const v: unknown = row.resolved
  return v === true || v === 1 || v === '1' || v === 'true'
}

async function loadDrift() {
  driftLoading.value = true
  try {
    const res = await syncOpsApi.schemaDrift({
      sourceType: driftFilters.sourceType || undefined,
      resolved: driftFilters.resolved || undefined,
      pageNum: driftPage.pageNum,
      pageSize: driftPage.pageSize,
    })
    driftRows.value = withRowKeys(res.records, 'drift')
    driftPage.total = res.total
    if (res.current > 0) driftPage.pageNum = res.current
    if (res.size > 0) driftPage.pageSize = res.size
  } catch {
    driftRows.value = []
    driftPage.total = 0
    message.error('加载 Schema 漂移失败，请稍后重试')
  } finally {
    driftLoading.value = false
  }
}

function onDriftFilterChange() {
  driftPage.pageNum = 1
  void loadDrift()
}

function onDriftTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || driftPage.pageSize
  if (current === driftPage.pageNum && size === driftPage.pageSize) return
  driftPage.pageNum = current
  driftPage.pageSize = size
  void loadDrift()
}

// ── ③ 映射审计 ──

const profiles = ref<MappingProfile[]>([])
const profileLoading = ref(false)
const auditProfileId = ref<number | string | undefined>(undefined)
const mappingAuditRows = ref<MappingAuditItem[]>([])
const mappingAuditLoading = ref(false)
const mappingAuditPage = reactive({ pageNum: 1, pageSize: 20, total: 0 })

const profileOptions = computed(() =>
  profiles.value.map(p => ({
    label: `${p.profileName || p.profileCode}${p.sourceType ? `（${sourceLabel(p.sourceType)}）` : ''}`
      + `${p.currentVersion ? ` v${p.currentVersion}` : ''}`,
    value: p.id,
  })),
)

const mappingAuditColumns = [
  { title: '版本', key: 'version', width: 90 },
  { title: '动作', key: 'action', width: 110 },
  { title: '操作人', key: 'operator', width: 140 },
  { title: '影响行数', key: 'rowCount', width: 110, align: 'right' as const },
  { title: '时间', key: 'createdAt', width: 180 },
  { title: '备注', dataIndex: 'remark', key: 'remark', ellipsis: true },
]

const mappingAuditPagination = computed(() => ({
  current: mappingAuditPage.pageNum,
  pageSize: mappingAuditPage.pageSize,
  total: mappingAuditPage.total,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}))

const AUDIT_ACTION_LABELS: Record<string, string> = {
  publish: '发布',
  rollback: '回滚',
  save: '保存草稿',
  draft: '创建草稿',
  create: '新建',
  update: '修改',
  delete: '删除',
  copy: '复制方案',
  disable: '停用',
}

function auditActionLabel(action?: string): string {
  if (!action) return '-'
  return AUDIT_ACTION_LABELS[String(action).toLowerCase()] || String(action)
}

function auditActionColor(action?: string): string {
  const key = String(action || '').toLowerCase()
  if (key === 'publish') return 'green'
  if (key === 'rollback') return 'orange'
  if (key === 'delete' || key === 'disable') return 'red'
  return 'blue'
}

async function loadProfiles() {
  profileLoading.value = true
  try {
    const list = await syncMappingProfileApi.list()
    profiles.value = Array.isArray(list) ? list : []
  } catch {
    profiles.value = []
    message.error('加载映射方案失败，请稍后重试')
  } finally {
    profileLoading.value = false
  }
}

async function loadMappingAudit() {
  if (!auditProfileId.value) return
  mappingAuditLoading.value = true
  try {
    const res = await syncOpsApi.mappingAudit(auditProfileId.value, {
      pageNum: mappingAuditPage.pageNum,
      pageSize: mappingAuditPage.pageSize,
    })
    mappingAuditRows.value = withRowKeys(res.records, 'map-audit')
    mappingAuditPage.total = res.total
  } catch {
    mappingAuditRows.value = []
    mappingAuditPage.total = 0
    message.error('加载映射审计失败，请稍后重试')
  } finally {
    mappingAuditLoading.value = false
  }
}

function onProfileChange() {
  mappingAuditPage.pageNum = 1
  void loadMappingAudit()
}

function onMappingAuditTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || mappingAuditPage.pageSize
  if (current === mappingAuditPage.pageNum && size === mappingAuditPage.pageSize) return
  mappingAuditPage.pageNum = current
  mappingAuditPage.pageSize = size
  void loadMappingAudit()
}

// ── ④ 删除对账 ──

const reconcileForm = reactive<{
  configId?: number | string
  billType?: string
  maxPages: number
}>({
  configId: undefined,
  billType: undefined,
  maxPages: 20,
})

const reconcileLoading = ref(false)
const reconcileResult = ref<ReconcileResult | null>(null)

const reconcileBillTypeOptions = computed(() =>
  billTypesOf(reconcileForm.configId).map(b => ({
    label: b.name ? `${b.name}（${b.code}）` : b.code,
    value: b.code,
  })),
)

const reconcileNumbers = computed(() => {
  const r = reconcileResult.value || {}
  return {
    source: Number(pickField(r, ['sourceCount', 'sourceTotal', 'sourceRows']) ?? 0) || 0,
    local: Number(pickField(r, ['localCount', 'localTotal', 'localRows']) ?? 0) || 0,
    missing: Number(pickField(r, ['missingCount', 'missing', 'deletedCount']) ?? 0) || 0,
  }
})

const reconcileSamples = computed<any[]>(() => {
  const r = reconcileResult.value
  const raw = pickField(r, ['missingSamples', 'samples', 'missing', 'missingList'])
  const list = Array.isArray(raw) ? raw : []
  return list.slice(0, RECONCILE_SAMPLE_LIMIT)
})

/** 样例可能是单据号字符串，也可能是整条记录（取单号/主键兜底） */
function sampleText(sample: any): string {
  if (sample === null || sample === undefined) return '-'
  if (typeof sample !== 'object') return String(sample)
  const id = pickField(sample, ['billId', 'billNo', 'code', 'no', 'id'])
  const name = pickField(sample, ['billType', 'name', 'title'])
  if (id && name) return `${name} · ${id}`
  if (id) return String(id)
  return JSON.stringify(sample)
}

async function runReconcile() {
  if (!reconcileForm.configId) {
    message.warning('请先选择同步配置')
    return
  }
  reconcileLoading.value = true
  reconcileResult.value = null
  try {
    const res = await syncOpsApi.reconcileDeleted({
      configId: reconcileForm.configId,
      billType: reconcileForm.billType || undefined,
      maxPages: reconcileForm.maxPages || undefined,
    })
    reconcileResult.value = res || {}
    if (res?.success === false) {
      message.error(res?.message || '对账未完成')
    } else if (reconcileNumbers.value.missing > 0) {
      message.warning(`对账完成：发现 ${reconcileNumbers.value.missing} 条源端已不存在的单据（仅告警，未删除任何数据）`)
    } else {
      message.success('对账完成：未发现源端缺失的单据')
    }
  } catch {
    message.error('对账失败：源平台连接异常或暂无该接口，请稍后重试')
  } finally {
    reconcileLoading.value = false
  }
}

// ── ⑤ 本地回填 ──

const COLUMN_OPTIONS = [
  { label: 'status（状态）', value: 'status' },
  { label: 'remark（备注）', value: 'remark' },
  { label: 'auditStatus（审核状态）', value: 'auditStatus' },
  { label: 'cancelStatus（作废状态）', value: 'cancelStatus' },
  { label: 'sourceNo（源单号）', value: 'sourceNo' },
]

const repairForm = reactive<{
  configId?: number | string
  billType?: string
  columns: string[]
  dryRun: boolean
}>({
  configId: undefined,
  billType: undefined,
  columns: ['status'],
  dryRun: true,
})

const repairLoading = ref(false)
const repairResult = ref<RepairResult | null>(null)

const repairBillTypeOptions = computed(() =>
  billTypesOf(repairForm.configId).map(b => ({
    label: b.name ? `${b.name}（${b.code}）` : b.code,
    value: b.code,
  })),
)

const ignoredColumns = computed<string[]>(() => {
  const raw = repairResult.value?.columnsIgnored
  return Array.isArray(raw) ? raw.map(String) : []
})

const appliedColumns = computed<string[]>(() => {
  const raw = repairResult.value?.columnsApplied
  return Array.isArray(raw) ? raw.map(String) : []
})

/** 换配置时清掉已经不属于该配置的单据类型 */
function onRepairConfigChange() {
  repairForm.billType = undefined
}

/**
 * 真写库前的确认框。
 *
 * 用 antd 的 Modal 而不是 window.confirm —— 后者在部分容器里会被拦、样式也不一致。
 * 单独抽成函数是为了让 runRepair 保持线性可读。
 */
function confirmWrite(): Promise<boolean> {
  return new Promise<boolean>((resolve) => {
    Modal.confirm({
      title: '确认写入本地数据？',
      content: '关闭 dry-run 后会真正修改本地业务表的指定列。建议先用 dry-run 确认扫描与更新行数。',
      okText: '确认回填',
      okType: 'danger',
      cancelText: '取消',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
}

async function runRepair() {
  if (!repairForm.configId) {
    message.warning('请先选择同步配置')
    return
  }
  // 真写库前再确认一次：它直接改业务表，且新值是重放映射算出来的
  if (!repairForm.dryRun) {
    const ok = await confirmWrite()
    if (!ok) return
  }
  // 记下本次意图：后端如果没回 dryRun 字段，也要按「本次是不是 dry-run」说人话
  const dryRun = repairForm.dryRun
  repairLoading.value = true
  repairResult.value = null
  try {
    const res = await syncOpsApi.repair(repairForm.configId, {
      billType: repairForm.billType || undefined,
      dryRun,
      columns: repairForm.columns.length ? repairForm.columns : undefined,
    })
    repairResult.value = { dryRun, ...(res || {}) }
    if (res?.success === false) {
      message.error(res?.message || '回填未完成')
      return
    }
    const updated = formatNumber(res?.updated)
    if (dryRun) {
      message.info(`dry-run 完成：将更新 ${updated} 行（未写入数据库）`)
    } else {
      message.success(`回填完成：已更新 ${updated} 行`)
    }
    if (ignoredColumns.value.length) {
      message.warning(`有 ${ignoredColumns.value.length} 列被忽略：${ignoredColumns.value.join('、')}`, 6)
    }
  } catch {
    // 5xx 的原始堆栈不外露：request 层已节流成一句通用提示，这里只补业务含义
    message.error('回填失败，请稍后重试或先检查引擎就绪状态')
  } finally {
    repairLoading.value = false
  }
}

// ── ⑥ 配置变更审计 ──

const configAuditConfigId = ref<number | string | undefined>(undefined)
const configAuditRows = ref<ConfigAuditItem[]>([])
const configAuditLoading = ref(false)
const configAuditPage = reactive({ pageNum: 1, pageSize: 20, total: 0 })

const configAuditColumns = [
  { title: '同步配置', key: 'configName', width: 180, ellipsis: true },
  { title: '字段', key: 'field', width: 200, ellipsis: true },
  { title: '旧值', key: 'oldValue', width: 200, ellipsis: true },
  { title: '新值', key: 'newValue', width: 200, ellipsis: true },
  { title: '操作人', key: 'operator', width: 130 },
  { title: '时间', key: 'createdAt', width: 180 },
]

const configAuditPagination = computed(() => ({
  current: configAuditPage.pageNum,
  pageSize: configAuditPage.pageSize,
  total: configAuditPage.total,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}))

/** 敏感字段：只显示「是否变更」，不回显口令内容 */
const SENSITIVE_FIELDS = ['sourcepassword', 'password', 'secret', 'token']

const CONFIG_FIELD_LABELS: Record<string, string> = {
  displayname: '显示名称',
  baseurl: 'API 地址',
  sourceusername: '登录账号',
  sourcepassword: '登录密码',
  syncmode: '同步方式',
  synccron: '同步频率',
  autosyncenabled: '自动同步',
  phase: '切换阶段',
  heartbeatinterval: '心跳间隔',
  verifylimit: '验证同步条数',
  billtypes: '同步单据类型',
  mappingprofile: '字段映射方案',
  remark: '备注',
  status: '启用状态',
}

function auditFieldLabel(row: ConfigAuditItem): string {
  const raw = String(pickField(row, ['fieldName', 'field', 'column', 'property']) ?? '')
  if (!raw) return '-'
  const label = CONFIG_FIELD_LABELS[raw.toLowerCase()]
  return label ? `${label}（${raw}）` : raw
}

/**
 * 值展示：敏感字段只显示「已变更」，不回显口令明文；空值显示 -；对象转 JSON。
 *
 * 审计表本身可能就存了口令的密文/明文，界面上再铺一遍等于二次泄露 ——
 * 所以只要字段名命中敏感名单，一律只说「变了」，不说「变成了什么」。
 */
function auditValueText(row: ConfigAuditItem, key: 'oldValue' | 'newValue'): string {
  const field = String(pickField(row, ['fieldName', 'field', 'column', 'property']) ?? '')
  if (SENSITIVE_FIELDS.includes(field.toLowerCase())) {
    return row[key] === undefined || row[key] === null || row[key] === '' ? '-' : '（已变更）'
  }
  return displayValue(row[key])
}

function displayValue(value: any): string {
  if (value === undefined || value === null || value === '') return '-'
  if (typeof value === 'object') {
    try { return JSON.stringify(value) } catch { return String(value) }
  }
  return String(value)
}

async function loadConfigAudit() {
  configAuditLoading.value = true
  try {
    const res = await syncOpsApi.configAudit({
      configId: configAuditConfigId.value || undefined,
      pageNum: configAuditPage.pageNum,
      pageSize: configAuditPage.pageSize,
    })
    configAuditRows.value = withRowKeys(res.records, 'cfg-audit')
    configAuditPage.total = res.total
  } catch {
    configAuditRows.value = []
    configAuditPage.total = 0
    message.error('加载配置变更审计失败，请稍后重试')
  } finally {
    configAuditLoading.value = false
  }
}

function onConfigAuditConfigChange() {
  configAuditPage.pageNum = 1
  void loadConfigAudit()
}

function onConfigAuditTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || configAuditPage.pageSize
  if (current === configAuditPage.pageNum && size === configAuditPage.pageSize) return
  configAuditPage.pageNum = current
  configAuditPage.pageSize = size
  void loadConfigAudit()
}

// ── 行 key：后端不一定给 id，用「序号 + 业务键」兜底，避免表格串行 ──

function withRowKeys<T extends Record<string, any>>(rows: T[], prefix: string): T[] {
  return rows.map((row, index) => ({ ...row, __rowKey: `${prefix}-${row?.id ?? index}` }))
}

// ── 挂载 ──

onMounted(() => {
  // 就绪度 + 漂移 + 配置审计是「一进来就想看」的三块；映射方案列表给下拉用（不发审计请求）
  void loadReadiness()
  void loadDrift()
  void loadConfigAudit()
  void loadProfiles()
})

defineExpose({
  /** 父页面「刷新」按钮可顺带刷新本面板 */
  reload: () => {
    void loadReadiness()
    void loadDrift()
    void loadConfigAudit()
    if (auditProfileId.value) void loadMappingAudit()
  },
})

</script>

<style scoped>
.sync-ops { display: flex; flex-direction: column; gap: 16px; }

.ops-section {
  padding: 12px 16px 16px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}

.section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.section-heading h4 { margin: 0 0 4px; font-size: 15px; font-weight: 600; }
.section-desc {
  display: block;
  max-width: 760px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
}

.section-alert { margin-bottom: 12px; }

.metric-card {
  padding: 10px 12px;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}
.metric-label { font-size: 12px; color: var(--text-3); margin-bottom: 6px; }
.metric-value { font-size: 15px; font-weight: 600; color: var(--text-1); }

.readiness-message {
  margin-top: 10px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--warning-600, var(--text-2));
}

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
.filter-label { font-size: 12px; color: var(--text-3); }

.form-tip {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
}

.result-card {
  margin-top: 12px;
  padding: 12px;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}
.result-block { margin-top: 12px; }
.result-title { margin-bottom: 6px; font-size: 13px; font-weight: 600; color: var(--text-1); }
.result-message { margin-top: 10px; font-size: 12px; color: var(--text-2); }

.sample-list {
  margin: 0;
  padding-left: 18px;
  max-height: 220px;
  overflow: auto;
  font-size: 12px;
  line-height: 1.8;
  color: var(--text-2);
}

.mono { font-family: Consolas, Menlo, monospace; font-size: 12px; }
</style>
