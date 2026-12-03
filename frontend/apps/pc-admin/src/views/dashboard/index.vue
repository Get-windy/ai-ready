<template>
  <div class="dashboard-page">
    <div class="dashboard-main">
      <!-- 左侧主内容区 -->
      <div class="left-col">
        <!-- 实时数据：收入 / 支出 / 毛利 / 纯利属经营财务数据，仅财务权限可见 -->
        <div
          v-if="canViewFinancials"
          class="dash-section realtime-section"
        >
          <div class="section-header">
            <h2 class="section-title">
              <span class="title-bar" /> 实时数据
            </h2>
            <span class="section-hint">收入＝已完成出库－已审核退货（净额）；支出＝营业成本（净额）＋费用（含营业外支出）；毛利＝收入－成本；纯利＝毛利－费用＋营业外收入</span>
          </div>
          <a-row
            :gutter="24"
            class="realtime-cards"
          >
            <a-col
              :xs="24"
              :sm="12"
              :lg="6"
            >
              <div class="realtime-card">
                <div class="rt-label">
                  本月收入
                </div>
                <div class="rt-value rt-income">
                  {{ formatMoneyOrDash(realtime.monthlyIncome) }}
                </div>
                <div class="rt-today">
                  今日{{ formatMoneyOrDash(realtime.todayIncome) }}
                </div>
              </div>
            </a-col>
            <a-col
              :xs="24"
              :sm="12"
              :lg="6"
            >
              <div class="realtime-card">
                <div class="rt-label">
                  本月支出
                </div>
                <div class="rt-value rt-expense">
                  {{ formatMoneyOrDash(realtime.monthlyExpense) }}
                </div>
                <div class="rt-today">
                  今日{{ formatMoneyOrDash(realtime.todayExpense) }}
                </div>
                <div class="rt-sub">
                  成本{{ formatMoneyOrDash(realtime.monthlyCost) }} · 费用{{ formatMoneyOrDash(realtime.monthlyFee) }}
                </div>
              </div>
            </a-col>
            <a-col
              :xs="24"
              :sm="12"
              :lg="6"
            >
              <div class="realtime-card">
                <div class="rt-label">
                  本月毛利
                </div>
                <div
                  class="rt-value"
                  :class="(realtime.monthlyGrossProfit ?? 0) >= 0 ? 'rt-income' : 'rt-expense'"
                >
                  {{ formatMoneyOrDash(realtime.monthlyGrossProfit) }}
                </div>
                <div class="rt-today">
                  今日{{ formatMoneyOrDash(realtime.todayGrossProfit) }}
                </div>
                <div class="rt-sub">
                  收入－成本
                </div>
              </div>
            </a-col>
            <a-col
              :xs="24"
              :sm="12"
              :lg="6"
            >
              <div class="realtime-card">
                <div class="rt-label">
                  本月纯利
                </div>
                <div
                  class="rt-value"
                  :class="(realtime.monthlyNetProfit ?? 0) >= 0 ? 'rt-income' : 'rt-expense'"
                >
                  {{ formatMoneyOrDash(realtime.monthlyNetProfit) }}
                </div>
                <div class="rt-today">
                  今日{{ formatMoneyOrDash(realtime.todayNetProfit) }}
                </div>
                <div class="rt-sub">
                  毛利－费用＋营业外收支
                </div>
              </div>
            </a-col>
          </a-row>
        </div>

        <!-- 业绩概览 -->
        <div class="dash-section overview-section">
          <div class="section-header">
            <div class="section-title-wrap">
              <h2 class="section-title">
                <span class="title-bar" /> 业绩概览
              </h2>
              <span class="section-hint">本月默认统计1号到当前日期的数据</span>
            </div>
            <div
              v-if="canViewFinancials"
              class="section-actions"
            >
              <a-select
                v-model:value="periodType"
                size="small"
                style="width: 100px"
                @change="handlePeriodChange"
              >
                <a-select-option value="month">
                  本月
                </a-select-option>
                <a-select-option value="week">
                  本周
                </a-select-option>
                <a-select-option value="quarter">
                  本季度
                </a-select-option>
              </a-select>
            </div>
          </div>

          <!-- KPI 卡片横向滚动 -->
          <div class="kpi-scroll-wrapper">
            <button
              v-if="kpiScrollable"
              class="kpi-arrow kpi-arrow-left"
              aria-label="向左滚动指标卡"
              @click="scrollKpi(-1)"
            >
              <LeftOutlined />
            </button>
            <div
              ref="kpiScrollRef"
              class="kpi-scroll"
              @scroll="onKpiScroll"
            >
              <div
                v-for="ind in visibleIndicators"
                :key="ind.id"
                class="kpi-card"
              >
                <div class="kpi-header">
                  <span class="kpi-label">{{ ind.label }}</span>
                  <span
                    v-if="ind.id === 'visit_count'"
                    class="kpi-rate"
                  >0%</span>
                </div>
                <div
                  class="kpi-value"
                  :style="{ color: ind.color }"
                >
                  {{ ind.prefix || '' }}{{ formatKpiValue(ind) }}
                </div>
                <div class="kpi-unit">
                  {{ ind.unit || '' }}
                </div>
              </div>
            </div>
            <button
              v-if="kpiScrollable"
              class="kpi-arrow kpi-arrow-right"
              aria-label="向右滚动指标卡"
              @click="scrollKpi(1)"
            >
              <RightOutlined />
            </button>
          </div>

          <!-- 趋势图：销售额 / 采购额 / 毛利曲线同属经营数据 -->
          <div
            v-if="canViewFinancials"
            ref="trendChartRef"
            class="trend-chart"
          />
        </div>

        <!-- 排行榜：三个榜都是全租户销售额汇总，同样按经营数据权限控制 -->
        <a-row
          v-if="canViewFinancials"
          :gutter="4"
          class="rank-row"
        >
          <a-col
            :xs="24"
            :md="8"
          >
            <div class="dash-section rank-section">
              <div class="section-header">
                <h2 class="section-title">
                  <span class="title-bar" /> 本月客户销售排行
                </h2>
                <a class="detail-link">详情 &gt;</a>
              </div>
              <table class="rank-table">
                <thead>
                  <tr>
                    <th style="width:50px">
                      排名
                    </th><th>客户名称</th><th style="width:100px">
                      销售金额
                    </th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="(r, i) in customerRanking"
                    :key="i"
                  >
                    <td>{{ i + 1 }}</td>
                    <td>{{ r.name }}</td>
                    <td class="rank-amount">
                      {{ formatMoney(r.amount) }}
                    </td>
                  </tr>
                  <tr v-if="customerRanking.length === 0">
                    <td
                      colspan="3"
                      class="empty-text"
                    >
                      暂无数据
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </a-col>
          <a-col
            :xs="24"
            :md="8"
          >
            <div class="dash-section rank-section">
              <div class="section-header">
                <h2 class="section-title">
                  <span class="title-bar" /> 本月商品销售排行
                </h2>
                <a class="detail-link">详情 &gt;</a>
              </div>
              <table class="rank-table">
                <thead>
                  <tr>
                    <th style="width:50px">
                      排名
                    </th><th>商品名称</th><th style="width:100px">
                      销售金额
                    </th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="(r, i) in productRanking"
                    :key="i"
                  >
                    <td>{{ i + 1 }}</td>
                    <td>{{ r.name }}</td>
                    <td class="rank-amount">
                      {{ formatMoney(r.amount) }}
                    </td>
                  </tr>
                  <tr v-if="productRanking.length === 0">
                    <td
                      colspan="3"
                      class="empty-text"
                    >
                      暂无数据
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </a-col>
          <a-col
            :xs="24"
            :md="8"
          >
            <div class="dash-section rank-section">
              <div class="section-header">
                <h2 class="section-title">
                  <span class="title-bar" /> 本月员工业绩排行
                </h2>
              </div>
              <table class="rank-table">
                <thead>
                  <tr>
                    <th style="width:50px">
                      排名
                    </th><th>业务员</th><th style="width:100px">
                      销售金额
                    </th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="(r, i) in employeeRanking"
                    :key="String(r.id ?? i)"
                  >
                    <td>{{ i + 1 }}</td>
                    <td>{{ r.name || '—' }}</td>
                    <td class="rank-amount">
                      {{ formatMoney(r.amount) }}
                    </td>
                  </tr>
                  <tr v-if="employeeRanking.length === 0">
                    <td
                      colspan="3"
                      class="empty-text"
                    >
                      暂无数据
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </a-col>
        </a-row>
      </div>

      <!-- 右侧栏：公告 + 广告 -->
      <div class="right-col">
        <div class="dash-section notice-section">
          <div class="section-header">
            <h2 class="section-title">
              <span class="title-bar" /> 公告
            </h2>
          </div>
          <div class="notice-list">
            <div
              v-for="n in notices.slice(0, 5)"
              :key="n.id"
              class="notice-item"
            >
              <span class="notice-title">{{ n.title }}</span>
              <span class="notice-date">{{ n.date }}</span>
            </div>
            <div
              v-if="notices.length === 0"
              class="empty-text"
            >
              暂无公告
            </div>
          </div>
        </div>

        <!-- 客户会话：买家/人工/AI 同一窗口，点击进入工作台 -->
        <div
          v-if="canViewChat"
          class="dash-section chat-section"
        >
          <div class="section-header">
            <h2 class="section-title">
              <span class="title-bar" /> 客户会话
              <a-badge
                v-if="chatUnread > 0"
                :count="chatUnread"
                :overflow-count="99"
                class="chat-badge"
              />
            </h2>
            <a
              class="chat-link"
              @click="goChat()"
            >查看全部</a>
          </div>
          <div
            v-if="chatError"
            class="empty-text"
          >
            {{ chatError }}
          </div>
          <div
            v-for="c in chatConversations"
            :key="c.id"
            class="chat-item"
            role="button"
            tabindex="0"
            :aria-label="`打开与 ${c.buyerName || '买家'} 的会话`"
            @click="goChat(c.id)"
            @keydown.enter.prevent="goChat(c.id)"
            @keydown.space.prevent="goChat(c.id)"
          >
            <div class="chat-item__head">
              <span class="chat-item__name">{{ c.buyerName || '买家' }}</span>
              <span class="chat-item__time">{{ formatChatTime(c.lastMessageAt) }}</span>
            </div>
            <div class="chat-item__preview">
              {{ c.lastMessagePreview || '（暂无消息）' }}
              <a-badge
                v-if="c.staffUnread"
                :count="c.staffUnread"
              />
            </div>
          </div>
          <div
            v-if="!chatError && chatConversations.length === 0"
            class="empty-text"
          >
            暂无客户咨询
          </div>
        </div>

        <div class="ad-banner">
          <div class="ad-placeholder">
            聚合在线支付<br>抄底费率
          </div>
        </div>
      </div>
    </div>

    <!-- 指标自定义弹窗 -->
    <a-modal
      v-model:open="customModalVisible"
      title="自定义显示指标"
      :footer="null"
      width="500px"
    >
      <p class="custom-tip">
        勾选需要在工作台显示的指标（至少保留1个）
      </p>
      <div class="custom-indicator-list">
        <a-checkbox
          v-for="ind in availableIndicators"
          :key="ind.id"
          :checked="customSelectedIds.includes(ind.id)"
          class="custom-item"
          @change="onCustomToggle(ind.id)"
        >
          <component
            :is="ind.icon"
            :style="{ color: ind.color, marginRight: 6 }"
          />
          {{ ind.label }}
        </a-checkbox>
      </div>
      <div class="custom-actions">
        <a-button @click="handleResetIndicators">
          恢复默认
        </a-button>
        <a-button
          type="primary"
          @click="handleSaveCustom"
        >
          确定
        </a-button>
      </div>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount, nextTick, watch } from 'vue'
import { useRouter } from 'vue-router'
import { LeftOutlined, RightOutlined } from '@ant-design/icons-vue'
import { useUserStore } from '@/stores/user'
import { mallChatApi, type ChatConversation } from '@/api/mall-chat'
import { hasPermission } from '@/utils/permission'
import { CHART_COLORS } from '@ai-ready/styles/chart-theme'
import {
  ALL_INDICATORS,
  getCurrentIndicators,
  getRoleDefaultIndicators,
  getCustomIndicators,
  saveCustomIndicators,
  clearCustomIndicators,
  hasCustomIndicators,
  mapUserTypeToRole,
  type KpiIndicator,
  type UserRole
} from '@/utils/dashboardIndicators'
import {
  dashboardApi,
  type TrendChartData,
  type DashboardStats,
  type RankingItem
} from '@/api/dashboard'

const userStore = useUserStore()

// ── 角色 ──────────────────────────────────────
const currentRole = computed<UserRole>(() => mapUserTypeToRole(userStore.userType))

/**
 * 经营 / 财务数据（收入、支出、毛利、纯利、趋势、排行）的查看权限。
 *
 * 工作台对所有登录用户开放，但用户类型（userType）不等于角色：实测 hc-ai01 的
 * userType=1，却被授予「销售员 + 客服专员」，此前被当成租户管理员，整块营业额与利润
 * 都显示了出来。是否可见只认权限码，不认 userType。
 */
const canViewFinancials = computed(() => hasPermission('finance:report:view'))

/**
 * 客户会话卡片的可见性。
 *
 * <p>此前这里无条件请求 `/erp/mall/chat/conversations`，没有该权限的账号（含未开通
 * 商城权益的租户）每次进工作台都会收到 403，并被错误上报系统记一条 Sentry 异常。
 * 卡片本身没有单独的数据源可选，因此按权限整块隐藏，不做「请求失败再提示」。</p>
 */
const canViewChat = computed(() => hasPermission('mall:chat:list'))

// ── 指标 ──────────────────────────────────────
const currentIndicators = ref<KpiIndicator[]>([])
const customModalVisible = ref(false)
const customSelectedIds = ref<string[]>([])

/** 当前用户实际可见的指标（角色默认集里可能含财务项，但无权限的一律剔除） */
const visibleIndicators = computed(() =>
  currentIndicators.value.filter(i => !i.permission || hasPermission(i.permission))
)

/** 自定义弹窗只列出当前用户有权限的指标 */
const availableIndicators = computed(() =>
  ALL_INDICATORS.filter(i => !i.permission || hasPermission(i.permission))
)

/** 当前用户有权限的指标 id（自定义配置里可能残留无权限项，需按它剔除） */
function allowedIndicatorIds(): string[] {
  return currentIndicators.value
    .filter(i => !i.permission || hasPermission(i.permission))
    .map(i => i.id)
}

/**
 * 计算当前可勾选的指标。
 *
 * 自定义指标存在 localStorage 里、会跨账号残留：财务人员保存过「本月收入」后，
 * 同一浏览器换销售员登录，若直接按自定义集合渲染，过滤掉无权限项就整条 KPI 为空。
 * 因此过滤后为空时回退到角色默认集。
 */
function resolveIndicatorSelection() {
  currentIndicators.value = getCurrentIndicators(currentRole.value)
  let allowed = allowedIndicatorIds()
  if (allowed.length === 0) {
    currentIndicators.value = getRoleDefaultIndicators(currentRole.value)
    allowed = allowedIndicatorIds()
  }
  const saved = (getCustomIndicators() || allowed).filter(id => allowed.includes(id))
  return { allowed, selected: saved.length > 0 ? saved : allowed }
}

function refreshIndicators() {
  customSelectedIds.value = resolveIndicatorSelection().selected
}

function openCustomModal() {
  customSelectedIds.value = resolveIndicatorSelection().selected
  customModalVisible.value = true
}

function onCustomToggle(id: string) {
  const idx = customSelectedIds.value.indexOf(id)
  if (idx >= 0) {
    if (customSelectedIds.value.length > 1) {
      customSelectedIds.value.splice(idx, 1)
    }
  } else {
    customSelectedIds.value.push(id)
  }
}

function handleSaveCustom() {
  saveCustomIndicators(customSelectedIds.value, currentRole.value)
  refreshIndicators()
  customModalVisible.value = false
}

function handleResetIndicators() {
  clearCustomIndicators()
  refreshIndicators()
  customModalVisible.value = false
}

// ── 实时数据 ─────────────────────────────────
/**
 * 六个数都来自 `/dashboard/stats`（口径见 backend `DashboardMapper`）。
 *
 * `null` 的语义是「本系统没有这个口径的数据源」⇒ 展示 `—`。
 * 改造前这里是**六个硬编码假数**（570185.94 / 33869.51 / 656103.03 / 27589.94 /
 * -85917.09 / 6279.57）写在一个 `if (statsRes.data)` 里 —— 而拦截器已解包、
 * `statsRes.data` 恒为 undefined，所以那段代码**从未执行**，卡片一直显示 0。
 * 两种错法都不该回来：既不要假数，也不要把"没有口径"显示成 0。
 */
const realtime = ref<{
  monthlyIncome: number | null
  todayIncome: number | null
  monthlyExpense: number | null
  todayExpense: number | null
  monthlyCost: number | null
  monthlyFee: number | null
  monthlyGrossProfit: number | null
  todayGrossProfit: number | null
  monthlyNetProfit: number | null
  todayNetProfit: number | null
}>({
  monthlyIncome: null,
  todayIncome: null,
  monthlyExpense: null,
  todayExpense: null,
  monthlyCost: null,
  monthlyFee: null,
  monthlyGrossProfit: null,
  todayGrossProfit: null,
  monthlyNetProfit: null,
  todayNetProfit: null
})

/**
 * KPI 指标条的原始数据源 —— 与 realtime 同一份响应。
 * `KpiIndicator.apiField`（monthlyIncome / salesAmount / customerCount / pendingShip …）
 * 直接就是 `/dashboard/stats` 的扁平键名，所以这里原样存、`formatKpiValue` 直接取。
 */
const kpiStats = ref<Record<string, unknown>>({})

// ── 排行 ─────────────────────────────────────
// 三个榜都来自 `/dashboard/rankings`（与 KPI 的销售额同源，保证能对上账）。
const customerRanking = ref<RankingItem[]>([])
const productRanking = ref<RankingItem[]>([])
const employeeRanking = ref<RankingItem[]>([])

// ── 公告 ──────────────────────────────────────
const notices = ref<{ id: number; title: string; date: string }[]>([
  { id: 1, title: '系统维护通知', date: '2026-02-09' },
  { id: 2, title: '关于短信服务调整的重要通知', date: '2025-05-29' },
  { id: 3, title: '售后服务升级公告', date: '2025-02-21' },
  { id: 4, title: '来肯企汇春节放假通知', date: '2025-01-22' },
  { id: 5, title: '发版公告', date: '2024-11-29' },
  { id: 6, title: '紧急通知：关于短信发送签名的通知', date: '2024-11-15' },
  { id: 7, title: '系统维护通知', date: '2024-03-25' },
  { id: 8, title: '系统维护通知', date: '2024-02-04' },
  { id: 9, title: '短信签名备案通知', date: '2024-01-04' }
])

// ── 客户会话（工作台右侧） ─────────────────────
const router = useRouter()
const chatConversations = ref<ChatConversation[]>([])
const chatUnread = ref(0)
const chatError = ref('')

async function loadChatOverview() {
  // 无权限时不发请求：既避免 403，也避免错误上报把「未开通」当成异常记录
  if (!canViewChat.value) {
    chatConversations.value = []
    chatUnread.value = 0
    chatError.value = ''
    return
  }
  try {
    const res = await mallChatApi.conversations({ pageNum: 1, pageSize: 6 })
    chatConversations.value = (res.data as any)?.records || []
    const cnt = await mallChatApi.unreadCount()
    chatUnread.value = Number(cnt.data?.unreadCount || 0)
    chatError.value = ''
  } catch (e: any) {
    // 未开通商城模块时如实提示，不伪造空会话
    chatConversations.value = []
    chatUnread.value = 0
    chatError.value = e?.response?.status === 403 ? '商城模块未开通或无权限' : '客户会话加载失败'
  }
}

function goChat(id?: string) {
  router.push({ path: '/mall/chat', query: id ? { id: String(id) } : {} })
}

function formatChatTime(raw?: string): string {
  if (!raw) return ''
  const s = String(raw).replace('T', ' ')
  const now = new Date()
  const ymd = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
  return s.startsWith(ymd) ? s.slice(11, 16) : s.slice(5, 10)
}

// ── KPI 滚动 ──────────────────────────────────
const kpiScrollRef = ref<HTMLElement>()
const kpiScrollable = ref(false)

function scrollKpi(dir: number) {
  const el = kpiScrollRef.value
  if (!el) return
  el.scrollBy({ left: dir * 280, behavior: 'smooth' })
}

function onKpiScroll() {
  const el = kpiScrollRef.value
  if (!el) return
  kpiScrollable.value = el.scrollWidth > el.clientWidth
}

// ── 趋势图 ────────────────────────────────────
const trendChartRef = ref<HTMLElement>()
let chartInstance: any = null
const periodType = ref('month')
let trendData: TrendChartData | null = null

// ── 格式化 ────────────────────────────────────
function formatMoney(n: number): string {
  if (n === 0) return '0'
  return n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

/**
 * 金额展示：`null`（本系统没有该口径）显示 `—`，真实的 0 显示 `0`。
 * 两者必须可区分 —— 把"没这个指标"画成 0，是另一种"装作有"。
 */
function formatMoneyOrDash(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : formatMoney(v)
}

/**
 * KPI 指标条的取值：字段缺失显示 `—`（改造前是 `return '0'`，
 * 于是 visitCount/newCustomer/tenantCount 等**没有数据源**的指标一律显示 0，
 * 看起来像"统计到了、结果是 0"）。
 */
function formatKpiValue(ind: KpiIndicator): string {
  const val = kpiStats.value[ind.apiField]
  if (val === null || val === undefined || val === '') return '—'
  if (typeof val === 'number') {
    if (ind.prefix === '¥') {
      return val.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    }
    return val.toLocaleString('zh-CN')
  }
  return String(val)
}

// ── 数据加载 ──────────────────────────────────
async function loadDashboardData() {
  // 实时数据：全部来自后端真实聚合（口径见 backend `DashboardMapper`）。
  // ⚠️ 响应拦截器**已经解包**（返回 data 本身），写 `statsRes.data` 恒为 undefined
  //    —— 改造前那六个硬编码假数就写在这个恒不执行的 if 里。
  //
  // KPI 聚合比其他卡片慢得多（10+ 条汇总查询）。这里给它单独 15s 超时并与
  // 趋势/排行并行：慢的那一块只影响自己的卡片，不再让整个工作台等 30s。
  const loadStats = async () => {
    try {
      // maxRetries: 0 —— 聚合接口本身很重，超时后重试只会把同一次慢查询放大成 3 份并发
      //（默认 GET 网络错误/超时会重试 2 次）。这里失败就按「—」降级，不再火上浇油。
      const stats = (await dashboardApi.getStats(undefined, { timeout: 15000, maxRetries: 0 })) as unknown as DashboardStats
      kpiStats.value = (stats || {}) as Record<string, unknown>
      realtime.value = {
        monthlyIncome: pickNum(stats?.monthlyIncome),
        todayIncome: pickNum(stats?.todayIncome),
        monthlyExpense: pickNum(stats?.monthlyExpense),
        todayExpense: pickNum(stats?.todayExpense),
        monthlyCost: pickNum(stats?.monthlyCost),
        // 费用 = 支出合计 − 营业成本（含期间费用、税金及附加、营业外支出、所得税）
        monthlyFee: numOrNull(stats?.monthlyExpense, stats?.monthlyCost),
        monthlyGrossProfit: pickNum(stats?.monthlyGrossProfit),
        todayGrossProfit: pickNum(stats?.todayGrossProfit),
        monthlyNetProfit: pickNum(stats?.monthlyNetProfit),
        todayNetProfit: pickNum(stats?.todayNetProfit)
      }
    } catch (e) {
      console.warn('[工作台] KPI 加载失败：卡片显示 `—`（不回填假数据、也不冒充 0）', e)
      kpiStats.value = {}
      realtime.value = {
        monthlyIncome: null,
        todayIncome: null,
        monthlyExpense: null,
        todayExpense: null,
        monthlyCost: null,
        monthlyFee: null,
        monthlyGrossProfit: null,
        todayGrossProfit: null,
        monthlyNetProfit: null,
        todayNetProfit: null
      }
    }
  }

  // 无财务权限时不请求趋势与排行：后端同样会返回空数据，这里省掉两次往返。
  const extras = canViewFinancials.value
    ? Promise.all([loadTrend(), loadRankings()])
    : Promise.resolve()

  await Promise.all([loadStats(), extras])
}

/** 后端缺该字段 = 本系统没有这个口径 ⇒ null（展示为 `—`），不是 0。 */
function pickNum(v: unknown): number | null {
  return typeof v === 'number' && Number.isFinite(v) ? v : null
}

/** 两个数都存在时相减，任一缺失即视为"没有该口径" ⇒ null。 */
function numOrNull(a: unknown, b: unknown): number | null {
  const x = pickNum(a)
  const y = pickNum(b)
  return x === null || y === null ? null : x - y
}

/** 「本月 / 本周 / 本季度」→ 天数（后端 /dashboard/trend?days=N）。 */
const PERIOD_DAYS: Record<string, number> = { week: 7, month: 30, quarter: 90 }

async function loadTrend() {
  try {
    const days = PERIOD_DAYS[periodType.value] ?? 30
    // 同上：拦截器已解包。改造前这里写的是 `res.data`（恒 undefined），
    // 而图表根本没用它 —— 日期轴在前端现造、数值全部 push(0)，是一条假图。
    trendData = ((await dashboardApi.getTrend({ days })) as unknown as TrendChartData) || null
  } catch (e) {
    console.warn('[工作台] 趋势数据加载失败', e)
    trendData = null
  }
  await nextTick()
  initChart()
}

async function loadRankings() {
  const load = async (type: 'product' | 'customer' | 'employee') => {
    try {
      const res = (await dashboardApi.getRankings({ type, range: 'month', limit: 10 })) as unknown as {
        items?: RankingItem[]
      }
      return Array.isArray(res?.items) ? res.items : []
    } catch (e) {
      console.warn(`[工作台] ${type} 排行加载失败`, e)
      return []
    }
  }
  const [products, customers, employees] = await Promise.all([
    load('product'),
    load('customer'),
    load('employee')
  ])
  productRanking.value = products
  customerRanking.value = customers
  employeeRanking.value = employees
}

async function initChart() {
  await nextTick()
  if (!trendChartRef.value) return

  try {
    const echartsModule: any = await import('echarts')
    const echartsInst = echartsModule.default || echartsModule
    if (!chartInstance) {
      chartInstance = echartsInst.init(trendChartRef.value)
    }

    // 日期轴与数值都来自后端（后端按 days 生成 categories）——
    // 前端不再自己造轴，否则轴与数据必然对不上。
    const categories: string[] = trendData?.categories ?? []
    const series = (trendData?.series ?? []).map((s) => ({
      name: s.name,
      type: 'line',
      smooth: true,
      symbol: 'circle',
      symbolSize: 4,
      data: s.data
    }))
    const tickInterval = categories.length > 10 ? Math.floor(categories.length / 8) : 0

    chartInstance.setOption({
      tooltip: { trigger: 'axis' },
      legend: series.length > 1 ? { data: series.map((s) => s.name), top: 0, textStyle: { fontSize: 11 } } : undefined,
      grid: { left: 40, right: 20, top: series.length > 1 ? 28 : 10, bottom: 30 },
      xAxis: {
        type: 'category',
        boundaryGap: false,
        data: categories,
        axisLine: { lineStyle: { color: CHART_COLORS.axis } },
        axisLabel: { color: CHART_COLORS.label, fontSize: 10, interval: tickInterval }
      },
      yAxis: {
        type: 'value',
        axisLine: { show: false },
        splitLine: { lineStyle: { type: 'dashed', color: CHART_COLORS.axis } },
        axisLabel: { color: CHART_COLORS.label, fontSize: 10 }
      },
      series
    }, true)
    chartInstance.resize()
  } catch (e) {
    console.warn('[工作台] 趋势图渲染失败', e)
  }
}

function handlePeriodChange() {
  loadTrend()
}

// ── 生命周期 ──────────────────────────────────
const handleResize = () => {
  chartInstance?.resize()
  if (kpiScrollRef.value) {
    kpiScrollable.value = kpiScrollRef.value.scrollWidth > kpiScrollRef.value.clientWidth
  }
}

onMounted(() => {
  refreshIndicators()
  loadDashboardData()
  loadChatOverview()
  window.addEventListener('resize', handleResize)
  nextTick(() => {
    if (kpiScrollRef.value) {
      kpiScrollable.value = kpiScrollRef.value.scrollWidth > kpiScrollRef.value.clientWidth
    }
  })
})

onBeforeUnmount(() => {
  chartInstance?.dispose()
  window.removeEventListener('resize', handleResize)
})
</script>

<style scoped>
.dashboard-page {
  padding: var(--space-4);
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--surface-page);
}

.dashboard-main {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: row;
  gap: var(--space-4);
}

.left-col {
  flex: 3;
  min-width: 0;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.right-col {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  overflow-y: auto;
}

/* 窄屏（笔记本 1366 以下）：右侧栏移到下方，避免被挤成细条 */
@media (max-width: 1200px) {
  .dashboard-main {
    flex-direction: column;
  }

  .left-col,
  .right-col {
    overflow: visible;
  }

  .right-col {
    flex-direction: row;
    flex-wrap: wrap;
  }

  .right-col > .dash-section {
    flex: 1 1 320px;
  }
}

/* ── 通用区块 ── */
.dash-section {
  background: var(--surface);
  border-radius: var(--radius-lg, 14px);
  padding: var(--space-4) var(--space-5);
  border: 1px solid var(--border-default);
  box-shadow: var(--shadow-card);
  flex: none;
}

.section-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 2px;
}

.section-title-wrap {
  display: flex;
  align-items: center;
  gap: 12px;
}

.section-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-1);
  margin: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}

.title-bar {
  display: inline-block;
  width: 4px;
  height: 18px;
  background: var(--brand-gradient, linear-gradient(135deg, #2f6bff, #6d5ef8));
  border-radius: var(--radius-pill, 999px);
}

.section-hint {
  font-size: 12px;
  color: var(--text-3);
}

.detail-link {
  font-size: 12px;
  color: var(--text-3);
}

/* ── 实时数据 ── */
.realtime-cards {
  text-align: center;
}

.realtime-card {
  padding: 8px 0;
}

.rt-label {
  font-size: 13px;
  color: var(--text-2);
  margin-bottom: 4px;
}

.rt-value {
  font-size: 28px;
  font-weight: 700;
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
  font-feature-settings: 'tnum' 1;
  letter-spacing: -0.01em;
}

.rt-income { color: var(--success-600); }
.rt-expense { color: var(--danger-600); }

.rt-today {
  font-size: 12px;
  color: var(--text-3);
  margin-top: 2px;
}

.rt-sub {
  font-size: 12px;
  color: var(--text-3);
  margin-top: 2px;
}

/* ── KPI 滚动 ── */
.kpi-scroll-wrapper {
  display: flex;
  align-items: center;
  position: relative;
  margin-bottom: 2px;
}

.kpi-scroll {
  display: flex;
  gap: 12px;
  overflow-x: auto;
  scroll-behavior: smooth;
  padding: 4px 0;
  flex: 1;
}

.kpi-scroll::-webkit-scrollbar { display: none; }

.kpi-arrow {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  border: 1px solid var(--border-default);
  background: var(--surface);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  color: var(--text-2);
  flex-shrink: 0;
  transition: all 0.2s;
  z-index: 2;
}

.kpi-arrow:hover {
  border-color: var(--brand-500);
  color: var(--brand-500);
  background: var(--brand-50);
}

.kpi-card {
  /* 160px 时数据加载后数值变长会把整排卡片挤动；176px + 等宽数字可消除这次 CLS */
  min-width: 176px;
  font-variant-numeric: tabular-nums;
  padding: 14px 16px;
  background: var(--surface-sunken);
  border-radius: var(--radius-md, 10px);
  border: 1px solid var(--border-subtle);
  flex-shrink: 0;
  transition: transform var(--motion-fast) var(--ease-standard),
    box-shadow var(--motion-fast) var(--ease-standard);
}

.kpi-card:hover {
  transform: translateY(-1px);
  box-shadow: var(--shadow-xs);
}

.kpi-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 4px;
}

.kpi-label {
  font-size: 13px;
  color: var(--text-2);
}

.kpi-rate {
  font-size: 12px;
  color: var(--danger-500);
}

.kpi-value {
  font-size: 24px;
  font-weight: 700;
  color: var(--text-1);
  letter-spacing: -0.01em;
}

.kpi-unit {
  font-size: 11px;
  color: var(--text-3);
  margin-top: 2px;
}

/* ── 趋势图 ── */
.trend-chart {
  height: 200px;
  width: 100%;
}

/* ── 排行 ─ */
.rank-row {
  margin-bottom: 0;
}

.rank-section {
  margin-bottom: 0;
  /* 排行数据加载后列表由空态长到 5 行；预留高度避免整行卡片向下跳动 */
  min-height: 240px;
}

.rank-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.rank-table th {
  background: var(--surface-sunken);
  padding: 8px 12px;
  text-align: center;
  font-weight: 500;
  color: var(--text-2);
  border-bottom: 1px solid var(--border-subtle);
}

.rank-table td {
  padding: 8px 12px;
  text-align: center;
  border-bottom: 1px solid #eef2f7;
  color: var(--text-1);
}

.rank-amount {
  font-weight: 600;
}

.empty-text {
  text-align: center;
  color: var(--text-4);
  padding: 20px 0;
}

/* ── 公告 ── */
.notice-section {
  flex: 1;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.notice-list {
  flex: 1;
  overflow-y: auto;
}

.notice-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 0;
  border-bottom: 1px solid var(--border-subtle);
  font-size: 12px;
}

.notice-title {
  color: var(--text-1);
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin-right: 12px;
}

.notice-date {
  color: var(--text-3);
  flex-shrink: 0;
}

/* ── 客户会话 ── */
.chat-section {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 180px;
  overflow: hidden;
}

.chat-link {
  font-size: 12px;
  color: var(--brand-500);
  cursor: pointer;
}

.chat-badge {
  margin-left: 6px;
}

.chat-item {
  padding: 8px;
  margin: 0 -8px;
  border-bottom: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  cursor: pointer;
  transition: background var(--motion-fast) var(--ease-standard);
}

.chat-item:hover {
  background: var(--surface-hover);
}

.chat-item__head,
.chat-item__preview {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.chat-item__name {
  font-size: 12px;
  font-weight: 500;
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-item__time {
  font-size: 11px;
  color: var(--text-3);
  flex-shrink: 0;
}

.chat-item__preview {
  margin-top: 2px;
  font-size: 12px;
  color: var(--text-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ── 广告 ── */
.ad-banner {
  background: var(--brand-gradient);
  border-radius: var(--radius-md);
  height: 200px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 16px;
  border: 1px solid var(--border-subtle);
}

.ad-placeholder {
  color: #fff;
  font-size: 20px;
  font-weight: 700;
  text-align: center;
  line-height: 1.5;
}

/* ── 自定义弹窗 ── */
.custom-tip {
  font-size: 13px;
  color: var(--text-3);
  margin-bottom: 12px;
}

.custom-indicator-list {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  margin-bottom: 16px;
  max-height: 300px;
  overflow-y: auto;
}

.custom-item {
  font-size: 13px;
}

.custom-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
