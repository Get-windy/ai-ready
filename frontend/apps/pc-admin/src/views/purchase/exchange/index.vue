<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <DocCenterLayout
        v-model:active-main-tab="mainTab"
        v-model:active-sub-tab="subTab"
        v-model:date-shortcut="dateShortcut"
        v-model:date-range="dateRange"
        v-model:search-values="searchForm"
        v-model:page-current="pagination.current"
        v-model:page-size="pagination.pageSize"
        :main-tabs="mainTabs"
        :sub-tabs="subTabs"
        :search-config="searchConfig"
        :search-checkbox-config="searchCheckboxConfig"
        :hidden-field-keys="hiddenSearchFieldKeys"
        :stat-card-config="statCardConfig"
        :toolbar-config="toolbarConfig"
        :function-buttons-config="functionButtonConfig"
        :show-pagination="true"
        :page-total="pagination.total"
        :stats-data="stats"
        @search="handleSearch"
        @refresh="fetchData"
        @toolbar-action="handleToolbarAction"
        @page-change="handlePageChange"
      >
        <template #table>
          <BillDetailTable
            :columns="columns"
            v-model:data-source="tableData"
            :loading="loading"
            :view-mode="true"
            :storage-key="storageKey"
            style="height: 100%"
            @checkbox-change="handleRowCheck"
            @checkbox-all="handleRowCheckAll"
          >
            <template #actionCell="{ record }">
              <a-space :size="4">
                <a-button type="link" size="small" @click="goDetail(record)">查看</a-button>
                <a-button v-if="record.status === 0" type="link" size="small" @click="goEdit(record)">编辑</a-button>
                <a-button v-if="record.status === 0" type="link" size="small" @click="handleSubmit(record)">提交</a-button>
              </a-space>
            </template>
            <template #exchangeNoCell="{ record }">
              <a-button type="link" size="small" @click="goDetail(record)">{{ record.exchangeNo }}</a-button>
            </template>
            <template #statusCell="{ record }">
              <a-tag :color="getStatusColor(record.status)">{{ getStatusText(record.status) }}</a-tag>
            </template>
          </BillDetailTable>
        </template>
      </DocCenterLayout>

      <PageConfigPanel
        :key="'purchase-exchange-page-config'"
        :open="showPageConfig"
        :storage-key="'purchase-exchange-page-config'"
        :query-fields-config="queryFieldsConfig"
        :function-buttons-config="functionButtonConfig"
        @update:open="showPageConfig = $event"
        @change="handlePageConfigChange"
      />

      <!-- 打印（模板渲染）：无已发布模板时组件会明确提示，不再假装成功 -->
      <PrintDialog
        ref="printDialogRef"
        page-code="purchase-exchange"
        :document-id="printData.id"
        :print-data="printData"
        @print-success="handlePrintSuccess"
      />
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import dayjs, { type Dayjs } from 'dayjs'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import DocCenterLayout from '@/components/DocCenterLayout/DocCenterLayout.vue'
import BillDetailTable from '@/components/BillFormPage/BillDetailTable/index.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import PageConfigPanel from '@/components/PageConfigPanel/index.vue'
import PrintDialog from '@/components/PrintDialog/index.vue'
import { userPageConfigApi } from '@/api/erp'
import request from '@/utils/request'
import { exportCsvFromColumns } from '@/utils/exportCsv'
import type { DetailColumnConfig } from '@/components/BillFormPage/BillDetailTable/types'
import type { SearchConfigMap, SearchCheckboxConfigMap, StatCardConfigMap, ToolbarConfigMap } from '@/components/DocCenterLayout/types'

defineOptions({ name: 'PurchaseExchangeList' })
const router = useRouter()

const mainTab = ref('all')
const subTab = ref('list')
const dateShortcut = ref('thisWeek2') // 默认最近一周：不带日期会全表扫（档位与自定义仍可选）
const dateRange = ref<[Dayjs, Dayjs] | null>([dayjs().subtract(6, 'day'), dayjs()])

const mainTabs = [{ key: 'all', label: '全部' }]
const subTabs = [{ key: 'list', label: '换货单' }]

const searchForm = reactive<Record<string, any>>({})

const listSearchFields: SearchConfigMap = {
  'all.list': [
    { key: 'exchangeNo', label: '单据编号', type: 'input' },
    { key: 'supplierName', label: '供应商', type: 'input' },
    { key: 'handlerName', label: '经手人', type: 'input' },
    { key: 'deptName', label: '部门', type: 'input' },
    { key: 'createdByName', label: '制单人', type: 'input' },
    { key: 'bookkeeperName', label: '记账人', type: 'input' },
    { key: 'inWarehouseName', label: '换入仓库', type: 'input' },
    { key: 'outWarehouseName', label: '换出仓库', type: 'input' },
    { key: 'status', label: '单据状态', type: 'select', options: [
      { label: '草稿', value: 0 }, { label: '待审批', value: 1 },
      { label: '已审批', value: 2 }, { label: '换货中', value: 3 },
      { label: '已完成', value: 4 }, { label: '已拒绝', value: 5 },
      { label: '已取消', value: 6 },
    ]},
    { key: 'settleStatus', label: '结算状态', type: 'select', options: [
      { label: '未结算', value: '0' }, { label: '已结算', value: '1' },
    ]},
    { key: 'remark', label: '单据备注', type: 'input' },
  ],
}

const searchConfig: SearchConfigMap = listSearchFields

const searchCheckboxConfig: SearchCheckboxConfigMap = {
  'all.list': [
    { key: 'showRed', label: '显示红冲' },
  ],
}

const hiddenSearchFieldKeys = ref<string[]>([])

const stats = ref<Record<string, number>>({ draft: 0, pending: 0, approved: 0, completed: 0, totalAmount: 0 })

const statCardConfig: StatCardConfigMap = {
  'all.list': [
    { label: '草稿', valueKey: 'draft', color: '#d9d9d9' },
    { label: '待审批', valueKey: 'pending', color: '#faad14' },
    { label: '已审批', valueKey: 'approved', color: '#1890ff' },
    { label: '已完成', valueKey: 'completed', color: '#52c41a' },
    { label: '换货金额', valueKey: 'totalAmount', color: '#722ed1' },
  ],
}

const toolbarConfig: ToolbarConfigMap = {
  'all.list': [
    { key: 'add', label: '新增', type: 'primary' },
    { key: 'refresh', label: '刷新' },
    { key: 'batchPrint', label: '批量打印' },
    { key: 'printF8', label: '打印(F8)' },
    { key: 'export', label: '导出' },
    { key: 'pageConfig', label: '配置', icon: 'SettingsOutlined', visibleFor: () => true },
  ],
}

const columns: DetailColumnConfig[] = [
  { key: 'rowNo', title: '', type: 'rowNo', width: 40, fixed: 'left' },
  { key: 'rowCheck', title: '', type: 'checkbox', width: 40 },
  { key: 'exchangeDate', title: '单据日期', width: 110 },
  { key: 'exchangeNo', title: '单据编号', width: 150, slotName: 'exchangeNoCell' },
  { key: 'status', title: '单据状态', width: 90, slotName: 'statusCell' },
  { key: 'inWarehouseName', title: '换入仓库', width: 120 },
  { key: 'outWarehouseName', title: '换出仓库', width: 120 },
  { key: 'supplierName', title: '供应商', width: 180 },
  { key: 'supplierCode', title: '供应商编号', width: 110 },
  { key: 'contactName', title: '联系人', width: 90 },
  { key: 'contactPhone', title: '联系电话', width: 120 },
  { key: 'contactAddress', title: '联系地址', width: 180 },
  { key: 'supplierRemark', title: '供应商备注', width: 150 },
  { key: 'handlerName', title: '经手人', width: 90 },
  { key: 'deptName', title: '部门', width: 100 },
  { key: 'inQuantity', title: '换入数量', width: 100, align: 'right' },
  { key: 'outQuantity', title: '换出数量', width: 100, align: 'right' },
  { key: 'totalAmount', title: '本单金额', width: 110, align: 'right' },
  { key: 'settledAmount', title: '已结金额', width: 110, align: 'right' },
  { key: 'weight', title: '重量(kg)', width: 90, align: 'right' },
  { key: 'volume', title: '体积(m³)', width: 90, align: 'right' },
  { key: 'remark', title: '单据备注', width: 150 },
  { key: 'extNum1', title: '自定义字段1(数字)', width: 120 },
  { key: 'extNum2', title: '自定义字段2(数字)', width: 120 },
  { key: 'extText1', title: '自定义字段3(文本)', width: 120 },
  { key: 'extText2', title: '自定义字段4(文本)', width: 120 },
  { key: 'extText3', title: '自定义字段5(文本)', width: 120 },
  { key: 'summary', title: '摘要', width: 130 },
  { key: 'attachment', title: '附件', width: 70 },
  { key: 'bookkeeperName', title: '记账人', width: 90 },
  { key: 'createdByName', title: '制单人', width: 90 },
  { key: 'bookkeepingTime', title: '记账时间', width: 130 },
  { key: 'createTime', title: '制单时间', width: 130 },
  { key: 'printCount', title: '打印次数', width: 90 },
  { key: 'action', title: '操作', width: 130, fixed: 'right', slotName: 'actionCell' },
]

const storageKey = 'purchase-exchange-list-columns'

const pagination = reactive({ current: 1, pageSize: 20, total: 0 })
const loading = ref(false)
const tableData = ref<any[]>([])

const fetchData = async () => {
  loading.value = true
  try {
    const params: Record<string, any> = { pageNum: pagination.current, pageSize: pagination.pageSize }
    const searchKeys = ['exchangeNo', 'supplierName', 'handlerName', 'deptName', 'createdByName',
      'bookkeeperName', 'inWarehouseName', 'outWarehouseName', 'remark']
    searchKeys.forEach(k => { if (searchForm[k]) params[k] = searchForm[k] })
    if (searchForm.status !== undefined && searchForm.status !== null && searchForm.status !== '') params.status = searchForm.status
    if (searchForm.settleStatus !== undefined && searchForm.settleStatus !== null && searchForm.settleStatus !== '') params.settleStatus = searchForm.settleStatus
    if (dateRange.value) {
      params.startDate = dateRange.value[0]?.format('YYYY-MM-DD')
      params.endDate = dateRange.value[1]?.format('YYYY-MM-DD')
    }
    Object.keys(params).forEach(k => { if (params[k] === undefined || params[k] === null || params[k] === '') delete params[k] })

    const res: any = await request.get('/erp/purchase/exchange/page', { params })
    const data = res?.data || res
    tableData.value = data?.records || []
    pagination.total = Number(data?.total) || 0

    stats.value.draft = tableData.value.filter((r: any) => r.status === 0).length
    stats.value.pending = tableData.value.filter((r: any) => r.status === 1).length
    stats.value.approved = tableData.value.filter((r: any) => r.status === 2).length
    stats.value.completed = tableData.value.filter((r: any) => r.status === 4).length
    stats.value.totalAmount = tableData.value.reduce((s: number, r: any) => s + (r.totalAmount || 0), 0)
  } catch (error) {
    console.warn('[采购换货单] 获取数据失败', error)
    message.error('获取数据失败')
  } finally {
    loading.value = false
  }
}

const handleSearch = () => { pagination.current = 1; fetchData() }
const handlePageChange = (page: number, size: number) => { pagination.current = page; pagination.pageSize = size; fetchData() }

const selectedRowKeys = ref<any[]>([])
function handleRowCheck(record: any, _index: number, checked: boolean) {
  const key = record.id
  if (checked) { if (!selectedRowKeys.value.includes(key)) selectedRowKeys.value.push(key) }
  else { selectedRowKeys.value = selectedRowKeys.value.filter((k: any) => k !== key) }
}
function handleRowCheckAll(checked: boolean, records: any[]) {
  selectedRowKeys.value = checked ? records.map((r: any) => r.id) : []
}

const PAGE_CONFIG_MODULE = 'purchase-exchange'
const PAGE_CONFIG_PAGE = 'list'

interface QueryFieldSetting { key: string; label: string; visible: boolean }
interface FunctionButtonSetting { key: string; label: string; enabled: boolean }

const DEFAULT_QUERY_FIELDS: QueryFieldSetting[] = listSearchFields['all.list'].map(f => ({ key: f.key, label: f.label, visible: true }))
const DEFAULT_FUNCTION_BUTTONS: FunctionButtonSetting[] = toolbarConfig['all.list'].map(b => ({ key: b.key, label: b.label, enabled: true }))

const queryFieldsConfig = ref<QueryFieldSetting[]>(DEFAULT_QUERY_FIELDS.map(f => ({ ...f })))
const functionButtonConfig = ref<FunctionButtonSetting[]>(DEFAULT_FUNCTION_BUTTONS.map(f => ({ ...f })))

async function loadPageConfig() {
  try {
    const raw = await userPageConfigApi.get(PAGE_CONFIG_MODULE, PAGE_CONFIG_PAGE)
    if (raw) {
      const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw
      if (parsed.queryFields) {
        queryFieldsConfig.value = DEFAULT_QUERY_FIELDS.map(df => {
          const saved = parsed.queryFields.find((f: QueryFieldSetting) => f.key === df.key)
          return saved ? { ...df, ...saved } : { ...df }
        })
      }
      if (parsed.functionButtons) {
        functionButtonConfig.value = DEFAULT_FUNCTION_BUTTONS.map(bf => {
          const saved = parsed.functionButtons.find((f: FunctionButtonSetting) => f.key === bf.key)
          return saved ? { ...bf, ...saved } : { ...bf }
        })
      }
      localStorage.setItem('purchase-exchange-page-config', JSON.stringify({ queryFields: queryFieldsConfig.value, functionButtons: functionButtonConfig.value }))
    }
  } catch { /* 保持默认 */ }
}

async function handlePageConfigChange(config: any) {
  const payload = { queryFields: config.queryFields || queryFieldsConfig.value, functionButtons: config.functionButtons || functionButtonConfig.value }
  try { await userPageConfigApi.save(PAGE_CONFIG_MODULE, PAGE_CONFIG_PAGE, JSON.stringify(payload)) } catch { /* 静默 */ }
  await loadPageConfig()
  applyHiddenSearchFields()
}

function applyHiddenSearchFields() {
  hiddenSearchFieldKeys.value = queryFieldsConfig.value.filter(f => !f.visible).map(f => f.key)
}

const showPageConfig = ref(false)

const handleToolbarAction = (action: string) => {
  switch (action) {
    case 'add': router.push('/purchase/exchange/form'); break
    case 'refresh': fetchData(); break
    case 'batchPrint': handleBatchPrint(); break
    case 'printF8': handleBatchPrint(); break
    case 'export': handleExport(); break
    case 'pageConfig': showPageConfig.value = true; break
  }
}

// ═══ 打印（模板渲染）═══
// 收敛到共享 PrintDialog：模板/渲染由 erp-printing 负责，本页只给单据主键。
// pageCode='purchase-exchange' 目前后端尚未注册 PrintDataProvider、也没有已发布模板，
// 组件会明确提示并禁用打印 —— 不再自写假弹窗、点了只把打印次数 +1。
const printDialogRef = ref<InstanceType<typeof PrintDialog> | null>(null)
const printData = ref<Record<string, any>>({})
/** 本次打印涉及的单据 ID，打印成功后回写打印次数 */
const printingIds = ref<string[]>([])

function handleBatchPrint() {
  if (!selectedRowKeys.value.length) {
    message.warning('请先勾选要打印的换货单')
    return
  }
  printData.value = { id: selectedRowKeys.value[0] }
  printingIds.value = selectedRowKeys.value.map((k: any) => String(k))
  printDialogRef.value?.open()
}

/** 打印成功 → 累加「打印次数」后刷新列表 */
async function handlePrintSuccess() {
  const ids = printingIds.value
  printingIds.value = []
  if (ids.length) {
    try {
      await request.post('/erp/purchase/exchange/batch-print', { ids })
    } catch (e) {
      console.warn('[采购换货单] 打印次数回写失败', e)
    }
  }
  fetchData()
}

async function handleExport() {
  try {
    const res: any = await request.get('/erp/purchase/exchange/export', { params: {} })
    const list: any[] = res?.data || res || []
    if (!list.length) { message.warning('没有可导出的数据'); return }
    // 原实现只弹提示、不产出文件（点了没有任何下载）；现在按当前列配置真实导出 CSV
    const count = exportCsvFromColumns(columns as any, list, '采购换货单', {
      status: (r: any) => r.statusDesc || getStatusText(r.status),
    })
    message.success(`已导出 ${count} 条`)
  } catch { message.error('导出失败') }
}

const goDetail = (record: any) => { router.push(`/purchase/exchange/form?id=${record.id}`) }
const goEdit = (record: any) => { router.push(`/purchase/exchange/form?id=${record.id}`) }

const handleSubmit = (record: any) => {
  Modal.confirm({
    title: '提交审批', content: `确认提交换货单 ${record.exchangeNo} 进行审批吗？`,
    okText: '确认提交', cancelText: '取消',
    onOk: async () => {
      try {
        await request.post(`/erp/purchase/exchange/${record.id}/submit`)
        message.success('已提交审批'); fetchData()
      } catch { message.error('提交失败') }
    },
  })
}

const getStatusColor = (status: number) => {
  const map: Record<number, string> = {
    0: 'default', 1: 'orange', 2: 'blue', 3: 'processing', 4: 'green', 5: 'error', 6: 'error',
  }
  return map[status] || 'default'
}
const getStatusText = (status: number) => {
  const map: Record<number, string> = {
    0: '草稿', 1: '待审批', 2: '已审批', 3: '换货中', 4: '已完成', 5: '已拒绝', 6: '已取消',
  }
  return map[status] || '未知'
}

const handleError = (err: any) => { console.warn('[采购换货单] ErrorBoundary:', err) }

onMounted(async () => {
  await loadPageConfig()
  applyHiddenSearchFields()
  fetchData()
})
</script>
