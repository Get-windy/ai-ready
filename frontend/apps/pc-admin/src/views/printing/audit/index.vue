<template>
  <PageContainer full-height>
    <template #header>
      <div class="audit-page-header">
        <div class="audit-page-header-left">
          <a-breadcrumb>
            <a-breadcrumb-item>
              <router-link to="/">
                首页
              </router-link>
            </a-breadcrumb-item>
            <a-breadcrumb-item>打印管理</a-breadcrumb-item>
            <a-breadcrumb-item>打印审计</a-breadcrumb-item>
          </a-breadcrumb>
          <h2 class="audit-page-header-title">
            打印审计
          </h2>
        </div>
        <div class="audit-page-header-right">
          <span
            v-if="lastUpdateTime"
            class="update-time"
          >更新于 {{ lastUpdateTime }}</span>
          <a-button
            size="small"
            :loading="loading"
            @click="fetchData"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
        </div>
      </div>
    </template>

    <ErrorBoundary>
      <div class="audit-page-body">
        <BillTableList
          :columns="columns"
          :data-source="tableData"
          :loading="loading"
          :pagination="pagination"
          row-key="auditId"
          :filter-fields="filterFields"
          :show-search="false"
          :show-add="false"
          :selectable="false"
          :show-batch-delete="false"
          :min-empty-rows="12"
          @refresh="fetchData"
          @page-change="handlePageChange"
          @filter-change="handleFilterChange"
        >
          <template #resultCell="{ record }">
            <a-tag :color="record.result === 'SUCCESS' ? 'green' : 'red'">
              {{ record.result === 'SUCCESS' ? '成功' : '失败' }}
            </a-tag>
          </template>

          <template #printModeCell="{ record }">
            <a-tag :color="record.printMode === 'REMOTE' ? 'purple' : 'blue'">
              {{ record.printMode === 'REMOTE' ? '远程' : '本地' }}
            </a-tag>
          </template>

          <template #empty>
            <a-empty description="暂无打印审计记录" />
          </template>
        </BillTableList>
      </div>
    </ErrorBoundary>
  </PageContainer>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { message } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import BillTableList, { type FilterField } from '@/components/BillTableList/BillTableList.vue'
import { printingApi, type PrintAuditLogVO, type PrintAuditQuery } from '@/api/printing'

defineOptions({ name: 'PrintAudit' })

const loading = ref(false)
const lastUpdateTime = ref('')
const tableData = ref<PrintAuditLogVO[]>([])

const searchForm = reactive<{
  pageCode?: string
  documentNo?: string
  result?: string
  printMode?: string
  dateRange?: [string, string]
}>({
  pageCode: undefined,
  documentNo: undefined,
  result: undefined,
  printMode: undefined,
  dateRange: undefined,
})

const pagination = reactive({
  current: 1,
  pageSize: 20,
  total: 0,
  showSizeChanger: true,
  showQuickJumper: true,
  showTotal: (total: number) => `共 ${total} 条`,
})

const columns = computed(() => [
  { field: 'createdAt', title: '打印时间', width: 170 },
  { field: 'pageCode', title: '页面编码', width: 140 },
  { field: 'documentType', title: '单据类型', width: 120 },
  { field: 'documentNo', title: '单据编号', width: 150, showOverflow: 'tooltip' },
  { field: 'templateName', title: '模板', width: 160, showOverflow: 'tooltip' },
  { field: 'scene', title: '场景', width: 110 },
  { field: 'copies', title: '份数', width: 70, align: 'center' },
  { field: 'printMode', title: '方式', width: 80, slotName: 'printModeCell' },
  { field: 'result', title: '结果', width: 80, slotName: 'resultCell' },
  { field: 'errorMessage', title: '失败原因', width: 220, showOverflow: 'tooltip' },
])

const filterFields = computed<FilterField[]>(() => [
  { key: 'pageCode', label: '页面编码', type: 'input', placeholder: '请输入页面编码' },
  { key: 'documentNo', label: '单据编号', type: 'input', placeholder: '请输入单据编号' },
  {
    key: 'result',
    label: '结果',
    type: 'select',
    placeholder: '全部结果',
    options: [
      { label: '成功', value: 'SUCCESS' },
      { label: '失败', value: 'FAIL' },
    ],
  },
  {
    key: 'printMode',
    label: '打印方式',
    type: 'select',
    placeholder: '全部方式',
    options: [
      { label: '本地', value: 'LOCAL' },
      { label: '远程', value: 'REMOTE' },
    ],
  },
  { key: 'dateRange', label: '时间范围', type: 'dateRange', span: 8 },
])

async function fetchData() {
  loading.value = true
  try {
    const params: PrintAuditQuery = {
      pageNum: pagination.current,
      pageSize: pagination.pageSize,
      pageCode: searchForm.pageCode,
      documentNo: searchForm.documentNo,
      result: searchForm.result,
      printMode: searchForm.printMode,
    }
    if (searchForm.dateRange?.length === 2) {
      params.startTime = `${searchForm.dateRange[0]}T00:00:00`
      params.endTime = `${searchForm.dateRange[1]}T23:59:59`
    }
    const res: any = await printingApi.getAuditLogs(params)
    const body = res?.data || res || {}
    tableData.value = body.records || []
    pagination.total = body.total || 0
    lastUpdateTime.value = new Date().toLocaleTimeString('zh-CN')
  } catch (e: any) {
    tableData.value = []
    pagination.total = 0
    message.error('加载打印审计失败：' + (e?.message || '未知错误'))
  } finally {
    loading.value = false
  }
}

function handleFilterChange(filters: Record<string, any>) {
  Object.assign(searchForm, {
    pageCode: filters.pageCode,
    documentNo: filters.documentNo,
    result: filters.result,
    printMode: filters.printMode,
    dateRange: filters.dateRange,
  })
  pagination.current = 1
  fetchData()
}

function handlePageChange(page: number, pageSize: number) {
  pagination.current = page
  pagination.pageSize = pageSize
  fetchData()
}

onMounted(fetchData)
</script>

<style scoped>
.audit-page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}

.audit-page-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.audit-page-header-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
}

.audit-page-header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.update-time {
  font-size: 12px;
  color: var(--text-3, #64748b);
}

.audit-page-body {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  padding: 16px;
  overflow: hidden;
}

.audit-page-body > :deep(.vxe-table-list-container) {
  flex: 1;
  min-height: 0;
}
</style>
