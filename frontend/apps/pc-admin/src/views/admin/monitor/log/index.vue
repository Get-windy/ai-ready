<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <!--
        系统日志（系统 → 系统监控 → 系统日志，菜单 62204 / component=views/admin/monitor/log）
        · 数据源全部为后端**已有**接口，无假数据兜底：
            ① 错误日志（前后端异常台账）→ ErrorReportController（/api/error-report/*）
               最近 N 条 / 日期范围查询（关键字 + 服务端分页）/ 统计；
               权限 log:error-report:list、log:error-report:stats
            ② 结构化日志（app*.jsonl 文件）→ StructuredLogController（/api/system/log/structured/*）
               分页查询 / 目录统计；权限 log:structured:list、log:structured:stats
        · ⚠️ 路由真相：菜单 62204 的 component 归一化后命中 dynamicRoutes.ts 的
          componentMap['admin/monitor/log']。本页落地后该键**已改为指向本文件**
          （此前指向 views/system/log/index.vue；该页并非独立菜单能力，改向前仅靠该
          别名可达，改向后失去唯一入口已删除，别名键 'system/log/index' 同步移除）。
          注：「操作日志」是**另一个页面** views/set/operation-log/index.vue（菜单 80630 /
          set:operation-log），与本页无关。（旧注释误称菜单 51611，该菜单在库中不存在。）
        · 错误日志能力（2026-10-04 后端已补齐，本页全部走服务端）：
            - 关键字（message/type/stackTrace）、level、source 均由 /query **服务端过滤**；
            - /query 返回 { records, total, page, pageSize } → 列表为**服务端分页**；
            - /statistics 返回 level 分布 / 近 N 天趋势 / 同错聚合 Top N（指纹去重），
              统计区全部来自服务端，不再按「当前加载结果」本地统计；
            - /recent 仅作「未选完整日期」时的兜底：该模式后端不筛选、不分页，
              故此时前端本地过滤 + 切片（页面内已注明）。
      -->
      <CategoryListLayout
        :tabs="TABS"
        :active-tab="activeTab"
        :show-category-panel="false"
        :show-table-footer="true"
        @tab-change="handleTabChange"
      >
        <!-- ═══ 工具栏右侧：刷新 ═══ -->
        <template #toolbar-right>
          <a-space :size="8">
            <a-button
              size="small"
              :loading="loading"
              @click="handleRefresh"
            >
              <ReloadOutlined /> 刷新
            </a-button>
          </a-space>
        </template>

        <!-- ═══ 查询区（每个 Tab 独立条件；横向 flex） ═══ -->
        <template #search-fields>
          <div class="search-area">
            <div class="search-row">
              <!-- ── 错误日志 Tab ── -->
              <template v-if="activeTab === 'error'">
                <span class="search-label">时间范围</span>
                <a-range-picker
                  v-model:value="errorForm.dateRange"
                  size="small"
                  value-format="YYYY-MM-DD"
                  :placeholder="['开始日期', '结束日期']"
                  style="width: 260px"
                  @change="handleSearch"
                />
                <span class="search-label">级别</span>
                <a-select
                  v-model:value="errorForm.level"
                  placeholder="全部级别"
                  size="small"
                  style="width: 120px"
                  allow-clear
                  :options="LEVEL_OPTIONS"
                  @change="handleSearch"
                />
                <span class="search-label">来源</span>
                <a-select
                  v-model:value="errorForm.source"
                  placeholder="全部来源"
                  size="small"
                  style="width: 130px"
                  allow-clear
                  :options="SOURCE_OPTIONS"
                  @change="handleSearch"
                />
                <span class="search-label">关键字</span>
                <a-input
                  v-model:value="errorForm.keyword"
                  placeholder="消息 / 类型 / 堆栈"
                  size="small"
                  style="width: 180px"
                  allow-clear
                  @press-enter="handleSearch"
                />
                <a-button
                  v-permission="'log:error-report:list'"
                  type="primary"
                  size="small"
                  @click="handleSearch"
                >
                  查询
                </a-button>
                <a-button
                  size="small"
                  @click="handleReset"
                >
                  重置
                </a-button>
              </template>

              <!-- ── 结构化日志 Tab ── -->
              <template v-else>
                <span class="search-label">时间范围</span>
                <a-range-picker
                  v-model:value="structuredForm.dateRange"
                  size="small"
                  value-format="YYYY-MM-DD"
                  :placeholder="['开始日期', '结束日期']"
                  style="width: 260px"
                  @change="handleSearch"
                />
                <span class="search-label">级别</span>
                <a-select
                  v-model:value="structuredForm.level"
                  placeholder="全部级别"
                  size="small"
                  style="width: 120px"
                  allow-clear
                  :options="STRUCTURED_LEVEL_OPTIONS"
                  @change="handleSearch"
                />
                <span class="search-label">Logger</span>
                <a-input
                  v-model:value="structuredForm.logger"
                  placeholder="logger 名称（模糊）"
                  size="small"
                  style="width: 200px"
                  allow-clear
                  @press-enter="handleSearch"
                />
                <span class="search-label">关键字</span>
                <a-input
                  v-model:value="structuredForm.keyword"
                  placeholder="消息 / 异常信息"
                  size="small"
                  style="width: 180px"
                  allow-clear
                  @press-enter="handleSearch"
                />
                <a-button
                  v-permission="'log:structured:list'"
                  type="primary"
                  size="small"
                  @click="handleSearch"
                >
                  查询
                </a-button>
                <a-button
                  size="small"
                  @click="handleReset"
                >
                  重置
                </a-button>
              </template>
            </div>
          </div>
        </template>

        <!-- ═══ 数据区 ═══ -->
        <template #table>
          <div class="monitor-body">
            <!-- ─────────── Tab1：错误日志 ─────────── -->
            <template v-if="activeTab === 'error'">
              <!-- 服务禁用：后端 app.error-log.enabled=false 时不会落任何新日志，必须明确告知 -->
              <a-alert
                v-if="errorStats.enabled === false"
                type="warning"
                show-icon
                class="block-alert"
                message="错误日志服务未启用"
                description="后端 app.error-log.enabled=false，不会写入新的错误日志；下方为历史文件中的存量数据。"
              />

              <!-- 统计卡：数据全部来自 /statistics（含 level 分布 / 趋势 / 同错聚合 Top N） -->
              <div
                v-permission="'log:error-report:stats'"
                class="stat-row"
              >
                <a-row :gutter="12">
                  <a-col :span="6">
                    <a-card
                      size="small"
                      :bordered="false"
                      class="stat-card"
                    >
                      <a-statistic
                        title="今日后端异常"
                        :value="0"
                        :formatter="() => fmtCount(errorStats.todayEntryCount)"
                      />
                      <div class="stat-detail">
                        文件占用 {{ fmtBytes(errorStats.todayFileSize) }}
                      </div>
                    </a-card>
                  </a-col>
                  <a-col :span="6">
                    <a-card
                      size="small"
                      :bordered="false"
                      class="stat-card"
                    >
                      <a-statistic
                        title="今日前端上报"
                        :value="0"
                        :value-style="{ color: '#2f6bff' }"
                        :formatter="() => fmtCount(errorStats.reportsTodayEntryCount)"
                      />
                      <div class="stat-detail">
                        文件占用 {{ fmtBytes(errorStats.reportsTodayFileSize) }}
                      </div>
                    </a-card>
                  </a-col>
                  <a-col :span="6">
                    <a-card
                      size="small"
                      :bordered="false"
                      class="stat-card"
                    >
                      <a-statistic
                        title="内存缓冲"
                        :value="0"
                        :formatter="() => fmtCount(errorStats.inMemoryCount)"
                      />
                      <div class="stat-detail">
                        上限 200 条（供「最近」快速返回）
                      </div>
                    </a-card>
                  </a-col>
                  <a-col :span="6">
                    <a-card
                      size="small"
                      :bordered="false"
                      class="stat-card"
                    >
                      <a-statistic
                        title="写入失败次数"
                        :value="0"
                        :value-style="{ color: Number(errorStats.writeErrorCount) > 0 ? '#b3262b' : undefined }"
                        :formatter="() => fmtCount(errorStats.writeErrorCount)"
                      />
                      <div class="stat-detail">
                        大于 0 表示落盘失败，需排查磁盘/权限
                      </div>
                    </a-card>
                  </a-col>
                </a-row>
                <div class="metric-note">
                  异常目录：{{ errorStats.logDirectory || '-' }} ｜ 上报目录：{{ errorStats.reportsDirectory || '-' }}
                </div>
                <!-- level 分布：服务端统计（近 N 天），不再按当前加载结果本地统计 -->
                <div class="metric-note">
                  级别分布（近 {{ errorStats.trendDays || 7 }} 天，服务端统计）：
                  <template v-if="errorLevelEntries.length">
                    <a-tag
                      v-for="item in errorLevelEntries"
                      :key="item.level"
                      :color="LEVEL_COLOR[item.level] || 'default'"
                    >
                      {{ item.level }} {{ item.count }}
                    </a-tag>
                  </template>
                  <span v-else>无数据</span>
                </div>
                <!-- 按天趋势：后端已补齐无数据日期（total=0），前端直接顺序渲染 -->
                <div class="metric-note">
                  按天趋势：
                  <template v-if="errorTrend.length">
                    <span
                      v-for="point in errorTrend"
                      :key="point.date"
                      class="trend-chip"
                      :title="`${point.date} 共 ${point.total} 条`"
                    >
                      {{ point.date.slice(5) }} <b>{{ point.total }}</b>
                    </span>
                  </template>
                  <span v-else>无数据</span>
                  <span
                    v-if="errorStats.aggregation?.truncated"
                    class="note-tail"
                  >（已达后端扫描上限，统计值为下限）</span>
                </div>
                <!-- 同错聚合 Top N：同一指纹只列一条代表 + 出现次数 + 首末时间 -->
                <div
                  v-if="errorTopList.length"
                  class="top-errors"
                >
                  <div class="expand-label">
                    同错聚合 Top {{ errorTopList.length }}（同指纹只列一条代表，已去重）
                  </div>
                  <ArVxeTable
                    size="small"
                    :columns="topErrorColumns"
                    :data-source="errorTopList"
                    :pagination="false"
                    :scroll="{ x: 'max-content', y: 200 }"
                    row-key="fingerprint"
                  >
                    <template #bodyCell="{ column, record }">
                      <template v-if="column.key === 'count'">
                        <a-tag color="error">
                          {{ record.count }}
                        </a-tag>
                      </template>
                      <template v-else-if="column.key === 'level'">
                        <a-tag :color="LEVEL_COLOR[String(record.level || '').toUpperCase()] || 'default'">
                          {{ record.level || '-' }}
                        </a-tag>
                      </template>
                      <template v-else-if="column.key === 'source'">
                        {{ sourceText(record.source) }}
                      </template>
                      <template v-else-if="column.key === 'lastTime'">
                        {{ fmtDateTime(record.lastTime) }}
                      </template>
                      <template v-else-if="column.key === 'message'">
                        <span class="msg-cell">{{ record.message || '-' }}</span>
                      </template>
                    </template>
                  </ArVxeTable>
                  <div class="metric-note">
                    指纹口径：{{ errorStats.aggregation?.fingerprintRule || 'type + 归一化 message + 栈首帧' }}
                    <span class="note-tail">（聚合只作用于本视图；原始 JSONL 仍逐条可查）</span>
                  </div>
                </div>
              </div>

              <a-alert
                v-if="errorListError"
                type="error"
                show-icon
                class="block-alert"
                :message="errorListError"
              />

              <div class="table-area">
                <ArVxeTable
                  size="small"
                  :columns="errorColumns"
                  :data-source="errorPagedRows"
                  :loading="loading"
                  :pagination="false"
                  :locale="{ emptyText: errorEmptyText }"
                  row-key="id"
                 :scroll="{ x: 'max-content' }">
                  <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'timestamp'">
                      {{ fmtDateTime(record.timestamp) }}
                    </template>
                    <template v-else-if="column.key === 'level'">
                      <a-tag :color="LEVEL_COLOR[String(record.level || '').toUpperCase()] || 'default'">
                        {{ record.level || '-' }}
                      </a-tag>
                    </template>
                    <template v-else-if="column.key === 'source'">
                      <a-tag :color="SOURCE_COLOR[String(record.source || '').toLowerCase()] || 'default'">
                        {{ sourceText(record.source) }}
                      </a-tag>
                    </template>
                    <template v-else-if="column.key === 'message'">
                      <span class="msg-cell">{{ record.message || '-' }}</span>
                    </template>
                  </template>

                  <!-- 展开行：堆栈 / 上下文 / 请求信息（外部上报已由服务端匿名剥离） -->
                  <template #expandedRowRender="{ record }">
                    <div class="expand-box">
                      <div class="expand-meta">
                        <span>类型：{{ record.type || '-' }}</span>
                        <span>URL：{{ record.url || '-' }}</span>
                        <span>IP：{{ record.ip || '（未记录）' }}</span>
                        <span>用户ID：{{ record.userId ?? '（未记录）' }}</span>
                        <span>租户ID：{{ record.tenantId ?? '（未记录）' }}</span>
                      </div>
                      <div
                        v-if="String(record.source || '').toLowerCase() === 'frontend'"
                        class="expand-anon"
                      >
                        外部上报由服务端强制匿名：不携带 userId / tenantId / IP。
                      </div>
                      <div class="expand-label">堆栈跟踪</div>
                      <pre class="expand-pre">{{ record.stackTrace || '无堆栈信息' }}</pre>
                      <div class="expand-label">附加上下文</div>
                      <pre class="expand-pre">{{ prettyJson(record.context) }}</pre>
                      <div
                        v-if="record.userAgent"
                        class="expand-anon"
                      >
                        User-Agent：{{ record.userAgent }}
                      </div>
                    </div>
                  </template>
                </ArVxeTable>
              </div>
            </template>

            <!-- ─────────── Tab2：结构化日志 ─────────── -->
            <template v-else>
              <!-- 扫描目录失败：后端 /stats 带回 error 字段，明确展示而非白屏 -->
              <a-alert
                v-if="structuredStats.error"
                type="error"
                show-icon
                class="block-alert"
                message="结构化日志目录扫描失败"
                :description="structuredStats.error"
              />
              <!-- 目录不存在：JSONL 尚未生成 / app.log.root 未配置 —— 这是真实空态，须显式提示 -->
              <a-alert
                v-else-if="structuredStats.exists === false"
                type="warning"
                show-icon
                class="block-alert"
                message="结构化日志目录不存在"
                :description="`后端读取目录：${structuredStats.directory || '-'}（由 app.log.root / app.log.structured.dir 配置决定）。目录尚未生成时不会产生结构化日志。`"
              />
              <div
                v-else
                v-permission="'log:structured:stats'"
                class="metric-note"
              >
                日志目录：{{ structuredStats.directory || structuredLogDirectory || '-' }}
                ｜ 文件 {{ (structuredStats.files || []).length }} 个
                ｜ 总大小 {{ fmtBytes(structuredStats.totalSizeBytes) }}
                <span class="note-tail">（统计接口：/api/system/log/structured/stats）</span>
              </div>

              <a-alert
                v-if="structuredListError"
                type="error"
                show-icon
                class="block-alert"
                :message="structuredListError"
              />

              <div class="table-area">
                <ArVxeTable
                  size="small"
                  :columns="structuredColumns"
                  :data-source="structuredRows"
                  :loading="loading"
                  :pagination="false"
                  :locale="{ emptyText: structuredEmptyText }"
                  :row-key="structuredRowKey"
                 :scroll="{ x: 'max-content' }">
                  <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'timestamp'">
                      {{ fmtDateTime(record.timestamp) }}
                    </template>
                    <template v-else-if="column.key === 'level'">
                      <a-tag :color="LEVEL_COLOR[String(record.level || '').toUpperCase()] || 'default'">
                        {{ record.level || '-' }}
                      </a-tag>
                    </template>
                    <template v-else-if="column.key === 'message'">
                      <span class="msg-cell">{{ record.message || record?.error?.message || '-' }}</span>
                    </template>
                    <template v-else-if="column.key === 'logger'">
                      <span class="logger-cell">{{ record.logger || '-' }}</span>
                    </template>
                  </template>

                  <!-- 展开行：结构化条目字段不固定，原样展示 JSON，避免漏字段 -->
                  <template #expandedRowRender="{ record }">
                    <pre class="expand-pre">{{ prettyJson(record) }}</pre>
                  </template>
                </ArVxeTable>
              </div>
            </template>
          </div>
        </template>

        <!-- ═══ 底部：经典分页（两个 Tab 均为服务端分页；/recent 兜底模式为本地切片） ═══ -->
        <template #table-footer>
          <StandardPagination
            variant="classic"
            :current="pagination.current"
            :page-size="pagination.pageSize"
            :total="footerTotal"
            :page-size-options="[20, 50, 100]"
            @change="handlePageChange"
          />
        </template>
      </CategoryListLayout>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { ref, reactive, computed, onMounted } from 'vue'
import { message } from 'ant-design-vue'
import dayjs from 'dayjs'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import CategoryListLayout from '@/components/CategoryListLayout/CategoryListLayout.vue'
import StandardPagination from '@/components/Pagination/Pagination.vue'
import { useUserStore } from '@/stores/user'
import {
  errorReportApi,
  structuredLogApi,
  type ErrorLogEntry,
  type ErrorStatistics,
  type StructuredLogEntry,
  type StructuredLogStats,
} from '@/api/errorReport'

defineOptions({ name: 'AdminMonitorLog' })

// ═══════════════════════════ 常量与字典 ═══════════════════════════

const TABS = [
  { key: 'error', label: '错误日志' },
  { key: 'structured', label: '结构化日志' },
]

/** 级别配色（错误/告警/致命 + 通用） */
const LEVEL_COLOR: Record<string, string> = {
  ERROR: 'error',
  FATAL: 'red',
  WARN: 'warning',
  WARNING: 'warning',
  INFO: 'blue',
  DEBUG: 'default',
}

/** 来源字典：与后端 ErrorLogEntry.source 写入值严格对齐（ErrorLogService） */
const SOURCE_COLOR: Record<string, string> = {
  backend: 'red',
  frontend: 'blue',
  scheduler: 'purple',
}
function sourceText(source?: string | null): string {
  if (!source) return '-'
  const s = String(source).toLowerCase()
  if (s === 'backend') return '后端异常'
  if (s === 'frontend') return '前端上报'
  if (s === 'scheduler') return '定时任务'
  return String(source)
}

const LEVEL_OPTIONS = [
  { label: 'ERROR', value: 'ERROR' },
  { label: 'WARN', value: 'WARN' },
  { label: 'FATAL', value: 'FATAL' },
]
const SOURCE_OPTIONS = [
  { label: '前后端异常（backend）', value: 'backend' },
  { label: '前端上报（frontend）', value: 'frontend' },
  { label: '定时任务（scheduler）', value: 'scheduler' },
]
/** 结构化日志级别：后端文档口径为 WARN / ERROR */
const STRUCTURED_LEVEL_OPTIONS = [
  { label: 'ERROR', value: 'ERROR' },
  { label: 'WARN', value: 'WARN' },
]

/** 错误日志列（无分页参数，列定义固定；展开行承载堆栈/上下文） */
const errorColumns = [
  { title: '时间', dataIndex: 'timestamp', key: 'timestamp', width: 170 },
  { title: '级别', dataIndex: 'level', key: 'level', width: 90 },
  { title: '来源', dataIndex: 'source', key: 'source', width: 110 },
  { title: '类型', dataIndex: 'type', key: 'type', width: 220, ellipsis: true },
  { title: '消息', dataIndex: 'message', key: 'message', ellipsis: true },
]

/** 同错聚合 Top N 列（后端 /statistics.topErrors；一行代表一个指纹） */
const topErrorColumns = [
  { title: '次数', dataIndex: 'count', key: 'count', width: 70 },
  { title: '级别', dataIndex: 'level', key: 'level', width: 80 },
  { title: '类型', dataIndex: 'type', key: 'type', width: 200, ellipsis: true },
  { title: '消息', dataIndex: 'message', key: 'message', ellipsis: true },
  { title: '来源', dataIndex: 'source', key: 'source', width: 90 },
  { title: '最近出现', dataIndex: 'lastTime', key: 'lastTime', width: 170 },
]

/** 结构化日志列（字段不固定，仅列出通用键；完整字段见展开行 JSON） */
const structuredColumns = [
  { title: '时间', dataIndex: 'timestamp', key: 'timestamp', width: 180 },
  { title: '级别', dataIndex: 'level', key: 'level', width: 90 },
  { title: 'Logger', dataIndex: 'logger', key: 'logger', width: 240, ellipsis: true },
  { title: '消息', dataIndex: 'message', key: 'message', ellipsis: true },
]

// ═══════════════════════════ 状态 ═══════════════════════════

const userStore = useUserStore()

const activeTab = ref<'error' | 'structured'>('error')
const loading = ref(false)
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

// 错误日志
const errorRows = ref<ErrorLogEntry[]>([])
const errorStats = ref<ErrorStatistics>({})
const errorListError = ref('')
/** 查询模式：query=按日期范围查后端；recent=内存最近 N 条（未选日期时） */
const errorQueryMode = ref<'query' | 'recent'>('query')
const errorForm = reactive({
  // 默认最近 7 天：/query 要求起止必填，给默认值保证开箱即有数据且走真实筛选路径
  dateRange: [dayjs().subtract(6, 'day').format('YYYY-MM-DD'), dayjs().format('YYYY-MM-DD')] as [string, string] | undefined,
  level: undefined as string | undefined,
  source: undefined as string | undefined,
  keyword: '',
})

// 结构化日志
const structuredRows = ref<StructuredLogEntry[]>([])
const structuredStats = ref<StructuredLogStats>({})
const structuredLogDirectory = ref('')
const structuredListError = ref('')
const structuredForm = reactive({
  // 默认近 7 天（含今日共 7 天，与「近 7 天」文案一致）：不带日期会全表扫
  dateRange: [dayjs().subtract(6, 'day').format('YYYY-MM-DD'), dayjs().format('YYYY-MM-DD')] as [string, string] | undefined,
  level: undefined as string | undefined,
  logger: '',
  keyword: '',
})

// ═══════════════════════════ 权限 ═══════════════════════════

/** 权限判定：超管 `*` 通配，或命中具体权限码（与 directives/permission.ts 同口径） */
function hasPerm(code: string): boolean {
  const perms = userStore.permissions || []
  return perms.includes('*') || perms.includes(code)
}

// ═══════════════════════════ 错误日志：计算与加载 ═══════════════════════════

/**
 * 服务端查询模式（query）：后端已按 level/source/keyword 过滤并分页，前端不再二次过滤/切片。
 * 兜底模式（recent，未选完整日期）：/recent 不支持任何筛选、也不分页 ——
 * 故该模式下 level/source/keyword 在前端本地过滤、并按分页切片（页面已注明）。
 */
function isErrorServerPaged(): boolean {
  return errorQueryMode.value === 'query'
}

/** 仅「最近 N 条」兜底模式需要前端本地过滤；query 模式原样返回服务端结果 */
const filteredErrorRows = computed(() => {
  if (isErrorServerPaged()) return errorRows.value
  const kw = errorForm.keyword.trim().toLowerCase()
  return errorRows.value.filter((r) => {
    if (errorForm.level && String(r.level || '').toUpperCase() !== errorForm.level) return false
    if (errorForm.source && String(r.source || '').toLowerCase() !== errorForm.source) return false
    if (kw) {
      const haystack = [r.message, r.type, r.stackTrace, r.url]
        .map((v) => String(v || ''))
        .join('\n')
        .toLowerCase()
      if (!haystack.includes(kw)) return false
    }
    return true
  })
})

/** query 模式：服务端已切片，直接用；recent 模式：前端本地切片 */
const errorPagedRows = computed(() => {
  if (isErrorServerPaged()) return errorRows.value
  const start = (pagination.current - 1) * pagination.pageSize
  return filteredErrorRows.value.slice(start, start + pagination.pageSize)
})

/** 级别分布：直接取 /statistics 的服务端统计（近 N 天），不再按当前加载结果本地统计 */
const errorLevelEntries = computed(() => {
  const dist = errorStats.value.levelDistribution || {}
  return Object.entries(dist).map(([level, count]) => ({ level, count: Number(count) || 0 }))
})

/** 近 N 天按天趋势（后端已补无数据日期，直接渲染） */
const errorTrend = computed(() => errorStats.value.trend || [])

/** 同错聚合 Top N（同指纹只一条代表） */
const errorTopList = computed(() => errorStats.value.topErrors || [])

/** 底部总数：query 模式取服务端 total；recent 模式取本地过滤后条数 */
const footerTotal = computed(() => {
  if (activeTab.value !== 'error') return pagination.total
  return isErrorServerPaged() ? pagination.total : filteredErrorRows.value.length
})

const errorEmptyText = computed(() => {
  if (errorListError.value) return '加载失败，请查看上方错误提示'
  if (errorQueryMode.value === 'recent') return '内存缓冲暂无错误记录（后端重启后缓冲清空，历史请选择日期范围查询）'
  return '所选时间范围内暂无错误日志'
})

async function loadErrorStats() {
  if (!hasPerm('log:error-report:stats')) {
    errorStats.value = {}
    return
  }
  try {
    const res = await errorReportApi.getStatistics()
    errorStats.value = (res && typeof res === 'object' ? res : {}) as ErrorStatistics
  } catch (error: any) {
    console.error('[系统日志] 错误统计加载失败', error)
    errorStats.value = {}
  }
}

async function loadErrorList() {
  loading.value = true
  errorListError.value = ''
  try {
    const [start, end] = errorForm.dateRange || []
    if (start && end) {
      errorQueryMode.value = 'query'
      // 关键字 / 分页全部交给服务端：后端按 message/type/stackTrace 过滤并返回 total
      const res = await errorReportApi.query({
        startDate: start,
        endDate: end,
        level: errorForm.level,
        source: errorForm.source,
        keyword: errorForm.keyword.trim() || undefined,
        page: pagination.current,
        pageSize: pagination.pageSize,
      })
      errorRows.value = Array.isArray(res?.records) ? res.records : []
      pagination.total = Number(res?.total) || 0
    } else {
      // 未选完整日期 → 退回内存缓冲「最近 N 条」（后端 /recent 只接受 limit，不支持筛选/分页）
      errorQueryMode.value = 'recent'
      const res = await errorReportApi.getRecent(200)
      errorRows.value = Array.isArray(res) ? res : []
    }
  } catch (error: any) {
    console.error('[系统日志] 错误日志加载失败', error)
    errorListError.value = error?.message || '错误日志加载失败'
    message.error(errorListError.value)
    errorRows.value = []
    pagination.total = 0
  } finally {
    loading.value = false
  }
}

// ═══════════════════════════ 结构化日志：加载 ═══════════════════════════

const structuredEmptyText = computed(() => {
  if (structuredListError.value) return '加载失败，请查看上方错误提示'
  if (structuredStats.value.exists === false) return '结构化日志目录不存在，暂无数据'
  return '所选条件下暂无结构化日志'
})

function structuredRowKey(record: StructuredLogEntry, index: number): string {
  // 结构化条目无主键：用时间戳 + 序号构造稳定行键，避免 row-key 重复告警
  return `${record?.timestamp || 'row'}-${index}`
}

async function loadStructuredStats() {
  if (!hasPerm('log:structured:stats')) {
    structuredStats.value = {}
    return
  }
  try {
    const res = await structuredLogApi.getStats()
    structuredStats.value = (res && typeof res === 'object' ? res : {}) as StructuredLogStats
  } catch (error: any) {
    console.error('[系统日志] 结构化日志统计加载失败', error)
    structuredStats.value = {}
  }
}

async function loadStructuredList() {
  loading.value = true
  structuredListError.value = ''
  try {
    const [start, end] = structuredForm.dateRange || []
    const res = await structuredLogApi.query({
      startDate: start || undefined,
      endDate: end || undefined,
      level: structuredForm.level,
      logger: structuredForm.logger || undefined,
      keyword: structuredForm.keyword || undefined,
      page: pagination.current,
      pageSize: pagination.pageSize,
    })
    structuredRows.value = Array.isArray(res?.records) ? res.records : []
    pagination.total = Number(res?.total) || 0
    structuredLogDirectory.value = res?.logDirectory || ''
  } catch (error: any) {
    console.error('[系统日志] 结构化日志加载失败', error)
    structuredListError.value = error?.message || '结构化日志加载失败'
    message.error(structuredListError.value)
    structuredRows.value = []
    pagination.total = 0
  } finally {
    loading.value = false
  }
}

// ═══════════════════════════ 事件 ═══════════════════════════

function handleSearch() {
  if (activeTab.value === 'error') {
    const [start, end] = errorForm.dateRange || []
    if ((start && !end) || (!start && end)) {
      message.warning('请同时选择开始日期与结束日期（未选完整时将退回「最近错误」）')
    }
    pagination.current = 1
    loadErrorList()
    return
  }
  pagination.current = 1
  loadStructuredList()
}

function handleReset() {
  if (activeTab.value === 'error') {
    errorForm.dateRange = [dayjs().subtract(6, 'day').format('YYYY-MM-DD'), dayjs().format('YYYY-MM-DD')]
    errorForm.level = undefined
    errorForm.source = undefined
    errorForm.keyword = ''
    pagination.current = 1
    loadErrorList()
    return
  }
  // 默认近 7 天（含今日共 7 天，与「近 7 天」文案一致）：不带日期会全表扫（重置后同样恢复默认，不能清空）
  structuredForm.dateRange = [dayjs().subtract(6, 'day').format('YYYY-MM-DD'), dayjs().format('YYYY-MM-DD')]
  structuredForm.level = undefined
  structuredForm.logger = ''
  structuredForm.keyword = ''
  pagination.current = 1
  loadStructuredList()
}

function handleRefresh() {
  if (activeTab.value === 'error') {
    loadErrorStats()
    loadErrorList()
    return
  }
  loadStructuredStats()
  loadStructuredList()
}

function handlePageChange(page: number, pageSize: number) {
  pagination.current = page
  pagination.pageSize = pageSize
  if (activeTab.value === 'structured') {
    loadStructuredList()
    return
  }
  // 错误日志：query 模式为服务端分页，翻页需重新请求；
  // recent 兜底模式仍是本地切片（computed 自动生效，无需请求）
  if (isErrorServerPaged()) loadErrorList()
}

/** 切 Tab：重置分页，首次进入目标 Tab 时按需加载 */
function handleTabChange(key: string) {
  const next = key === 'structured' ? 'structured' : 'error'
  if (next === activeTab.value) return
  activeTab.value = next
  pagination.current = 1
  if (next === 'error') {
    loadErrorStats()
    loadErrorList()
  } else {
    loadStructuredStats()
    loadStructuredList()
  }
}

// ═══════════════════════════ 展示辅助 ═══════════════════════════

function fmtDateTime(value?: string | number | null): string {
  if (value === null || value === undefined || value === '') return '-'
  const d = new Date(value)
  return Number.isNaN(d.getTime()) ? String(value) : dayjs(d).format('YYYY-MM-DD HH:mm:ss')
}

/** 数值展示：null/undefined/'' 显示 '-'（-1 为后端读取失败哨兵值，如实展示） */
function fmtCount(value?: number | null): string {
  if (value === null || value === undefined) return '-'
  return String(value)
}

/** 字节格式化：-1 是后端「读取失败」哨兵，明确显示而非算成 0 */
function fmtBytes(value?: number | null): string {
  if (value === null || value === undefined) return '-'
  const n = Number(value)
  if (!Number.isFinite(n) || n < 0) return '读取失败'
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`
  return `${(n / 1024 / 1024).toFixed(2)} MB`
}

function prettyJson(val: any): string {
  if (val === null || val === undefined || val === '') return '无数据'
  if (typeof val !== 'string') {
    try {
      return JSON.stringify(val, null, 2)
    } catch {
      return String(val)
    }
  }
  try {
    return JSON.stringify(JSON.parse(val), null, 2)
  } catch {
    return val
  }
}

function handleError(error: Error) {
  console.error('[系统日志] 页面错误', error)
  message.error(`页面错误: ${error.message}`)
}

// ═══════════════════════════ 初始化 ═══════════════════════════

onMounted(() => {
  loadErrorStats()
  loadErrorList()
})
</script>

<style scoped>
/* ═══ 查询区：横向 flex（禁止纵向单列） ═══ */
.search-area { padding: 8px 16px; background: var(--surface); border-bottom: 1px solid var(--border-subtle); flex-shrink: 0; }
.search-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.search-label { font-size: 13px; color: var(--text-2); white-space: nowrap; }

/* ⚠️ 必须是 flex 纵向容器：内容超出时整体滚动，表格区独占剩余空间 */
.monitor-body { flex: 1; min-height: 0; overflow: auto; display: flex; flex-direction: column; padding: 12px 16px 0; }

/* 统计卡固定高度，不参与表格伸缩；卡片与告警之间留间距 */
.stat-row { flex-shrink: 0; margin-bottom: 8px; }
.stat-card { background: var(--surface-sunken); }
.stat-detail { margin-top: 6px; font-size: 12px; color: var(--text-3); }

.block-alert { margin-bottom: 8px; flex-shrink: 0; }
.metric-note { margin: 6px 0 10px; font-size: 12px; color: var(--text-3); line-height: 1.7; flex-shrink: 0; }
.note-tail { color: var(--text-4); }

/* 按天趋势：紧凑 chip 横排，日期 + 当日条数 */
.trend-chip {
  display: inline-block;
  margin: 0 6px 4px 0;
  padding: 1px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-sunken);
  color: var(--text-2);
}
.trend-chip b { color: var(--danger-600); }

/* 同错聚合 Top N：表格限高滚动，避免把统计区撑得过长
 * 表格已迁到 vxe-table（ArVxeTable），同时保留 a-table 回退分支的规则 */
.top-errors { margin-top: 4px; }
.top-errors :deep(:is(.ant-table, .vxe-table)) { font-size: 12px; }

/* 表格区：给定最小高度，避免空态时塌陷 */
.table-area { flex: 1; min-height: 320px; overflow: hidden; }

.msg-cell { word-break: break-all; }
.logger-cell { font-size: 12px; color: var(--text-2); word-break: break-all; }

/* 展开行（堆栈 / 上下文 / 原始 JSON） */
.expand-box { padding: 4px 8px; }
.expand-meta { display: flex; flex-wrap: wrap; gap: 16px; font-size: 12px; color: var(--text-2); margin-bottom: 6px; }
.expand-anon { font-size: 12px; color: var(--text-3); margin: 4px 0; }
.expand-label { font-size: 12px; color: var(--text-1); font-weight: 600; margin: 6px 0 4px; }
.expand-pre {
  margin: 0;
  max-height: 280px;
  overflow: auto;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
  padding: 10px;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
}

:deep(.ant-statistic-title) { font-size: 12px; }
:deep(.ant-statistic-content) { font-size: 18px; }
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) { height: 28px; line-height: 28px; }
</style>
