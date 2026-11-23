<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="finance-header">
          <div class="finance-header-left">
            <a-breadcrumb class="finance-breadcrumb">
              <a-breadcrumb-item>
                <router-link to="/">
                  首页
                </router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item>财务管理</a-breadcrumb-item>
            </a-breadcrumb>
            <h2 class="finance-header-title">
              财务管理
            </h2>
          </div>
          <div class="finance-header-right">
            <span
              v-if="lastUpdateTime"
              class="update-time"
            >更新于 {{ lastUpdateTime }}</span>
            <span
              v-if="autoRefreshCountdown > 0"
              class="auto-refresh-badge"
            >
              <SyncOutlined /> {{ autoRefreshCountdown }}s
            </span>
            <a-button
              size="small"
              :loading="refreshLoading"
              @click="debounceClick('refresh', loadDashboard)"
            >
              <template #icon>
                <ReloadOutlined />
              </template>
              刷新
            </a-button>
            <span class="shortcut-hints">
              <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
            </span>
          </div>
        </div>
      </template>

      <div class="finance-dashboard">
        <!-- KPI 卡片 -->
        <div class="kpi-cards">
          <div class="kpi-card kpi-assets">
            <div class="kpi-card-content">
              <div class="kpi-card-value">
                <span class="kpi-prefix">¥</span>
                <span class="kpi-number">{{ formatAmount(dashboardData.totalAssets) }}</span>
              </div>
              <div class="kpi-card-label">
                总资产
              </div>
            </div>
            <FundOutlined class="kpi-card-icon" />
          </div>
          <div class="kpi-card kpi-liabilities">
            <div class="kpi-card-content">
              <div class="kpi-card-value">
                <span class="kpi-prefix">¥</span>
                <span class="kpi-number">{{ formatAmount(dashboardData.totalLiabilities) }}</span>
              </div>
              <div class="kpi-card-label">
                总负债
              </div>
            </div>
            <CreditCardOutlined class="kpi-card-icon" />
          </div>
          <div class="kpi-card kpi-income">
            <div class="kpi-card-content">
              <div class="kpi-card-value">
                <span class="kpi-prefix">¥</span>
                <span class="kpi-number">{{ formatAmount(dashboardData.monthlyIncome) }}</span>
              </div>
              <div class="kpi-card-label">
                本月收入
              </div>
            </div>
            <RiseOutlined class="kpi-card-icon" />
          </div>
          <div class="kpi-card kpi-expense">
            <div class="kpi-card-content">
              <div class="kpi-card-value">
                <span class="kpi-prefix">¥</span>
                <span class="kpi-number">{{ formatAmount(dashboardData.monthlyExpense) }}</span>
              </div>
              <div class="kpi-card-label">
                本月费用
              </div>
            </div>
            <FallOutlined class="kpi-card-icon" />
          </div>
          <div
            class="kpi-card kpi-profit"
            :class="{ 'profit-negative': dashboardData.netProfit < 0 }"
          >
            <div class="kpi-card-content">
              <div class="kpi-card-value">
                <span class="kpi-prefix">¥</span>
                <span class="kpi-number">{{ formatAmount(dashboardData.netProfit) }}</span>
              </div>
              <div class="kpi-card-label">
                净利润
              </div>
            </div>
            <DollarOutlined class="kpi-card-icon" />
          </div>
        </div>

        <!-- 快速入口 -->
        <div class="quick-links-section">
          <div class="quick-links-title">
            快速入口
          </div>
          <div class="quick-links-grid">
            <div
              class="quick-link-card"
              @click="navigateTo('subject')"
            >
              <FileTextOutlined class="quick-link-icon subject-icon" />
              <div class="quick-link-text">
                <div class="quick-link-title">
                  科目管理
                </div>
                <div class="quick-link-desc">
                  管理会计科目体系
                </div>
              </div>
            </div>
            <div
              class="quick-link-card"
              @click="navigateTo('voucher')"
            >
              <FileTextOutlined class="quick-link-icon voucher-icon" />
              <div class="quick-link-text">
                <div class="quick-link-title">
                  凭证管理
                </div>
                <div class="quick-link-desc">
                  录入和审核会计凭证
                </div>
              </div>
            </div>
            <div
              class="quick-link-card"
              @click="navigateTo('receivable')"
            >
              <DollarOutlined class="quick-link-icon receivable-icon" />
              <div class="quick-link-text">
                <div class="quick-link-title">
                  应收账款
                </div>
                <div class="quick-link-desc">
                  管理客户应收款项
                </div>
              </div>
            </div>
            <div
              class="quick-link-card"
              @click="navigateTo('payable')"
            >
              <DollarOutlined class="quick-link-icon payable-icon" />
              <div class="quick-link-text">
                <div class="quick-link-title">
                  应付账款
                </div>
                <div class="quick-link-desc">
                  管理供应商应付款项
                </div>
              </div>
            </div>
            <div
              class="quick-link-card"
              @click="navigateTo('report')"
            >
              <BarChartOutlined class="quick-link-icon report-icon" />
              <div class="quick-link-text">
                <div class="quick-link-title">
                  财务报表
                </div>
                <div class="quick-link-desc">
                  查看财务报表分析
                </div>
              </div>
            </div>
            <div
              class="quick-link-card"
              @click="navigateTo('reconciliation')"
            >
              <CheckSquareOutlined class="quick-link-icon reconciliation-icon" />
              <div class="quick-link-text">
                <div class="quick-link-title">
                  对账管理
                </div>
                <div class="quick-link-desc">
                  银行及往来对账
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- 待办事项 -->
        <div class="todo-section">
          <div class="todo-title">
            待办事项
          </div>
          <div class="todo-grid">
            <div
              class="todo-card todo-unaudited"
              @click="navigateTo('voucher')"
            >
              <div class="todo-count">
                {{ todoCounts.unaudited }}
              </div>
              <div class="todo-label">
                待审核凭证
              </div>
            </div>
            <div
              class="todo-card todo-unposted"
              @click="navigateTo('voucher')"
            >
              <div class="todo-count">
                {{ todoCounts.unposted }}
              </div>
              <div class="todo-label">
                待过账凭证
              </div>
            </div>
            <div
              class="todo-card todo-overdue-receivable"
              @click="navigateTo('receivable')"
            >
              <div class="todo-count todo-warning">
                {{ todoCounts.overdueReceivable }}
              </div>
              <div class="todo-label">
                逾期应收
              </div>
            </div>
            <div
              class="todo-card todo-overdue-payable"
              @click="navigateTo('payable')"
            >
              <div class="todo-count todo-danger">
                {{ todoCounts.overduePayable }}
              </div>
              <div class="todo-label">
                逾期应付
              </div>
            </div>
          </div>
        </div>
      </div>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted, onUnmounted } from 'vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import {
  FileTextOutlined, DollarOutlined, BarChartOutlined, CheckSquareOutlined,
  FundOutlined, CreditCardOutlined, RiseOutlined, FallOutlined, ReloadOutlined, SyncOutlined
} from '@ant-design/icons-vue'
import dayjs from 'dayjs'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import { reportApi } from '@/api/finance'

const debounceMap = new Map<string, number>()
function debounceClick(key: string, fn: () => void, delay = 300) {
  const now = Date.now(); const last = debounceMap.get(key) || 0
  if (now - last < delay) return; debounceMap.set(key, now); fn()
}

const router = useRouter()
const loading = ref(false)
const refreshLoading = ref(false)
const lastUpdateTime = ref('')
const autoRefreshCountdown = ref(0)

const dashboardData = reactive({
  totalAssets: 0,
  totalLiabilities: 0,
  monthlyIncome: 0,
  monthlyExpense: 0,
  netProfit: 0
})

const todoCounts = reactive({
  unaudited: 0,
  unposted: 0,
  overdueReceivable: 0,
  overduePayable: 0
})

function formatAmount(amount: number): string {
  return amount?.toLocaleString?.('zh-CN', { minimumFractionDigits: 2 }) || '0.00'
}

const navigateTo = (page: string) => {
  // ⚠️ 这里的路径必须与 sys_menu.path 一致：路由由菜单 path 生成，财务域的真实前缀是
  // `finance/**`（不带 `erp/`）。原先误写成 `/erp/finance/**`，导致 6 个快速入口里
  // 4 个直接落到 catch-all 的 404 页（URL 照常变化，所以很难被发现）。
  // 注：`MODULE_ROUTE_MAP` 里的 'erp/finance' 只用于模块授权校验、不产生路由，救不了错路径。
  const routes: Record<string, string> = {
    // 会计科目：菜单 70543，登记在「资料 → 财务账户」列（财务菜单下无独立科目管理页）
    subject: '/md/accounting-subject',
    // 会计凭证：80120 是双入口菜单，主入口是 form，此处跳 list_path 生成的列表路由（可记账/审核）
    voucher: '/finance/voucher/index',
    receivable: '/finance/receivable',
    payable: '/finance/payable',
    // 财务报表：跳报表组第一张「资产负债表」（70230）
    report: '/finance/balance-report',
    reconciliation: '/finance/reconciliation'
  }
  router.push(routes[page])
}

function handleAdd() {
  // 仪表盘无需新增操作
}

function handleParentCreate() {
  handleAdd()
}

function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'F5') { e.preventDefault(); debounceClick('refresh', loadDashboard); return }
  if (e.ctrlKey && e.key === 'n') { e.preventDefault(); debounceClick('add', handleAdd); return }
}

const loadDashboard = async () => {
  if (loading.value && !refreshLoading.value) return
  loading.value = true
  try {
    const res = await reportApi.getDashboard()
    if (res.data) {
      dashboardData.totalAssets = res.totalAssets || 0
      dashboardData.totalLiabilities = res.totalLiabilities || 0
      dashboardData.monthlyIncome = res.monthlyIncome || 0
      dashboardData.monthlyExpense = res.monthlyExpense || 0
      dashboardData.netProfit = (res.monthlyIncome || 0) - (res.monthlyExpense || 0)

      if (res.todoCounts) {
        todoCounts.unaudited = res.todoCounts.unaudited || 0
        todoCounts.unposted = res.todoCounts.unposted || 0
        todoCounts.overdueReceivable = res.todoCounts.overdueReceivable || 0
        todoCounts.overduePayable = res.todoCounts.overduePayable || 0
      }
    }
    lastUpdateTime.value = dayjs().format('HH:mm:ss')
  } catch (err) {
    console.warn('[财务管理] 加载仪表盘数据失败', err)
    message.error('加载财务仪表盘数据失败')
  } finally {
    loading.value = false
    refreshLoading.value = false
  }
}

// 定时刷新（30s）
let refreshTimer: ReturnType<typeof setInterval> | null = null
let countdownTimer: ReturnType<typeof setInterval> | null = null

onMounted(() => {
  loadDashboard()
  document.addEventListener('keydown', handleKeydown)
  window.addEventListener('finance:create', handleParentCreate)
  window.addEventListener('finance:refresh', loadDashboard)
  autoRefreshCountdown.value = 30
  refreshTimer = setInterval(() => {
    loadDashboard()
    autoRefreshCountdown.value = 30
  }, 30000)
  countdownTimer = setInterval(() => {
    if (autoRefreshCountdown.value > 0) autoRefreshCountdown.value--
  }, 1000)
})

onUnmounted(() => {
  document.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('finance:create', handleParentCreate)
  window.removeEventListener('finance:refresh', loadDashboard)
  if (refreshTimer) clearInterval(refreshTimer)
  if (countdownTimer) clearInterval(countdownTimer)
})

defineExpose({ handleQuery: loadDashboard })

function handleError(err: any) { console.warn('[ErrorBoundary]', err) }
</script>

<style scoped>
.finance-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}
.finance-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.finance-breadcrumb {
  font-size: 13px;
}
.finance-breadcrumb :deep(li) {
  font-size: 13px;
}
.finance-header-title {
  font-size: 18px;
  font-weight: 600;
  color: var(--text-1);
  margin: 0;
}
.finance-header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.update-time {
  font-size: 12px;
  color: var(--text-3);
}
.auto-refresh-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3);
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--surface-sunken);
  user-select: none;
}

.finance-dashboard {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 16px;
  height: 100%;
  overflow-y: auto;
}

/* KPI 卡片 */
.kpi-cards {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
}

.kpi-card {
  flex: 1;
  min-width: 180px;
  max-width: 250px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 20px;
  border-radius: 8px;
  background: var(--surface);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.05);
}

.kpi-assets { background: linear-gradient(135deg, #e6f7ff 0%, #bae7ff 100%); }
.kpi-liabilities { background: linear-gradient(135deg, #fff7e6 0%, #ffe7ba 100%); }
.kpi-income { background: linear-gradient(135deg, #f6ffed 0%, #d9f7be 100%); }
.kpi-expense { background: linear-gradient(135deg, #fff1f0 0%, #ffccc7 100%); }
.kpi-profit { background: linear-gradient(135deg, #f9f0ff 0%, #efdbff 100%); }
.kpi-profit-negative { background: linear-gradient(135deg, #fff1f0 0%, #ffccc7 100%); }

.kpi-card-content {
  flex: 1;
}

.kpi-card-value {
  display: flex;
  align-items: baseline;
  gap: 2px;
}

.kpi-prefix {
  font-size: 14px;
  color: var(--text-2);
}

.kpi-number {
  font-size: 24px;
  font-weight: 600;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  color: var(--text-1);
}

.kpi-card-label {
  font-size: 12px;
  color: var(--text-2);
  margin-top: 4px;
}

.kpi-card-icon {
  font-size: 32px;
  color: rgba(0, 0, 0, 0.15);
}

/* 快速入口 */
.quick-links-section {
  background: var(--surface);
  border-radius: 8px;
  padding: 16px;
}

.quick-links-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--text-1);
  margin-bottom: 12px;
}

.quick-links-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 12px;
}

.quick-link-card {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px;
  border-radius: 6px;
  background: var(--surface-sunken);
  cursor: pointer;
  transition: all 0.2s;
}

.quick-link-card:hover {
  background: #f0f0f0;
  transform: translateY(-1px);
}

.quick-link-icon {
  font-size: 28px;
}

.subject-icon { color: var(--brand-500); }
.voucher-icon { color: #722ed1; }
.receivable-icon { color: var(--success-500); }
.payable-icon { color: #fa8c16; }
.report-icon { color: #eb2f96; }
.reconciliation-icon { color: #13c2c2; }

.quick-link-text {
  flex: 1;
}

.quick-link-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--text-1);
}

.quick-link-desc {
  font-size: 12px;
  color: var(--text-3);
  margin-top: 2px;
}

/* 待办事项 */
.todo-section {
  background: var(--surface);
  border-radius: 8px;
  padding: 16px;
}

.todo-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--text-1);
  margin-bottom: 12px;
}

.todo-grid {
  display: flex;
  gap: 12px;
}

.todo-card {
  flex: 1;
  min-width: 100px;
  padding: 12px;
  border-radius: 6px;
  background: var(--surface-sunken);
  text-align: center;
  cursor: pointer;
  transition: all 0.2s;
}

.todo-card:hover {
  background: #f0f0f0;
}

.todo-unaudited { border-left: 3px solid var(--brand-500); }
.todo-unposted { border-left: 3px solid #722ed1; }
.todo-overdue-receivable { border-left: 3px solid var(--warning-500); }
.todo-overdue-payable { border-left: 3px solid var(--danger-500); }

.todo-count {
  font-size: 24px;
  font-weight: 600;
  color: var(--text-1);
}

.todo-warning { color: var(--warning-500); }
.todo-danger { color: var(--danger-500); }

.todo-label {
  font-size: 12px;
  color: var(--text-2);
  margin-top: 4px;
}

/* 响应式 */
@media (max-width: 768px) {
  .kpi-card {
    flex: 1 1 45%;
    max-width: none;
  }

  .quick-links-grid {
    grid-template-columns: 1fr;
  }

  .todo-grid {
    flex-wrap: wrap;
  }

  .todo-card {
    flex: 1 1 45%;
  }
}

/* Compact mode overrides（表格走 ArVxeTable）
 * a-table 回退分支仍用 th/td，vxe 分支的内边距落在 .vxe-cell 上，两套都保留。 */
:deep(:is(.ant-table, .vxe-table)) {
  font-size: 12px;
}

:deep(.ant-table-thead > tr > th) {
  padding: 6px 8px !important;
  font-size: 12px;
}

:deep(.ant-table-tbody > tr > td) {
  padding: 4px 8px !important;
  font-size: 12px;
}

:deep(.vxe-table .vxe-header--column > .vxe-cell) {
  padding: 6px 8px !important;
}

:deep(.vxe-table .vxe-body--column > .vxe-cell) {
  padding: 4px 8px !important;
}
:deep(.ant-card-body) {
  padding: 12px;
}
:deep(.ant-form-item) {
  margin-bottom: 8px;
}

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
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 11px;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border-default);
  border-radius: 3px;
  box-shadow: 0 1px 0 #d0d5dd;
  line-height: 18px;
}

/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
:deep(.ant-input-sm),
:deep(.ant-input-number-sm),
:deep(.ant-select-single.ant-select-sm .ant-select-selector),
:deep(.ant-picker-small),
:deep(.ant-btn-sm) {
  height: 28px;
  line-height: 28px;
}
:deep(.ant-select-single.ant-select-sm .ant-select-selector) {
  line-height: 26px;
}
:deep(.ant-input-number-sm input) {
  height: 26px;
}

</style>