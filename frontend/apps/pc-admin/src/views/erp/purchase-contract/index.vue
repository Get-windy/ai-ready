<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="purchase-contract-header">
          <div class="purchase-contract-header__left">
            <span class="purchase-contract-header__breadcrumb">ERP / 采购管理 / 采购合同</span>
            <h2 class="purchase-contract-header__title">
              采购合同管理
            </h2>
          </div>
          <div class="purchase-contract-header__right">
            <a-space :size="12">
              <a-switch
                v-model:checked="autoRefreshEnabled"
                size="small"
                checked-children="自动"
                un-checked-children="手动"
                @change="handleAutoRefreshChange"
              />
              <span
                v-if="autoRefreshEnabled && autoRefreshCountdown > 0"
                class="auto-refresh-badge"
              >
                <SyncOutlined /> {{ autoRefreshCountdown }}s
              </span>
              <span class="data-status">
                <a-badge :status="loading ? 'processing' : 'success'" />
                <span
                  v-if="lastUpdateTime"
                  class="update-time"
                >
                  数据更新: {{ lastUpdateTime }}
                </span>
              </span>
              <a-button
                size="small"
                :loading="refreshLoading"
                @click="debounceClick('refresh', fetchData)"
              >
                <template #icon>
                  <ReloadOutlined />
                </template>
                刷新
              </a-button>
              <span class="shortcut-hints">
                <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
              </span>
            </a-space>
          </div>
        </div>
      </template>

      <!-- 统计卡片 -->
      <a-row
        :gutter="16"
        style="margin-bottom: 16px;"
      >
        <a-col :span="4">
          <div class="summary-card">
            <div
              class="summary-icon"
              style="background: linear-gradient(135deg, #1890ff 0%, #096dd9 100%);"
            >
              <FileTextOutlined />
            </div>
            <div class="summary-content">
              <div class="summary-title">
                合同总数
              </div>
              <div class="summary-value">
                {{ statistics.totalCount }}
              </div>
            </div>
          </div>
        </a-col>
        <a-col :span="4">
          <div class="summary-card">
            <div
              class="summary-icon"
              style="background: linear-gradient(135deg, #d9d9d9 0%, #8c8c8c 100%);"
            >
              <EditOutlined />
            </div>
            <div class="summary-content">
              <div class="summary-title">
                草稿
              </div>
              <div class="summary-value">
                {{ statistics.draftCount }}
              </div>
            </div>
          </div>
        </a-col>
        <a-col :span="4">
          <div class="summary-card">
            <div
              class="summary-icon"
              style="background: linear-gradient(135deg, #faad14 0%, #d48806 100%);"
            >
              <ClockCircleOutlined />
            </div>
            <div class="summary-content">
              <div class="summary-title">
                待审批
              </div>
              <div class="summary-value warning">
                {{ statistics.pendingCount }}
              </div>
            </div>
          </div>
        </a-col>
        <a-col :span="4">
          <div class="summary-card">
            <div
              class="summary-icon"
              style="background: linear-gradient(135deg, #52c41a 0%, #389e0d 100%);"
            >
              <CheckCircleOutlined />
            </div>
            <div class="summary-content">
              <div class="summary-title">
                生效中
              </div>
              <div class="summary-value success">
                {{ statistics.activeCount }}
              </div>
            </div>
          </div>
        </a-col>
        <a-col :span="4">
          <div class="summary-card">
            <div
              class="summary-icon"
              style="background: linear-gradient(135deg, #722ed1 0%, #531dab 100%);"
            >
              <DollarOutlined />
            </div>
            <div class="summary-content">
              <div class="summary-title">
                合同金额
              </div>
              <div class="summary-value">
                ¥{{ formatAmount(statistics.totalAmount) }}
              </div>
            </div>
          </div>
        </a-col>
        <a-col :span="4">
          <div class="summary-card">
            <div
              class="summary-icon"
              style="background: linear-gradient(135deg, #13c2c2 0%, #08979c 100%);"
            >
              <AuditOutlined />
            </div>
            <div class="summary-content">
              <div class="summary-title">
                已完成
              </div>
              <div class="summary-value">
                {{ statistics.completedCount }}
              </div>
            </div>
          </div>
        </a-col>
      </a-row>

      <a-card
        title="采购合同管理"
        style="flex: 1; overflow: hidden;"
        :body-style="{ display: 'flex', flexDirection: 'column', height: 'calc(100% - 57px)' }"
      >
        <!-- 搜索栏 -->
        <SearchBar
          :fields="searchFields"
          :loading="loading"
          @search="handleSearch"
          @reset="handleReset"
        />

        <!-- 操作按钮 -->
        <div class="action-area">
          <a-space>
            <a-button
              v-permission="'purchase:contract:create'"
              type="primary"
              @click="handleCreate"
            >
              <template #icon>
                <PlusOutlined />
              </template>新建合同
            </a-button>
            <a-button
              v-permission="'purchase:contract:export'"
              @click="debounceClick('export', handleExport)"
            >
              <template #icon>
                <ExportOutlined />
              </template>导出
            </a-button>
          </a-space>
        </div>

        <!-- 数据表格 -->
        <div
          ref="tableWrap"
          class="table-area"
        >
          <BillTableList
            ref="tableRef"
            :columns="vxeColumns"
            :data-source="dataSource"
            :loading="loading"
            :pagination="pagination"
            row-key="id"
            :show-toolbar="false"
            :selectable="false"
            :show-add="false"
            :show-search="false"
            :show-export="false"
            :show-batch-delete="false"
            @page-change="handlePageChange"
          >
            <template #empty>
              <div
                v-if="hasError"
                class="table-empty"
              >
                <WarningOutlined class="table-empty-icon" />
                <p class="table-empty-text">
                  数据加载异常，请重试
                </p>
                <a-button
                  type="primary"
                  @click="fetchData"
                >
                  <ReloadOutlined /> 重试
                </a-button>
              </div>
              <EmptyState
                v-else
                title="暂无数据"
                description="暂无采购合同数据"
                size="small"
                :show-actions="false"
              />
            </template>
            <template #contractNoCell="{ record }">
              <a-button
                type="link"
                size="small"
                @click="handleView(record)"
              >
                {{ record.contractNo }}
              </a-button>
            </template>
            <template #statusCell="{ record }">
              <a-tag :color="getStatusColor(record.contractStatus)">
                {{ getStatusText(record.contractStatus) }}
              </a-tag>
            </template>
            <template #totalAmountCell="{ record }">
              ¥{{ record.totalAmount?.toFixed(2) }}
            </template>
            <template #executedAmountCell="{ record }">
              ¥{{ (record.executedAmount || 0).toFixed(2) }}
              <span v-if="record.executedPercent">({{ record.executedPercent }}%)</span>
            </template>
            <template #action="{ record }">
              <a-space>
                <a-button
                  type="link"
                  size="small"
                  @click="handleView(record)"
                >
                  查看
                </a-button>
                <!-- 编辑：草稿或已驳回 —— 后端 updateContract 放行 DRAFT/REJECTED；只认 DRAFT 会把「驳回→修改→重提」锁死 -->
                <a-button
                  v-if="record.contractStatus === ContractStatus.DRAFT || record.contractStatus === ContractStatus.REJECTED"
                  type="link"
                  size="small"
                  @click="handleEdit(record)"
                >
                  编辑
                </a-button>
                <!-- 提交：草稿或已驳回 —— 后端 submitApproval 同样放行 DRAFT/REJECTED（可改后重提） -->
                <a-button
                  v-if="record.contractStatus === ContractStatus.DRAFT || record.contractStatus === ContractStatus.REJECTED"
                  type="link"
                  size="small"
                  @click="handleSubmit(record)"
                >
                  提交
                </a-button>
                <a-button
                  v-if="record.contractStatus === ContractStatus.PENDING_APPROVAL"
                  v-permission="'purchase:contract:approve'"
                  type="link"
                  size="small"
                  @click="handleApprove(record)"
                >
                  审批
                </a-button>
                <a-button
                  v-if="record.contractStatus === ContractStatus.APPROVED"
                  type="link"
                  size="small"
                  @click="handleActivate(record)"
                >
                  激活
                </a-button>
                <a-button
                  v-if="record.contractStatus === ContractStatus.ACTIVE"
                  type="link"
                  size="small"
                  danger
                  @click="handleTerminate(record)"
                >
                  终止
                </a-button>
                <a-button
                  v-if="record.contractStatus === ContractStatus.ACTIVE || record.contractStatus === ContractStatus.COMPLETED"
                  type="link"
                  size="small"
                  @click="handleArchive(record)"
                >
                  归档
                </a-button>
                <!-- 后端 deleteContract 只允许草稿删除；原先这里还放开了 REJECTED，
                     点下去必然报「只有草稿状态的合同可以删除」（入口与守卫对齐） -->
                <a-button
                  v-if="record.contractStatus === ContractStatus.DRAFT"
                  type="link"
                  size="small"
                  danger
                  @click="handleDelete(record)"
                >
                  删除
                </a-button>
              </a-space>
            </template>
          </BillTableList>
        </div>
      </a-card>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import {
  PlusOutlined, ReloadOutlined, SyncOutlined, ExportOutlined,
  FileTextOutlined, ClockCircleOutlined, CheckCircleOutlined,
  DollarOutlined, WarningOutlined, EditOutlined, AuditOutlined,
} from '@ant-design/icons-vue'
import dayjs from 'dayjs'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import SearchBar from '@/components/SearchBar/SearchBar.vue'
import EmptyState from '@/components/EmptyState/EmptyState.vue'
import type { SearchField } from '@/components/SearchBar/SearchBar.vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import BillTableList from '@/components/BillTableList/BillTableList.vue'
import {
  purchaseContractApi, ContractStatus,
  type PurchaseContract, type ContractStatistics,
} from '@/api/purchase-contract'
import { useRowDblclick } from '@/composables/useRowDblclick'

defineOptions({ name: 'PurchaseContractList' })
const router = useRouter()

// ── 防抖工具 ──────────────────────────────────────────
const debounceMap = new Map<string, number>()
function debounceClick(key: string, fn: () => void, delay = 300) {
  const now = Date.now()
  const last = debounceMap.get(key) || 0
  if (now - last < delay) return
  debounceMap.set(key, now)
  fn()
}

// ── 键盘快捷键 ──────────────────────────────────────────
function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'F5') { e.preventDefault(); debounceClick('refresh', fetchData); return }
  if ((e.ctrlKey || e.metaKey) && e.key === 'n') { e.preventDefault(); handleCreate(); return }
  if ((e.ctrlKey || e.metaKey) && e.key === 'e') { e.preventDefault(); handleExport(); return }
}

function handleError(err: any) {
  hasError.value = true
  console.warn('[采购合同] ErrorBoundary 捕获异常:', err)
}

const handleAutoRefreshChange = (checked: boolean) => {
  if (checked) {
    autoRefreshCountdown.value = 30
  } else {
    autoRefreshCountdown.value = 0
  }
}

const loading = ref(false)
const hasError = ref(false)
const refreshLoading = ref(false)
const lastUpdateTime = ref('')
const autoRefreshCountdown = ref(0)
const autoRefreshEnabled = ref(true)
const dataSource = ref<PurchaseContract[]>([])
const tableRef = ref()

let refreshTimer: ReturnType<typeof setInterval> | null = null
let countdownTimer: ReturnType<typeof setInterval> | null = null

// 统计数据
const statistics = computed<ContractStatistics>(() => ({
  totalCount: dataSource.value.length,
  draftCount: dataSource.value.filter(r => r.contractStatus === ContractStatus.DRAFT).length,
  pendingCount: dataSource.value.filter(r => r.contractStatus === ContractStatus.PENDING_APPROVAL).length,
  activeCount: dataSource.value.filter(r => r.contractStatus === ContractStatus.ACTIVE).length,
  completedCount: dataSource.value.filter(r => r.contractStatus === ContractStatus.COMPLETED).length,
  totalAmount: dataSource.value.reduce((sum, r) => sum + (r.totalAmount || 0), 0),
}))

const formatAmount = (amount: number) => {
  return amount?.toLocaleString?.('zh-CN', { minimumFractionDigits: 2 }) || '0.00'
}

const searchFields: SearchField[] = [
  { name: 'contractNo', label: '合同编号', type: 'input', placeholder: '请输入合同编号' },
  { name: 'supplierName', label: '供应商', type: 'input', placeholder: '请输入供应商名称' },
  { name: 'contractTitle', label: '合同名称', type: 'input', placeholder: '请输入合同名称' },
  { name: 'contractStatus', label: '状态', type: 'select', placeholder: '请选择状态', options: [
    { label: '草稿', value: ContractStatus.DRAFT },
    { label: '待审批', value: ContractStatus.PENDING_APPROVAL },
    { label: '已审批', value: ContractStatus.APPROVED },
    { label: '生效中', value: ContractStatus.ACTIVE },
    { label: '已完成', value: ContractStatus.COMPLETED },
    { label: '已驳回', value: ContractStatus.REJECTED },
    { label: '已终止', value: ContractStatus.TERMINATED },
    { label: '已归档', value: ContractStatus.ARCHIVED },
  ]},
  // type 用连字符写法，与查询条件渲染组件约定的 'date-range' 对齐
  { name: 'dateRange', label: '签订日期', type: 'date-range', placeholder: '请选择日期范围' },
]

const queryParams = reactive({
  contractNo: '',
  supplierName: '',
  contractTitle: '',
  contractStatus: undefined as ContractStatus | undefined,
  // 默认近 7 天：不带日期后端会全表扫
  // 日期默认口径统一：subtract(7) → subtract(6)（含今日共 7 天）
  dateStart: dayjs().subtract(6, 'day').format('YYYY-MM-DD'),
  dateEnd: dayjs().format('YYYY-MM-DD'),
})

const pagination = reactive({
  current: 1,
  pageSize: 20,
  total: 0,
  showSizeChanger: true,
  showQuickJumper: true,
  showTotal: (total: number) => `共 ${total} 条`,
})

const vxeColumns = computed(() => [
  { field: 'contractNo', title: '合同编号', width: 160, slotName: 'contractNoCell' },
  { field: 'contractTitle', title: '合同名称', width: 200 },
  { field: 'supplierName', title: '供应商', width: 160 },
  { field: 'totalAmount', title: '合同金额', width: 120, align: 'right', slotName: 'totalAmountCell' },
  { field: 'executedAmount', title: '已执行金额', width: 140, align: 'right', slotName: 'executedAmountCell' },
  { field: 'startDate', title: '开始日期', width: 110 },
  { field: 'endDate', title: '结束日期', width: 110 },
  { field: 'contractStatus', title: '状态', width: 100, slotName: 'statusCell' },
  { field: 'createdAt', title: '创建时间', width: 160 },
  { field: 'action', title: '操作', width: 280, fixed: 'right', type: 'action' },
])

const getStatusText = (status: ContractStatus): string => {
  const map: Record<ContractStatus, string> = {
    [ContractStatus.DRAFT]: '草稿',
    [ContractStatus.PENDING_APPROVAL]: '待审批',
    [ContractStatus.APPROVED]: '已审批',
    [ContractStatus.ACTIVE]: '生效中',
    [ContractStatus.COMPLETED]: '已完成',
    [ContractStatus.REJECTED]: '已驳回',
    [ContractStatus.TERMINATED]: '已终止',
    [ContractStatus.ARCHIVED]: '已归档',
  }
  return map[status] || '未知'
}

const getStatusColor = (status: ContractStatus): string => {
  const map: Record<ContractStatus, string> = {
    [ContractStatus.DRAFT]: 'default',
    [ContractStatus.PENDING_APPROVAL]: 'orange',
    [ContractStatus.APPROVED]: 'blue',
    [ContractStatus.ACTIVE]: 'green',
    [ContractStatus.COMPLETED]: 'cyan',
    [ContractStatus.REJECTED]: 'red',
    [ContractStatus.TERMINATED]: 'volcano',
    [ContractStatus.ARCHIVED]: 'purple',
  }
  return map[status] || 'default'
}

const fetchData = async () => {
  hasError.value = false
  loading.value = true
  try {
    const res = await purchaseContractApi.page({
      ...queryParams,
      current: pagination.current,
      size: pagination.pageSize,
    })
    dataSource.value = (res as any).data?.records || (res as any).records || []
    pagination.total = (res as any).data?.total || (res as any).total || 0
  } catch (error) {
    hasError.value = true
    console.warn('[采购合同] 获取数据失败', error)
    message.error('获取数据失败')
  } finally {
    loading.value = false
    refreshLoading.value = false
    lastUpdateTime.value = new Date().toLocaleTimeString('zh-CN')
  }
}

const handleSearch = (values?: Record<string, any>) => {
  if (values) {
    Object.assign(queryParams, {
      contractNo: values.contractNo || '',
      supplierName: values.supplierName || '',
      contractTitle: values.contractTitle || '',
      contractStatus: values.contractStatus,
      // SearchBar 的 dateRange 是 dayjs 数组，后端 DTO 要 yyyy-MM-dd 字符串，须格式化
      dateStart: values.dateRange?.[0] ? dayjs(values.dateRange[0]).format('YYYY-MM-DD') : '',
      dateEnd: values.dateRange?.[1] ? dayjs(values.dateRange[1]).format('YYYY-MM-DD') : '',
    })
  }
  pagination.current = 1
  fetchData()
}

const handleReset = () => {
  Object.assign(queryParams, {
    contractNo: '',
    supplierName: '',
    contractTitle: '',
    contractStatus: undefined,
    // 默认最近一周：不带日期会全表扫（档位与自定义仍可选）
    dateStart: dayjs().subtract(6, 'day').format('YYYY-MM-DD'),
    dateEnd: dayjs().format('YYYY-MM-DD'),
  })
  pagination.current = 1
  fetchData()
}

const handlePageChange = (page: number, pageSize: number) => {
  pagination.current = page
  pagination.pageSize = pageSize
  fetchData()
}

// 行操作
const handleCreate = () => {
  router.push('/erp/purchase-contract/form')
}

const handleView = (record: PurchaseContract) => {
  router.push(`/erp/purchase-contract/form?id=${record.id}`)
}

// 双击行 → 打开详情：页面侧自行实现（共享表格组件不再派发该事件）
// 行标识由表格行上的 data-row-key 反查，与该表 row-key（'id'）同口径
const tableWrap = ref<HTMLElement | null>(null)
useRowDblclick(tableWrap, () => dataSource.value, handleView, 'id')

const handleEdit = (record: PurchaseContract) => {
  router.push(`/erp/purchase-contract/form?id=${record.id}`)
}

const handleSubmit = (record: PurchaseContract) => {
  Modal.confirm({
    title: '提交审批',
    content: `确认提交合同 ${record.contractNo} 进行审批吗？`,
    okText: '确认提交',
    cancelText: '取消',
    onOk: async () => {
      try {
        await purchaseContractApi.submit(record.id, '提交审批')
        message.success('已提交审批')
        fetchData()
      } catch {
        message.error('提交失败')
      }
    },
  })
}

const handleApprove = (record: PurchaseContract) => {
  Modal.confirm({
    title: '审批确认',
    content: `确认审批通过合同 ${record.contractNo} 吗？`,
    okText: '确认审批',
    cancelText: '取消',
    onOk: async () => {
      try {
        await purchaseContractApi.approve(record.id, 0, '审批通过', true)
        message.success('审批通过')
        fetchData()
      } catch {
        message.error('审批失败')
      }
    },
  })
}

const handleActivate = (record: PurchaseContract) => {
  Modal.confirm({
    title: '激活合同',
    content: `确认激活合同 ${record.contractNo} 吗？激活后将正式生效。`,
    okText: '确认激活',
    cancelText: '取消',
    onOk: async () => {
      try {
        await purchaseContractApi.activate(record.id)
        message.success('合同已激活')
        fetchData()
      } catch {
        message.error('激活失败')
      }
    },
  })
}

const handleTerminate = (record: PurchaseContract) => {
  Modal.confirm({
    title: '终止合同',
    content: `确认终止合同 ${record.contractNo} 吗？此操作不可恢复。`,
    okText: '确认终止',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await purchaseContractApi.terminate(record.id, '手动终止')
        message.success('合同已终止')
        fetchData()
      } catch {
        message.error('终止失败')
      }
    },
  })
}

const handleArchive = (record: PurchaseContract) => {
  Modal.confirm({
    title: '归档合同',
    content: `确认归档合同 ${record.contractNo} 吗？`,
    okText: '确认归档',
    cancelText: '取消',
    onOk: async () => {
      try {
        const archiveNo = `ARC-${Date.now()}`
        await purchaseContractApi.archive(record.id, archiveNo, '归档')
        message.success('合同已归档')
        fetchData()
      } catch {
        message.error('归档失败')
      }
    },
  })
}

const handleDelete = (record: PurchaseContract) => {
  Modal.confirm({
    title: '删除合同',
    content: `确认删除合同 ${record.contractNo} 吗？此操作不可恢复。`,
    okText: '确认删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await purchaseContractApi.delete(record.id)
        message.success('已删除')
        fetchData()
      } catch {
        message.error('删除失败')
      }
    },
  })
}

const handleExport = async () => {
  try {
    const blob = await purchaseContractApi.export(queryParams)
    const url = window.URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `采购合同_${new Date().toISOString().slice(0, 10)}.xlsx`
    a.click()
    window.URL.revokeObjectURL(url)
    message.success('导出成功')
  } catch {
    message.error('导出失败')
  }
}

// ── 自动刷新 ──────────────────────────────────────────
const startAutoRefresh = () => {
  stopAutoRefresh()
  refreshTimer = setInterval(() => {
    if (autoRefreshEnabled.value && !loading.value) {
      fetchData()
    }
  }, 30000)
  countdownTimer = setInterval(() => {
    if (autoRefreshEnabled.value && autoRefreshCountdown.value > 0) {
      autoRefreshCountdown.value--
      if (autoRefreshCountdown.value === 0) autoRefreshCountdown.value = 30
    }
  }, 1000)
}

const stopAutoRefresh = () => {
  if (refreshTimer) {
    clearInterval(refreshTimer)
    refreshTimer = null
  }
  if (countdownTimer) {
    clearInterval(countdownTimer)
    countdownTimer = null
  }
}

onMounted(() => {
  fetchData()
  startAutoRefresh()
  window.addEventListener('keydown', handleKeydown)
})

onUnmounted(() => {
  stopAutoRefresh()
  window.removeEventListener('keydown', handleKeydown)
})
</script>

<style scoped>

/* 双击行入口容器（页面侧事件委托，见脚本 useRowDblclick）：撑满剩余空间，避免表格高度塌陷 */
.table-area {
  flex: 1;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.purchase-contract-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 0 4px;
}
.purchase-contract-header__breadcrumb {
  display: block;
  font-size: 12px;
  color: var(--text-3, #64748b);
  margin-bottom: 4px;
}
.purchase-contract-header__title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: #262626;
}
.auto-refresh-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  background: var(--brand-50, #eef3ff);
  border: 1px solid #91d5ff;
  border-radius: 10px;
  font-size: 12px;
  color: var(--brand-500, #2f6bff);
}
.data-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--text-2, #475569);
}
.update-time {
  color: var(--text-3, #64748b);
}
.shortcut-hints {
  display: inline-flex;
  gap: 8px;
  font-size: 12px;
  color: var(--text-3, #64748b);
}
.shortcut-hint kbd {
  padding: 1px 4px;
  background: var(--surface-sunken, #f5f7fb);
  border: 1px solid var(--border-default, #e2e8f0);
  border-radius: 3px;
  font-family: monospace;
  font-size: 11px;
}

.summary-card {
  display: flex;
  align-items: center;
  padding: 12px;
  background: var(--surface-sunken, #f5f7fb);
  border-radius: 6px;
  transition: all 0.3s;
}
.summary-card:hover {
  background: #f0f0f0;
  transform: translateY(-2px);
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.08);
}
.summary-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 48px;
  height: 48px;
  border-radius: 8px;
  color: #fff;
  font-size: 20px;
  margin-right: 12px;
}
.summary-content {
  flex: 1;
}
.summary-title {
  font-size: 13px;
  color: var(--text-2, #475569);
  margin-bottom: 4px;
}
.summary-value {
  font-size: 20px;
  font-weight: 600;
  color: #262626;
}
.summary-value.warning {
  color: var(--warning-500, #f59e0b);
}
.summary-value.success {
  color: var(--success-500, #16a34a);
}

.table-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 48px 16px;
}
.table-empty-icon {
  font-size: 48px;
  color: var(--warning-500, #f59e0b);
  margin-bottom: 12px;
}
.table-empty-text {
  color: var(--text-2, #475569);
  font-size: 14px;
  margin-bottom: 16px;
}
</style>
